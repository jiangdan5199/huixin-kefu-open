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

std::vector<NativeEvent> HfpStackEngine::handleHciExtendedInquiryResult(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    if (bytes.size() < 19) {
        return out;
    }

    const uint8_t eventCode = bytes[1];

    std::array<uint8_t, 6> found {};
    std::copy(bytes.begin() + 4, bytes.begin() + 10, found.begin());
    const std::string mac = macToString(found);
    inquiryFoundCount_++;

    // 帧格式：[0]=HCI 包类型 [1]=事件码 0x2F [2]=参数长度 [3]=响应个数
    //        [4..10]=BD_ADDR [10]=PSRM [11]=保留 [12..15]=CoD [15..17]=时钟偏移
    //        [17]=RSSI [18..]=EIR
    // 参考实现（已跑通）同样从第 18 字节开始，MAC 取 [4..10)。
    const std::vector<uint8_t> eir(bytes.begin() + 18, bytes.end());
    const std::string name = parseInquiryNameFromEir(eir);
    const std::string payload = name.empty() ? mac : (mac + "|" + name);

    emitOutbound(out, EVENT_DEVICE_FOUND, STAGE_INQUIRY, eventCode, ascii(payload),
                 "found device during extended inquiry");

    if (name.empty()) {
        emitStatus(out, STAGE_INQUIRY, "inquiry found peer " + mac);
    } else {
        emitStatus(out, STAGE_INQUIRY, "inquiry found peer " + mac + " name=" + name);
    }
    return out;
}


std::vector<NativeEvent> HfpStackEngine::handleHciInquiryResult(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    if (bytes.size() < 11) {
        return out;
    }

    const uint8_t eventCode = bytes[1];
    const size_t declaredResponses = static_cast<size_t>(bytes[3]);
    const size_t maxResponsesBySize = (bytes.size() - 4) / 14;
    const size_t responseCount = std::max<size_t>(
        1,
        std::min(declaredResponses, std::max<size_t>(1, maxResponsesBySize))
    );

    for (size_t i = 0; i < responseCount; i++) {
        const size_t addrOffset = 4 + i * 6;
        if (addrOffset + 6 > bytes.size()) {
            break;
        }
        std::array<uint8_t, 6> found {};
        std::copy(bytes.begin() + static_cast<std::ptrdiff_t>(addrOffset),
                  bytes.begin() + static_cast<std::ptrdiff_t>(addrOffset + 6),
                  found.begin());
        const std::string mac = macToString(found);
        inquiryFoundCount_++;

        emitOutbound(out, EVENT_DEVICE_FOUND, STAGE_INQUIRY, eventCode, ascii(mac),
                     "found device during inquiry");
        emitStatus(out, STAGE_INQUIRY, "inquiry found peer " + mac);
    }
    return out;
}


std::vector<NativeEvent> HfpStackEngine::handleHciInquiryComplete(const std::vector<uint8_t>& bytes) {
    (void) bytes;
    std::vector<NativeEvent> out;
    discoverStarted_ = false;

    if (!hasTargetAddress_ || !connectRequestPending_) {
        discoverStarted_ = false;
        if (discoveryWanted_ && stage_ == STAGE_INQUIRY) {
            // 该轮结束但仍在「搜索模式」：保持 INQUIRY 阶段，由 tick 在 1.2s 后起下一轮；
            // 若本轮 0 结果，则自动轮换 Inquiry Mode（0x02 EIR -> 0x01 RSSI -> 0x00 标准）兼容不同固件。
            emitStatus(
                out,
                STAGE_INQUIRY,
                "inquiry round complete, found=" + std::to_string(inquiryFoundCount_) + " keep scanning"
            );
            if (inquiryFoundCount_ == 0) {
                inquiryMode_ = (inquiryMode_ == 0x02) ? 0x01 : ((inquiryMode_ == 0x01) ? 0x00 : 0x02);
                emitStatus(
                    out,
                    STAGE_INQUIRY,
                    "inquiry found=0, rotate inquiryMode=" + std::to_string(inquiryMode_) + " for next round"
                );
                emitOutbound(
                    out,
                    EVENT_OUTBOUND_HCI,
                    STAGE_INQUIRY,
                    OPCODE_WRITE_INQUIRY_MODE,
                    hciCommand(OPCODE_WRITE_INQUIRY_MODE, {inquiryMode_}),
                    "Write Inquiry Mode (" + std::to_string(inquiryMode_) + ")"
                );
            }
        } else {
            stage_ = STAGE_USB_READY;
            emitStatus(
                out,
                STAGE_INQUIRY,
                "inquiry complete, no target selected, found=" + std::to_string(inquiryFoundCount_)
            );
        }
    } else {
        emitStatus(out, STAGE_INQUIRY, "inquiry complete, creating ACL connection");
        auto acl = queueCreateAclConnection();
        out.insert(out.end(), acl.begin(), acl.end());
    }
    return out;
}


