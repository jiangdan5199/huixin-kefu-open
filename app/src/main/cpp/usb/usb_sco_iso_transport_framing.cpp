#include "usb_sco_iso_transport_impl.h"

namespace hfp {

using namespace usb_sco_detail;

UsbScoIsoTransport::Impl::OwnedUrb::OwnedUrb(bool inboundValue, int packetCountValue, int bufferBytes)
    : buffer(static_cast<size_t>(std::max(bufferBytes, 0))),
      inbound(inboundValue),
      packetCount(packetCountValue) {
    const size_t bytes = sizeof(usbdevfs_urb) +
        static_cast<size_t>(std::max(packetCountValue, 0)) * sizeof(usbdevfs_iso_packet_desc);
    urb = static_cast<usbdevfs_urb*>(std::calloc(1, bytes));
}

UsbScoIsoTransport::Impl::OwnedUrb::~OwnedUrb() {
    std::free(urb);
}

bool UsbScoIsoTransport::Impl::submitInboundUrb(
    std::unordered_map<usbdevfs_urb*, std::unique_ptr<OwnedUrb>>& inflight
) {
    const int packetCount = std::clamp(ceilDiv(64, config_.inMaxPacketSize), 2, 8);
    const int bufferBytes = packetCount * config_.inMaxPacketSize;
    auto owned = std::make_unique<OwnedUrb>(true, packetCount, bufferBytes);
    if (owned->urb == nullptr) {
        return false;
    }

    prepareIsoUrb(*owned, config_.inEndpointAddress, config_.inMaxPacketSize);
    return submitOwnedUrb(std::move(owned), inflight);
}

void UsbScoIsoTransport::Impl::submitQueuedOutboundUrbs(
    std::unordered_map<usbdevfs_urb*, std::unique_ptr<OwnedUrb>>& inflight
) {
    while (running_.load() && countOutboundInflight(inflight) < kMaxInFlightOutboundUrbs) {
        std::vector<uint8_t> packet;
        {
            std::lock_guard<std::mutex> lock(queueMutex_);
            if (outboundQueue_.empty()) {
                return;
            }
            packet = std::move(outboundQueue_.front());
            outboundQueue_.pop_front();
        }

        const int packetCount = std::clamp(
            ceilDiv(static_cast<int>(packet.size()), config_.outMaxPacketSize),
            1,
            8
        );
        auto owned = std::make_unique<OwnedUrb>(false, packetCount, static_cast<int>(packet.size()));
        if (owned->urb == nullptr) {
            emitStatus("native SCO outbound URB alloc failed");
            return;
        }

        owned->buffer = std::move(packet);
        prepareIsoUrb(*owned, config_.outEndpointAddress, config_.outMaxPacketSize);

        int offset = 0;
        for (int index = 0; index < packetCount; index++) {
            const int length = std::min(
                config_.outMaxPacketSize,
                static_cast<int>(owned->buffer.size()) - offset
            );
            owned->urb->iso_frame_desc[index].length = static_cast<unsigned int>(std::max(length, 0));
            offset += std::max(length, 0);
        }

        owned->urb->buffer_length = static_cast<int>(owned->buffer.size());
        if (!submitOwnedUrb(std::move(owned), inflight)) {
            emitStatus("native SCO outbound submit failed");
            return;
        }
    }
}

bool UsbScoIsoTransport::Impl::submitOwnedUrb(
    std::unique_ptr<OwnedUrb> owned,
    std::unordered_map<usbdevfs_urb*, std::unique_ptr<OwnedUrb>>& inflight
) {
    owned->urb->buffer = owned->buffer.empty() ? nullptr : owned->buffer.data();
    owned->urb->usercontext = owned.get();
    if (::ioctl(fd_, USBDEVFS_SUBMITURB, owned->urb) != 0) {
        lastSubmitErrno_ = errno;
        return false;
    }

    inflight.emplace(owned->urb, std::move(owned));
    return true;
}

void UsbScoIsoTransport::Impl::prepareIsoUrb(OwnedUrb& owned, uint8_t endpointAddress, int packetSize) const {
    owned.urb->type = USBDEVFS_URB_TYPE_ISO;
    owned.urb->endpoint = endpointAddress;
    owned.urb->flags = USBDEVFS_URB_ISO_ASAP;
    owned.urb->buffer = owned.buffer.empty() ? nullptr : owned.buffer.data();
    owned.urb->buffer_length = static_cast<int>(owned.buffer.size());
    owned.urb->number_of_packets = owned.packetCount;
    for (int index = 0; index < owned.packetCount; index++) {
        owned.urb->iso_frame_desc[index].length = static_cast<unsigned int>(std::max(packetSize, 0));
    }
}

void UsbScoIsoTransport::Impl::handleCompleted(
    usbdevfs_urb* completed,
    std::unordered_map<usbdevfs_urb*, std::unique_ptr<OwnedUrb>>& inflight
) {
    auto it = inflight.find(completed);
    if (it == inflight.end()) {
        return;
    }

    std::unique_ptr<OwnedUrb> owned = std::move(it->second);
    inflight.erase(it);

    if (owned->inbound) {
        handleInboundCompletion(*owned);
        if (running_.load()) {
            prepareIsoUrb(*owned, config_.inEndpointAddress, config_.inMaxPacketSize);
            if (!submitOwnedUrb(std::move(owned), inflight)) {
                emitStatus("native SCO inbound resubmit failed");
            }
        }
        return;
    }

    if (owned->urb->status != 0) {
        emitStatus("native SCO outbound completion err=" + std::to_string(owned->urb->status));
    }
}

void UsbScoIsoTransport::Impl::handleInboundCompletion(OwnedUrb& owned) {
    if (owned.urb->status != 0 && owned.urb->status != -ENOENT) {
        emitStatus("native SCO inbound completion err=" + std::to_string(owned.urb->status));
        return;
    }

    int offset = 0;
    int frameBytesSum = 0;
    for (int index = 0; index < owned.packetCount; index++) {
        const auto& desc = owned.urb->iso_frame_desc[index];
        const int programmedLength = static_cast<int>(desc.length);
        const int actualLength = std::min(programmedLength, static_cast<int>(desc.actual_length));
        if (desc.status != 0 && inboundLastFrameErr_ == 0) {
            inboundLastFrameErr_ = desc.status;
        }
        if (desc.status == 0 && actualLength > 0 && offset + actualLength <= static_cast<int>(owned.buffer.size())) {
            rxReassembly_.insert(
                rxReassembly_.end(),
                owned.buffer.begin() + offset,
                owned.buffer.begin() + offset + actualLength
            );
            frameBytesSum += actualLength;
        }
        offset += programmedLength;
    }

    if (frameBytesSum > 0) {
        inboundEmptyUrbs_ = 0;
        inboundLastFrameErr_ = 0;
    } else {
        inboundEmptyUrbs_++;
        if (inboundEmptyUrbs_ == 400) {
            emitStatus(
                "native SCO inbound empty streak=400 lastFrameErr=" +
                    std::to_string(inboundLastFrameErr_)
            );
        }
    }

    emitCompletedScoPackets();
}

void UsbScoIsoTransport::Impl::emitCompletedScoPackets() {
    while (rxReassembly_.size() >= 3) {
        const bool reservedBitsClear = (rxReassembly_[1] & 0xC0) == 0;
        const size_t payloadLen = static_cast<size_t>(rxReassembly_[2]);
        if (!reservedBitsClear || payloadLen == 0 || payloadLen > kMaxScoHciPayloadBytes) {
            rxReassembly_.erase(rxReassembly_.begin());
            continue;
        }

        const size_t frameLen = 3 + payloadLen;
        if (rxReassembly_.size() < frameLen) {
            break;
        }

        std::vector<uint8_t> packet;
        packet.reserve(frameLen + 1);
        packet.push_back(HCI_PACKET_SCO);
        packet.insert(
            packet.end(),
            rxReassembly_.begin(),
            rxReassembly_.begin() + static_cast<std::vector<uint8_t>::difference_type>(frameLen)
        );
        if (packetCallback_) {
            packetCallback_(packet);
        }

        rxReassembly_.erase(
            rxReassembly_.begin(),
            rxReassembly_.begin() + static_cast<std::vector<uint8_t>::difference_type>(frameLen)
        );
    }

    if (rxReassembly_.size() > kRxBufferLimit) {
        rxReassembly_.clear();
        emitStatus("native SCO rx reassembly reset after overflow");
    }
}

int UsbScoIsoTransport::Impl::countOutboundInflight(
    const std::unordered_map<usbdevfs_urb*, std::unique_ptr<OwnedUrb>>& inflight
) const {
    int count = 0;
    for (const auto& entry : inflight) {
        if (!entry.second->inbound) {
            count++;
        }
    }
    return count;
}

void UsbScoIsoTransport::Impl::emitStatus(const std::string& message) const {
    if (statusCallback_) {
        statusCallback_(message);
    }
}
}  // namespace hfp
