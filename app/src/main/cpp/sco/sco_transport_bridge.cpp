#include "engine_internal.h"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iomanip>
#include <limits>
#include <optional>
#include <sstream>
#include <utility>

namespace hfp {

std::vector<NativeEvent> HfpStackEngine::updateNativeScoTransport(
    int fileDescriptor,
    int interfaceNumber,
    int alternateSetting,
    uint8_t inEndpointAddress,
    uint8_t outEndpointAddress,
    int inMaxPacketSize,
    int outMaxPacketSize
) {
    std::vector<NativeEvent> out;

    std::unique_ptr<UsbScoIsoTransport> previousTransport;
    {
        std::lock_guard<std::mutex> lock(nativeScoTransportMutex_);
        previousTransport = std::move(nativeScoTransport_);
        pendingNativeScoPackets_.clear();
        pendingNativeScoStatuses_.clear();
    }
    if (previousTransport) {
        previousTransport->stop();
    }

    if (
        fileDescriptor < 0 ||
            interfaceNumber < 0 ||
            alternateSetting < 0 ||
            inMaxPacketSize <= 0 ||
            outMaxPacketSize <= 0
    ) {
        emitStatus(out, stage_, "native SCO transport config rejected: invalid usb parameters");
        return out;
    }

    UsbScoTransportConfig config {
        .fileDescriptor = fileDescriptor,
        .interfaceNumber = interfaceNumber,
        .alternateSetting = alternateSetting,
        .inEndpointAddress = inEndpointAddress,
        .outEndpointAddress = outEndpointAddress,
        .inMaxPacketSize = inMaxPacketSize,
        .outMaxPacketSize = outMaxPacketSize,
    };

    auto transport = std::make_unique<UsbScoIsoTransport>(
        config,
        [this](const std::vector<uint8_t>& packet) {
            enqueueNativeScoPacket(packet);
        },
        [this](const std::string& message) {
            enqueueNativeScoStatus(message);
        }
    );

    if (!transport->start()) {
        std::ostringstream oss;
        oss << "native SCO transport start call failed iface=" << interfaceNumber
            << " alt=" << alternateSetting;
        emitStatus(out, stage_, oss.str());
        return out;
    }

    {
        std::lock_guard<std::mutex> lock(nativeScoTransportMutex_);
        nativeScoTransport_ = std::move(transport);
    }

    std::ostringstream oss;
    oss << "native SCO transport configured iface=" << interfaceNumber
        << " alt=" << alternateSetting
        << " inEp=0x" << std::hex << std::uppercase << std::setw(2) << std::setfill('0')
        << static_cast<int>(inEndpointAddress)
        << " outEp=0x" << std::setw(2) << std::setfill('0') << static_cast<int>(outEndpointAddress)
        << std::dec
        << " inMps=" << inMaxPacketSize
        << " outMps=" << outMaxPacketSize;
    emitStatus(out, stage_, oss.str());
    return out;
}


std::vector<NativeEvent> HfpStackEngine::stopNativeScoTransport(const std::string& reason) {
    std::vector<NativeEvent> out;

    std::unique_ptr<UsbScoIsoTransport> transport;
    {
        std::lock_guard<std::mutex> lock(nativeScoTransportMutex_);
        transport = std::move(nativeScoTransport_);
        pendingNativeScoPackets_.clear();
        pendingNativeScoStatuses_.clear();
    }

    if (transport) {
        transport->stop();
        emitStatus(out, stage_, "native SCO transport stopped reason=" + reason);
    }

    return out;
}


std::vector<NativeEvent> HfpStackEngine::drainNativeScoTransportEvents(int64_t nowMs) {
    std::deque<std::string> statuses;
    std::deque<std::vector<uint8_t>> packets;
    {
        std::lock_guard<std::mutex> lock(nativeScoTransportMutex_);
        statuses.swap(pendingNativeScoStatuses_);
        packets.swap(pendingNativeScoPackets_);
        nativeScoOverflowReported_ = false;
    }

    std::vector<NativeEvent> out;
    for (const auto& status : statuses) {
        emitStatus(out, stage_, status);
    }

    for (const auto& packet : packets) {
        auto part = feedIncoming(packet, nowMs);
        out.insert(out.end(), part.begin(), part.end());
    }

    return out;
}


void HfpStackEngine::enqueueNativeScoPacket(const std::vector<uint8_t>& packet) {
    std::lock_guard<std::mutex> lock(nativeScoTransportMutex_);
    if (pendingNativeScoPackets_.size() >= kNativeScoPendingPacketLimit) {
        pendingNativeScoPackets_.pop_front();
        if (!nativeScoOverflowReported_) {
            if (pendingNativeScoStatuses_.size() >= kNativeScoPendingStatusLimit) {
                pendingNativeScoStatuses_.pop_front();
            }
            pendingNativeScoStatuses_.push_back("native SCO pending packet overflow, drop oldest");
            nativeScoOverflowReported_ = true;
        }
    }
    pendingNativeScoPackets_.push_back(packet);
}


void HfpStackEngine::enqueueNativeScoStatus(const std::string& message) {
    std::lock_guard<std::mutex> lock(nativeScoTransportMutex_);
    if (pendingNativeScoStatuses_.size() >= kNativeScoPendingStatusLimit) {
        pendingNativeScoStatuses_.pop_front();
    }
    pendingNativeScoStatuses_.push_back(message);
}



}  // namespace hfp