std::vector<NativeEvent> HfpStackEngine::handleHciRemoteSupportedFeaturesComplete(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    const uint8_t status = bytes[3];
    const uint16_t handle = static_cast<uint16_t>((bytes[4] | (bytes[5] << 8)) & 0x0FFF);
    if (aclHandle_ == 0 || handle != (aclHandle_ & 0x0FFF)) {
        return out;
    }

    if (status == 0x00) {
        emitStatus(out, STAGE_PAIRING, "remote supported features read complete");
        std::vector<uint8_t> extPayload;
        extPayload.push_back(static_cast<uint8_t>(aclHandle_ & 0xFF));
        extPayload.push_back(static_cast<uint8_t>((aclHandle_ >> 8) & 0x0F));
        extPayload.push_back(0x01);
        emitOutbound(
            out,
            EVENT_OUTBOUND_HCI,
            STAGE_PAIRING,
            OPCODE_READ_REMOTE_EXTENDED_FEATURES,
            hciCommand(OPCODE_READ_REMOTE_EXTENDED_FEATURES, extPayload),
            "HCI Read Remote Extended Features page=1"
        );
    } else {
        remoteFeatureFlowPending_ = false;
        emitStatus(
            out,
            STAGE_PAIRING,
            "remote supported features read failed status=" + std::to_string(status) +
                ", fallback to direct authentication",
            status
        );
        maybeRequestAuthentication(out);
    }
    return out;
}


std::vector<NativeEvent> HfpStackEngine::handleHciRemoteExtendedFeaturesComplete(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    const uint8_t status = bytes[3];
    const uint16_t handle = static_cast<uint16_t>((bytes[4] | (bytes[5] << 8)) & 0x0FFF);
    if (aclHandle_ == 0 || handle != (aclHandle_ & 0x0FFF)) {
        return out;
    }

    if (status == 0x00) {
        const uint8_t pageNumber = bytes[6];
        const uint8_t maxPageNumber = bytes[7];
        remoteExtLastPage_ = pageNumber;
        remoteExtMaxPage_ = maxPageNumber;

        std::ostringstream oss;
        oss << "remote extended features page=" << static_cast<int>(pageNumber)
            << " max=" << static_cast<int>(maxPageNumber);
        emitStatus(out, STAGE_PAIRING, oss.str());

        if (pageNumber < maxPageNumber && pageNumber < 2) {
            const uint8_t nextPage = static_cast<uint8_t>(pageNumber + 1);
            std::vector<uint8_t> extPayload;
            extPayload.push_back(static_cast<uint8_t>(aclHandle_ & 0xFF));
            extPayload.push_back(static_cast<uint8_t>((aclHandle_ >> 8) & 0x0F));
            extPayload.push_back(nextPage);
            emitOutbound(
                out,
                EVENT_OUTBOUND_HCI,
                STAGE_PAIRING,
                OPCODE_READ_REMOTE_EXTENDED_FEATURES,
                hciCommand(OPCODE_READ_REMOTE_EXTENDED_FEATURES, extPayload),
                "HCI Read Remote Extended Features page=" + std::to_string(nextPage)
            );
        } else {
            remoteFeatureFlowPending_ = false;
            maybeRequestAuthentication(out);
        }
    } else {
        remoteFeatureFlowPending_ = false;
        emitStatus(
            out,
            STAGE_PAIRING,
            "remote extended features read failed status=" + std::to_string(status) +
                ", fallback to direct authentication",
            status
        );
        maybeRequestAuthentication(out);
    }
    return out;
}


