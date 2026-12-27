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

std::vector<uint8_t> hciDeleteStoredLinkKeyPayload(const std::array<uint8_t, 6>& bdAddrLe, bool deleteAll) {
    std::vector<uint8_t> payload;
    payload.insert(payload.end(), bdAddrLe.begin(), bdAddrLe.end());
    payload.push_back(deleteAll ? 0x01 : 0x00);
    return payload;
}


std::vector<uint8_t> hciDisconnectPayload(uint16_t handle, uint8_t reason) {
    std::vector<uint8_t> payload;
    payload.push_back(static_cast<uint8_t>(handle & 0xFF));
    payload.push_back(static_cast<uint8_t>((handle >> 8) & 0x0F));
    payload.push_back(reason);
    return payload;
}


std::string hciStatusReason(uint8_t status) {
    switch (status) {
        case 0x01:
            return "unknown hci command";
        case 0x02:
            return "unknown connection id";
        case 0x03:
            return "hardware failure";
        case 0x04:
            return "page timeout";
        case 0x05:
            return "authentication failure";
        case 0x06:
            return "pin or key missing";
        case 0x08:
            return "connection timeout";
        case 0x0B:
            return "connection already exists";
        case 0x0C:
            return "command disallowed (transient busy)";
        case 0x0E:
            return "connection rejected (security)";
        case 0x0F:
            return "connection rejected (unacceptable bd_addr)";
        case 0x10:
            return "connection accept timeout";
        case 0x11:
            return "unsupported feature or parameter";
        case 0x13:
            return "remote user terminated";
        case 0x16:
            return "connection terminated by local host";
        case 0x17:
            return "repeated attempts";
        case 0x1F:
            return "unspecified error";
        case 0x22:
            return "lmp response timeout";
        case 0x25:
            return "encryption mode not acceptable";
        case 0x29:
            return "pairing with unit key not supported";
        case 0x2F:
            return "insufficient security";
        default:
            return "unknown";
    }
}


std::vector<uint8_t> HfpStackEngine::hciCommand(uint16_t opcode, const std::vector<uint8_t>& params) const {
    std::vector<uint8_t> packet;
    packet.reserve(4 + params.size());
    packet.push_back(HCI_PACKET_COMMAND);
    packet.push_back(static_cast<uint8_t>(opcode & 0xFF));
    packet.push_back(static_cast<uint8_t>((opcode >> 8) & 0xFF));
    packet.push_back(static_cast<uint8_t>(params.size()));
    packet.insert(packet.end(), params.begin(), params.end());
    return packet;
}


std::vector<uint8_t> HfpStackEngine::aclL2capPacket(
    uint16_t handle,
    uint16_t cid,
    const std::vector<uint8_t>& payload
) const {
    std::vector<uint8_t> packet;
    const uint16_t l2capLength = static_cast<uint16_t>(payload.size());
    const uint16_t aclLength = static_cast<uint16_t>(l2capLength + 4);
    const uint16_t handlePbBc = static_cast<uint16_t>((handle & 0x0FFF) | 0x2000);

    packet.reserve(9 + payload.size());
    packet.push_back(HCI_PACKET_ACL);
    packet.push_back(static_cast<uint8_t>(handlePbBc & 0xFF));
    packet.push_back(static_cast<uint8_t>((handlePbBc >> 8) & 0xFF));
    packet.push_back(static_cast<uint8_t>(aclLength & 0xFF));
    packet.push_back(static_cast<uint8_t>((aclLength >> 8) & 0xFF));

    packet.push_back(static_cast<uint8_t>(l2capLength & 0xFF));
    packet.push_back(static_cast<uint8_t>((l2capLength >> 8) & 0xFF));

    packet.push_back(static_cast<uint8_t>(cid & 0xFF));
    packet.push_back(static_cast<uint8_t>((cid >> 8) & 0xFF));

    packet.insert(packet.end(), payload.begin(), payload.end());
    return packet;
}


std::vector<uint8_t> HfpStackEngine::l2capConnReqPayload(uint16_t psm, uint16_t srcCid) {
    std::vector<uint8_t> payload;
    payload.reserve(8);
    payload.push_back(0x02);
    payload.push_back(l2capIdentifier_++);
    payload.push_back(0x04);
    payload.push_back(0x00);
    payload.push_back(static_cast<uint8_t>(psm & 0xFF));
    payload.push_back(static_cast<uint8_t>((psm >> 8) & 0xFF));
    payload.push_back(static_cast<uint8_t>(srcCid & 0xFF));
    payload.push_back(static_cast<uint8_t>((srcCid >> 8) & 0xFF));
    return payload;
}


