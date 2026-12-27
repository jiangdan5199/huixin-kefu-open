#pragma once

#include <deque>
#include <memory>
#include <mutex>
#include <array>
#include <cstddef>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

#include "usb_sco_iso_transport.h"

namespace hfp {

constexpr int EVENT_OUTBOUND_HCI = 1;
constexpr int EVENT_OUTBOUND_RFCOMM = 2;
constexpr int EVENT_STATUS = 3;
constexpr int EVENT_DEVICE_FOUND = 4;
constexpr int EVENT_AUDIO_MIXED = 5;
constexpr int EVENT_SCO_AUDIO = 6;

constexpr int STAGE_IDLE = 0;
constexpr int STAGE_USB_READY = 1;
constexpr int STAGE_STACK_INIT = 2;
constexpr int STAGE_INQUIRY = 3;
constexpr int STAGE_PAIRING = 4;
constexpr int STAGE_ACL_CONNECTED = 5;
constexpr int STAGE_L2CAP_CONNECTED = 6;
constexpr int STAGE_SDP_DONE = 7;
constexpr int STAGE_RFCOMM_CONNECTED = 8;
constexpr int STAGE_HFP_SLC = 9;
constexpr int STAGE_SCO_ACTIVE = 10;
constexpr int STAGE_AUDIO_STREAMING = 11;
constexpr int STAGE_READY = 12;
constexpr int STAGE_ERROR = 13;

struct NativeEvent {
    int type;
    int stage;
    int code;
    std::vector<uint8_t> payload;
    std::string message;
};

class HfpStackEngine {
public:
    HfpStackEngine();
    ~HfpStackEngine();

    std::vector<NativeEvent> onUsbTransportReady(int fileDescriptor, int vendorId, int productId);
    void onUsbTransportDisconnected();
    std::vector<NativeEvent> updateNativeScoTransport(
        int fileDescriptor,
        int interfaceNumber,
        int alternateSetting,
        uint8_t inEndpointAddress,
        uint8_t outEndpointAddress,
        int inMaxPacketSize,
        int outMaxPacketSize
    );
    std::vector<NativeEvent> stopNativeScoTransport(const std::string& reason);
    void setScoTransportPayloadLimit(size_t payloadBytes);
    std::vector<NativeEvent> setRealtekFirmware(
        const std::vector<uint8_t>& firmware,
        const std::vector<uint8_t>& config
    );
    std::vector<NativeEvent> startDiscovery();
    std::vector<NativeEvent> setPeerConfig(const std::string& mac, const std::string& pinCode);
    std::vector<NativeEvent> clearPeerConfig();
    std::vector<NativeEvent> setLocalName(const std::string& localName);
    std::vector<NativeEvent> feedIncoming(const std::vector<uint8_t>& bytes, int64_t nowMs);
    std::vector<NativeEvent> tick(int64_t nowMs);
    std::vector<NativeEvent> sendHfpAtCommand(const std::string& command);
    std::vector<NativeEvent> forceControlLinkReconnect(const std::string& reason);
    std::vector<NativeEvent> forceScoReconnect(const std::string& reason);
    std::vector<NativeEvent> injectScoAudio(const std::vector<uint8_t>& audioChunk);

    std::vector<int16_t> mixAudio(
        const std::vector<int16_t>& callPcm,
        const std::vector<int16_t>& aiPcm,
        float aiGain
    ) const;

private:
#include "hfp_stack_engine_private.h"
};

}  // namespace hfp