std::vector<NativeEvent> HfpStackEngine::handleHciLinkKeyRequest(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    std::array<uint8_t, 6> addr {};
    std::copy(bytes.begin() + 3, bytes.begin() + 9, addr.begin());
    const std::string key = macToString(addr);

    auto it = linkKeyDb_.find(key);
    if (it != linkKeyDb_.end()) {
        emitStatus(out, STAGE_PAIRING, "link key request from " + key + ", reply cached key");
        std::vector<uint8_t> payload;
        payload.insert(payload.end(), addr.begin(), addr.end());
        payload.insert(payload.end(), it->second.begin(), it->second.end());
        emitOutbound(out, EVENT_OUTBOUND_HCI, stage_, OPCODE_LINK_KEY_REPLY,
                     hciCommand(OPCODE_LINK_KEY_REPLY, payload), "reply link key from database");
    } else {
        emitStatus(out, STAGE_PAIRING, "link key request from " + key + ", force fresh pairing");
        std::vector<uint8_t> payload(addr.begin(), addr.end());
        emitOutbound(out, EVENT_OUTBOUND_HCI, stage_, OPCODE_LINK_KEY_NEG_REPLY,
                     hciCommand(OPCODE_LINK_KEY_NEG_REPLY, payload), "request fresh pairing, no link key");
    }
    return out;
}


std::vector<NativeEvent> HfpStackEngine::handleHciPinCodeRequest(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    std::array<uint8_t, 6> addr {};
    std::copy(bytes.begin() + 3, bytes.begin() + 9, addr.begin());
    if (!pinCode_.empty()) {
        emitStatus(out, STAGE_PAIRING, "pin code request from " + macToString(addr) + ", reply configured PIN");
        std::vector<uint8_t> payload;
        payload.reserve(23);
        payload.insert(payload.end(), addr.begin(), addr.end());
        const size_t pinLen = std::min<size_t>(pinCode_.size(), 16);
        payload.push_back(static_cast<uint8_t>(pinLen));
        payload.insert(payload.end(), pinCode_.begin(), pinCode_.begin() + static_cast<std::ptrdiff_t>(pinLen));
        payload.resize(23, 0);
        emitOutbound(
            out,
            EVENT_OUTBOUND_HCI,
            STAGE_PAIRING,
            OPCODE_PIN_CODE_REPLY,
            hciCommand(OPCODE_PIN_CODE_REPLY, payload),
            "PIN code reply"
        );
        stage_ = STAGE_PAIRING;
        return out;
    }
    emitStatus(out, STAGE_PAIRING, "pin code request from " + macToString(addr) + ", reject legacy pin and keep SSP");
    std::vector<uint8_t> payload(addr.begin(), addr.end());
    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        STAGE_PAIRING,
        OPCODE_PIN_CODE_NEG_REPLY,
        hciCommand(OPCODE_PIN_CODE_NEG_REPLY, payload),
        "PIN code negative reply"
    );
    stage_ = STAGE_PAIRING;
    emitStatus(out, STAGE_PAIRING, "legacy pin rejected");
    return out;
}


std::vector<NativeEvent> HfpStackEngine::handleHciIoCapabilityRequest(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    std::array<uint8_t, 6> addr {};
    std::copy(bytes.begin() + 3, bytes.begin() + 9, addr.begin());
    emitStatus(out, STAGE_PAIRING, "io capability request from " + macToString(addr));
    emitOutbound(out, EVENT_OUTBOUND_HCI, STAGE_PAIRING, OPCODE_IO_CAPABILITY_REPLY,
                 hciCommand(OPCODE_IO_CAPABILITY_REPLY, hciIoCapabilityReplyPayload(addr)),
                 "IO capability reply");
    return out;
}


std::vector<NativeEvent> HfpStackEngine::handleHciUserConfirmationRequest(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    std::vector<uint8_t> params(bytes.begin() + 3, bytes.begin() + 9);
    std::array<uint8_t, 6> addr {};
    std::copy(params.begin(), params.begin() + 6, addr.begin());
    emitStatus(out, STAGE_PAIRING, "user confirmation request from " + macToString(addr));
    emitOutbound(out, EVENT_OUTBOUND_HCI, STAGE_PAIRING, OPCODE_USER_CONFIRM_REPLY,
                 hciCommand(OPCODE_USER_CONFIRM_REPLY, params), "auto confirm SSP");
    return out;
}


