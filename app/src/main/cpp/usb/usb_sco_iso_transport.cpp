#include "usb_sco_iso_transport_impl.h"

#include <poll.h>

namespace hfp {

using namespace usb_sco_detail;

UsbScoIsoTransport::Impl::Impl(
    const UsbScoTransportConfig& config,
    PacketCallback packetCallback,
    StatusCallback statusCallback
)
    : config_(config),
      packetCallback_(std::move(packetCallback)),
      statusCallback_(std::move(statusCallback)) {}

UsbScoIsoTransport::Impl::~Impl() {
    stop();
}

bool UsbScoIsoTransport::Impl::start() {
    if (running_.load()) {
        return true;
    }

    if (worker_.joinable()) {
        worker_.join();
    }

    if (config_.fileDescriptor < 0 || config_.inMaxPacketSize <= 0 || config_.outMaxPacketSize <= 0) {
        emitStatus("native SCO transport start rejected: invalid fd or packet size");
        return false;
    }

    fd_ = ::dup(config_.fileDescriptor);
    if (fd_ < 0) {
        emitStatus(std::string("native SCO dup fd failed: ") + std::strerror(errno));
        return false;
    }

    lastSubmitErrno_ = 0;
    inboundEmptyUrbs_ = 0;
    inboundLastFrameErr_ = 0;
    {
        std::lock_guard<std::mutex> lock(queueMutex_);
        outboundQueue_.clear();
        rxReassembly_.clear();
        running_.store(true);
    }
    worker_ = std::thread([this]() { runLoop(); });
    return true;
}

void UsbScoIsoTransport::Impl::stop() {
    {
        std::lock_guard<std::mutex> lock(queueMutex_);
        running_.store(false);
    }
    cv_.notify_all();
    if (worker_.joinable()) {
        worker_.join();
    }
    if (fd_ >= 0) {
        ::close(fd_);
        fd_ = -1;
    }

    std::lock_guard<std::mutex> lock(queueMutex_);
    outboundQueue_.clear();
    rxReassembly_.clear();
}

bool UsbScoIsoTransport::Impl::queueOutboundScoPacket(const std::vector<uint8_t>& h4Packet) {
    if (h4Packet.size() <= 1 || h4Packet[0] != HCI_PACKET_SCO) {
        return false;
    }

    std::vector<uint8_t> raw(h4Packet.begin() + 1, h4Packet.end());
    {
        std::lock_guard<std::mutex> lock(queueMutex_);
        if (!running_.load()) {
            return false;
        }
        while (outboundQueue_.size() >= kMaxOutboundQueuePackets) {
            outboundQueue_.pop_front();
        }
        outboundQueue_.push_back(std::move(raw));
    }
    cv_.notify_one();
    return true;
}

void UsbScoIsoTransport::Impl::runLoop() {
    ::setpriority(PRIO_PROCESS, 0, -16);
    std::unordered_map<usbdevfs_urb*, std::unique_ptr<OwnedUrb>> inflight;
    bool inboundReady = false;

    for (int index = 0; index < kInboundSubmitCount; index++) {
        if (!submitInboundUrb(inflight)) {
            break;
        }
        inboundReady = true;
    }

    if (!inboundReady && (lastSubmitErrno_ == EINVAL || lastSubmitErrno_ == ENOENT)) {
        usbdevfs_setinterface setInterface {};
        setInterface.interface = static_cast<unsigned int>(std::max(config_.interfaceNumber, 0));
        setInterface.altsetting = static_cast<unsigned int>(std::max(config_.alternateSetting, 0));
        if (::ioctl(fd_, USBDEVFS_SETINTERFACE, &setInterface) != 0) {
            emitStatus(
                "native SCO setinterface warning iface=" + std::to_string(config_.interfaceNumber) +
                    " alt=" + std::to_string(config_.alternateSetting) +
                    " err=" + std::string(std::strerror(errno))
            );
        } else {
            for (int index = 0; index < kInboundSubmitCount; index++) {
                if (!submitInboundUrb(inflight)) {
                    break;
                }
                inboundReady = true;
            }
        }
    }

    if (!inboundReady) {
        std::string reason = "native SCO transport failed: unable to submit inbound isoc URBs";
        if (lastSubmitErrno_ != 0) {
            reason += " err=" + std::string(std::strerror(lastSubmitErrno_));
        }
        emitStatus(reason);
        {
            std::lock_guard<std::mutex> lock(queueMutex_);
            running_.store(false);
        }
        cv_.notify_all();
        drainInflightUrbs(inflight);
        return;
    }

    emitStatus(
        "native SCO transport active iface=" + std::to_string(config_.interfaceNumber) +
            " alt=" + std::to_string(config_.alternateSetting) +
            " inEp=" + std::to_string(config_.inEndpointAddress) +
            " outEp=" + std::to_string(config_.outEndpointAddress)
    );

    while (running_.load()) {
        submitQueuedOutboundUrbs(inflight);

        void* completed = nullptr;
        const int reapResult = ::ioctl(fd_, USBDEVFS_REAPURBNDELAY, &completed);
        if (reapResult == 0 && completed != nullptr) {
            handleCompleted(static_cast<usbdevfs_urb*>(completed), inflight);
            continue;
        }

        if (reapResult != 0) {
            const int err = errno;
            if (err != EAGAIN && err != EINTR) {
                emitStatus(std::string("native SCO reap failed: ") + std::strerror(err));
                break;
            }
        }

        std::unique_lock<std::mutex> lock(queueMutex_);
        // 当既无出站语音又尚未收到入站数据（空闲待命）时适度拉长等待周期，避免 500Hz 空轮询耗电
        const auto waitMs = outboundQueue_.empty() && inboundEmptyUrbs_ >= 16
                ? std::chrono::milliseconds(10)
                : std::chrono::milliseconds(2);
        cv_.wait_for(lock, waitMs, [this]() {
            return !running_.load() || !outboundQueue_.empty();
        });
    }

    {
        std::lock_guard<std::mutex> lock(queueMutex_);
        running_.store(false);
    }
    cv_.notify_all();
    drainInflightUrbs(inflight);
}

void UsbScoIsoTransport::Impl::drainInflightUrbs(
    std::unordered_map<usbdevfs_urb*, std::unique_ptr<OwnedUrb>>& inflight
) {
    if (fd_ < 0) {
        inflight.clear();
        return;
    }

    for (const auto& entry : inflight) {
        ::ioctl(fd_, USBDEVFS_DISCARDURB, entry.second->urb);
    }

    for (int attempt = 0; attempt < 64 && !inflight.empty(); attempt++) {
        void* completed = nullptr;
        const int reapResult = ::ioctl(fd_, USBDEVFS_REAPURBNDELAY, &completed);
        if (reapResult == 0 && completed != nullptr) {
            inflight.erase(static_cast<usbdevfs_urb*>(completed));
            continue;
        }
        if (reapResult != 0 && errno != EAGAIN && errno != EINTR) {
            break;
        }
        struct pollfd pfd {};
        pfd.fd = fd_;
        pfd.events = POLLOUT | POLLERR | POLLHUP;
        ::poll(&pfd, 1, 5);
    }

    inflight.clear();
}

UsbScoIsoTransport::UsbScoIsoTransport(
    const UsbScoTransportConfig& config,
    PacketCallback packetCallback,
    StatusCallback statusCallback
) : impl_(std::make_unique<Impl>(config, std::move(packetCallback), std::move(statusCallback))) {}

UsbScoIsoTransport::~UsbScoIsoTransport() = default;

bool UsbScoIsoTransport::start() {
    return impl_->start();
}

void UsbScoIsoTransport::stop() {
    impl_->stop();
}

bool UsbScoIsoTransport::queueOutboundScoPacket(const std::vector<uint8_t>& h4Packet) {
    return impl_->queueOutboundScoPacket(h4Packet);
}

}  // namespace hfp