std::vector<uint8_t> HfpStackEngine::l2capConfigReqPayload(uint16_t dstCid) {
    std::vector<uint8_t> payload;
    payload.reserve(12);
    payload.push_back(0x04);
    payload.push_back(l2capIdentifier_++);
    payload.push_back(0x08);
    payload.push_back(0x00);
    payload.push_back(static_cast<uint8_t>(dstCid & 0xFF));
    payload.push_back(static_cast<uint8_t>((dstCid >> 8) & 0xFF));
    payload.push_back(0x00);
    payload.push_back(0x00);
    payload.push_back(0x01);
    payload.push_back(0x02);
    payload.push_back(0xA0);
    payload.push_back(0x02);
    return payload;
}


std::vector<uint8_t> HfpStackEngine::l2capSdpSearchPayload() const {
    return {
        0x06,
        0x00, 0x01,
        0x00, 0x10,
        0x35, 0x03,
        0x19, 0x11, 0x1F,
        0x02, 0x00,
        0x35, 0x06,
        0x09, 0x00, 0x01,
        0x09, 0x00, 0x04,
        0x00
    };
}


std::vector<uint8_t> HfpStackEngine::ascii(const std::string& value) const {
    return std::vector<uint8_t>(value.begin(), value.end());
}


std::vector<uint8_t> HfpStackEngine::hciCreateConnectionPayload(
    const std::array<uint8_t, 6>& bdAddrLe
) const {
    std::vector<uint8_t> payload;
    payload.insert(payload.end(), bdAddrLe.begin(), bdAddrLe.end());
    payload.push_back(0x18);
    payload.push_back(0xCC);
    payload.push_back(0x01);
    payload.push_back(0x00);
    payload.push_back(0x00);
    payload.push_back(0x00);
    payload.push_back(0x01);
    return payload;
}


std::vector<uint8_t> HfpStackEngine::hciAcceptConnectionPayload(
    const std::array<uint8_t, 6>& bdAddrLe,
    uint8_t role
) const {
    std::vector<uint8_t> payload;
    payload.insert(payload.end(), bdAddrLe.begin(), bdAddrLe.end());
    payload.push_back(role);
    return payload;
}


std::vector<uint8_t> HfpStackEngine::hciRejectConnectionPayload(
    const std::array<uint8_t, 6>& bdAddrLe,
    uint8_t reason
) const {
    std::vector<uint8_t> payload;
    payload.insert(payload.end(), bdAddrLe.begin(), bdAddrLe.end());
    payload.push_back(reason);
    return payload;
}


std::vector<uint8_t> HfpStackEngine::hciWriteLocalNamePayload(const std::string& localName) const {
    std::vector<uint8_t> payload(248, 0);
    const size_t copyLen = std::min<size_t>(localName.size(), 247);
    std::copy_n(localName.begin(), copyLen, payload.begin());
    return payload;
}


std::vector<uint8_t> HfpStackEngine::hciWriteExtendedInquiryResponsePayload(
    const std::string& localName
) const {
    // HCI_Write_Extended_Inquiry_Response (0x0C52):
    // [0]=FEC_Required(0x00), [1..240]=EIR AD structures (Complete Local Name 0x09 + HFP UUID 0x03).
    std::vector<uint8_t> payload(241, 0);
    payload[0] = 0x00;

    size_t cursor = 1;
    const size_t nameLen = std::min<size_t>(localName.size(), 230);
    if (nameLen > 0) {
        payload[cursor++] = static_cast<uint8_t>(1 + nameLen);
        payload[cursor++] = 0x09;  // Complete Local Name
        std::copy_n(localName.begin(), nameLen, payload.begin() + static_cast<std::ptrdiff_t>(cursor));
        cursor += nameLen;
    }

    // Complete List of 16-bit Service Class UUIDs: HFP HF (0x111E), Generic Audio (0x1203)
    if (cursor + 6 <= payload.size()) {
        payload[cursor++] = 0x05;
        payload[cursor++] = 0x03;
        payload[cursor++] = 0x1E;
        payload[cursor++] = 0x11;
        payload[cursor++] = 0x03;
        payload[cursor++] = 0x12;
    }
    return payload;
}


std::vector<uint8_t> HfpStackEngine::hciPinCodeReplyPayload(
    const std::array<uint8_t, 6>& bdAddrLe
) const {
    std::vector<uint8_t> payload;
    payload.insert(payload.end(), bdAddrLe.begin(), bdAddrLe.end());
    payload.push_back(static_cast<uint8_t>(pinCode_.size()));

    std::array<uint8_t, 16> pin {};
    for (size_t i = 0; i < pinCode_.size() && i < pin.size(); i++) {
        pin[i] = static_cast<uint8_t>(pinCode_[i]);
    }
    payload.insert(payload.end(), pin.begin(), pin.end());
    return payload;
}


std::vector<uint8_t> HfpStackEngine::hciIoCapabilityReplyPayload(
    const std::array<uint8_t, 6>& bdAddrLe
) const {
    std::vector<uint8_t> payload;
    payload.insert(payload.end(), bdAddrLe.begin(), bdAddrLe.end());
    payload.push_back(0x03);
    payload.push_back(0x00);
    payload.push_back(0x04);
    return payload;
}



}  // namespace hfp