std::vector<NativeEvent> HfpStackEngine::handleHciLinkKeyNotification(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    std::array<uint8_t, 6> addr {};
    std::copy(bytes.begin() + 3, bytes.begin() + 9, addr.begin());
    std::array<uint8_t, 16> linkKey {};
    std::copy(bytes.begin() + 9, bytes.begin() + 25, linkKey.begin());
    linkKeyDb_[macToString(addr)] = linkKey;
    savePersistedLinkKeys(linkKeyDb_);
    emitStatus(out, STAGE_PAIRING, "link key stored for " + macToString(addr));
    return out;
}


std::vector<NativeEvent> HfpStackEngine::handleHciAuthComplete(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    const uint8_t status = bytes[3];
    if (status == 0x00) {
        authCommandPending_ = false;
        authComplete_ = true;
        encryptionCommandPending_ = false;
        encryptionComplete_ = false;
        remoteFeatureFlowPending_ = false;
        emitStatus(out, STAGE_PAIRING, "authentication complete");

        if (aclHandle_ != 0 && !encryptionCommandPending_) {
            std::vector<uint8_t> encPayload;
            encPayload.push_back(static_cast<uint8_t>(aclHandle_ & 0xFF));
            encPayload.push_back(static_cast<uint8_t>((aclHandle_ >> 8) & 0x0F));
            encPayload.push_back(0x01);
            emitOutbound(
                out,
                EVENT_OUTBOUND_HCI,
                STAGE_PAIRING,
                OPCODE_SET_CONNECTION_ENCRYPTION,
                hciCommand(OPCODE_SET_CONNECTION_ENCRYPTION, encPayload),
                "HCI Set Connection Encryption"
            );
            encryptionCommandPending_ = true;
            emitStatus(out, STAGE_PAIRING, "request ACL encryption before RFCOMM connect");
        }

        if (!sdpConnectRequested_ && aclHandle_ != 0) {
            auto l2 = queueL2capSdpConnect();
            out.insert(out.end(), l2.begin(), l2.end());
        } else if (
            rfcommConnectPendingAfterAuth_ &&
            aclHandle_ != 0 &&
            stage_ >= STAGE_SDP_DONE &&
            rfcommRemoteCid_ == 0
        ) {
            auto rfcomm = queueL2capRfcommConnect();
            out.insert(out.end(), rfcomm.begin(), rfcomm.end());
        }
    } else {
        authCommandPending_ = false;
        authComplete_ = false;
        encryptionCommandPending_ = false;
        encryptionComplete_ = false;
        rfcommConnectPendingAfterAuth_ = false;
        remoteFeatureFlowPending_ = false;
        emitStatus(out, STAGE_ERROR, "authentication failed status=" + std::to_string(status), status);

        if (isAuthRelatedAclFailure(status)) {
            connectRequestPending_ = false;
            scoRequested_ = false;
            const std::string activeMac = macToString(activeAddressLe_);
            const bool hadCachedKey = linkKeyDb_.erase(activeMac) > 0;
            if (hadCachedKey) {
                savePersistedLinkKeys(linkKeyDb_);
                emitStatus(out, STAGE_PAIRING, "clear stale cached link key for " + activeMac);
            }

            if (aclHandle_ != 0) {
                emitOutbound(
                    out,
                    EVENT_OUTBOUND_HCI,
                    STAGE_PAIRING,
                    OPCODE_DISCONNECT,
                    hciCommand(OPCODE_DISCONNECT, hciDisconnectPayload(aclHandle_)),
                    "Disconnect stale ACL before fresh pairing"
                );
            }

            emitOutbound(
                out,
                EVENT_OUTBOUND_HCI,
                STAGE_PAIRING,
                OPCODE_DELETE_STORED_LINK_KEY,
                hciCommand(OPCODE_DELETE_STORED_LINK_KEY, hciDeleteStoredLinkKeyPayload(activeAddressLe_)),
                "Delete stored link key after authentication failure"
            );

            // Fall back to passive pairing-ready state so upper layer can trigger fresh pairing flow.
            stage_ = STAGE_USB_READY;
            emitStatus(
                out,
                STAGE_USB_READY,
                "auth failed, stale bond context cleared, wait fresh pairing/reconnect",
                status
            );
        }
    }
    return out;
}


std::vector<NativeEvent> HfpStackEngine::handleHciSimplePairingComplete(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    const uint8_t status = bytes[3];
    if (status == 0x00) {
        emitStatus(out, STAGE_PAIRING, "simple pairing complete");
    } else {
        emitStatus(out, STAGE_ERROR, "simple pairing failed status=" + std::to_string(status));
    }
    return out;
}


}  // namespace hfp
