#pragma once

#include <cstdint>
#include <functional>
#include <memory>
#include <string>
#include <vector>

namespace hfp {

struct UsbScoTransportConfig {
    int fileDescriptor;
    int interfaceNumber;
    int alternateSetting;
    uint8_t inEndpointAddress;
    uint8_t outEndpointAddress;
    int inMaxPacketSize;
    int outMaxPacketSize;
};

class UsbScoIsoTransport {
public:
    using PacketCallback = std::function<void(const std::vector<uint8_t>&)>;
    using StatusCallback = std::function<void(const std::string&)>;

    UsbScoIsoTransport(
        const UsbScoTransportConfig& config,
        PacketCallback packetCallback,
        StatusCallback statusCallback
    );
    ~UsbScoIsoTransport();

    bool start();
    void stop();
    bool queueOutboundScoPacket(const std::vector<uint8_t>& h4Packet);

private:
    class Impl;
    std::unique_ptr<Impl> impl_;
};

}  // namespace hfp