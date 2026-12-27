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

std::vector<NativeEvent> HfpStackEngine::setLocalName(const std::string& localName) {
    std::vector<NativeEvent> out;

    std::string normalized = trimAscii(localName);
    if (normalized.empty()) {
        normalized = DEFAULT_LOCAL_NAME;
    }
    if (normalized.size() > 247) {
        normalized.resize(247);
    }

    if (transportFd_ < 0 || !stackInitialized_ || !initSequenceComplete_) {
        if (normalized == localName_) {
            return out;
        }
        localName_ = normalized;
        emitStatus(out, stage_, std::string("local bluetooth name updated: ") + localName_);
        return out;
    }

    localName_ = normalized;
    emitStatus(out, stage_, std::string("local bluetooth name updated: ") + localName_);

    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        stage_,
        OPCODE_WRITE_LOCAL_NAME,
        hciCommand(OPCODE_WRITE_LOCAL_NAME, hciWriteLocalNamePayload(localName_)),
        "Set Local Name (runtime)"
    );
    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        stage_,
        OPCODE_WRITE_EXTENDED_INQUIRY_RESPONSE,
        hciCommand(OPCODE_WRITE_EXTENDED_INQUIRY_RESPONSE, hciWriteExtendedInquiryResponsePayload(localName_)),
        "Write Extended Inquiry Response (runtime)"
    );
    // 重写扫描使能刷新可发现状态。
    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        stage_,
        OPCODE_WRITE_SCAN_ENABLE,
        hciCommand(OPCODE_WRITE_SCAN_ENABLE, {0x03}),
        "Refresh Page/Inquiry Scan for new local name"
    );
    return out;
}


std::vector<NativeEvent> HfpStackEngine::startDiscovery() {
    std::vector<NativeEvent> out;
    if (!stackInitialized_) {
        emitStatus(out, STAGE_ERROR, "cannot start inquiry before stack init");
        return out;
    }

    if (stage_ == STAGE_STACK_INIT && (!initSequenceComplete_ || realtekPatchInProgress_)) {
        emitStatus(out, STAGE_STACK_INIT, "stack init in progress, defer inquiry");
        return out;
    }

    if (discoverStarted_ && stage_ == STAGE_INQUIRY) {
        discoveryWanted_ = true;
        if (!inquiryCancelPending_) {
            inquiryCancelPending_ = true;
            inquiryRestartPending_ = true;
            emitStatus(out, STAGE_INQUIRY, "restart HCI inquiry: cancel current scan first");
            emitOutbound(
                out,
                EVENT_OUTBOUND_HCI,
                STAGE_INQUIRY,
                OPCODE_INQUIRY_CANCEL,
                hciCommand(OPCODE_INQUIRY_CANCEL, {}),
                "HCI Inquiry Cancel (restart discovery)"
            );
        }
        return out;
    }

    stage_ = STAGE_INQUIRY;
    discoverStarted_ = true;
    discoveryWanted_ = true;
    inquiryRestartPending_ = false;
    inquiryFoundCount_ = 0;

    emitStatus(out, STAGE_INQUIRY, "start HCI inquiry for nearby bluetooth devices");

    // 0x0C = 15.36s：兼顾可被发现手机的 scan window 覆盖率与无结果时自动切换 Inquiry Mode 速度。
    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        STAGE_INQUIRY,
        OPCODE_INQUIRY,
        hciCommand(OPCODE_INQUIRY, {0x33, 0x8B, 0x9E, 0x0C, 0x00}),
        "HCI Inquiry (GIAC)"
    );

    return out;
}


std::vector<NativeEvent> HfpStackEngine::setPeerConfig(const std::string& mac, const std::string& pinCode) {
    std::vector<NativeEvent> out;
    std::array<uint8_t, 6> addr {};
    if (!parseMacToLe(mac, addr)) {
        emitStatus(out, STAGE_ERROR, "invalid peer mac format, expected AA:BB:CC:DD:EE:FF");
        return out;
    }

    const std::string normalizedMac = macToString(addr);

    targetMac_ = normalizedMac;
    targetAddressLe_ = addr;
    hasTargetAddress_ = true;
    aclConnectRetryCount_ = 0;
    // 已锁定目标手机：停止轮询搜索，避免搜索事件与建链互相干扰。
    discoveryWanted_ = false;

    if (!pinCode.empty()) {
        pinCode_ = pinCode.substr(0, 16);
    }

    std::ostringstream oss;
    oss << "peer config set mac=" << normalizedMac << " pin=" << pinCode_;
    emitStatus(out, stage_, oss.str());

    if (linkKeyDb_.find(normalizedMac) != linkKeyDb_.end()) {
        emitStatus(out, STAGE_PAIRING, "cached link key found for peer, prefer bonded reconnect");
    }

    connectRequestPending_ = true;
    inquiryCancelPending_ = false;

    if (aclHandle_ != 0) {
        if (activeAddressLe_ == targetAddressLe_) {
            emitStatus(out, stage_, "target locked, ACL already active");
            return out;
        }
        rfcommAclRefreshPending_ = true;
        emitStatus(out, STAGE_PAIRING, "target changed, disconnect existing ACL before reconnect");
        emitOutbound(
            out,
            EVENT_OUTBOUND_HCI,
            STAGE_PAIRING,
            OPCODE_DISCONNECT,
            hciCommand(OPCODE_DISCONNECT, hciDisconnectPayload(aclHandle_, 0x13)),
            "HCI Disconnect (switch peer)"
        );
        return out;
    }

    if (stage_ == STAGE_STACK_INIT && (!initSequenceComplete_ || realtekPatchInProgress_)) {
        emitStatus(out, STAGE_STACK_INIT, "peer locked, defer active connect until init completes");
        return out;
    }

    if (stage_ == STAGE_INQUIRY && discoverStarted_) {
        inquiryCancelPending_ = true;
        emitStatus(out, STAGE_INQUIRY, "target locked, cancel inquiry then create ACL connection");
        emitOutbound(
            out,
            EVENT_OUTBOUND_HCI,
            STAGE_INQUIRY,
            OPCODE_INQUIRY_CANCEL,
            hciCommand(OPCODE_INQUIRY_CANCEL, {}),
            "HCI Inquiry Cancel"
        );
        return out;
    }

    auto acl = queueCreateAclConnection();
    out.insert(out.end(), acl.begin(), acl.end());

    return out;
}

std::vector<NativeEvent> HfpStackEngine::clearPeerConfig() {
    std::vector<NativeEvent> out;
    hasTargetAddress_ = false;
    targetMac_.clear();
    targetAddressLe_.fill(0);
    pinCode_ = "0000";
    connectRequestPending_ = false;
    aclConnectRetryCount_ = 0;
    rfcommAclRefreshPending_ = false;
    rfcommConnectPendingAfterAuth_ = false;

    if (aclHandle_ != 0) {
        emitStatus(out, STAGE_PAIRING, "disconnect ACL on peer unbind");
        emitOutbound(
            out,
            EVENT_OUTBOUND_HCI,
            STAGE_PAIRING,
            OPCODE_DISCONNECT,
            hciCommand(OPCODE_DISCONNECT, hciDisconnectPayload(aclHandle_, 0x13)),
            "HCI Disconnect (peer unbound)"
        );
    }

    if (initSequenceComplete_) {
        stage_ = STAGE_USB_READY;
        emitOutbound(
            out,
            EVENT_OUTBOUND_HCI,
            STAGE_USB_READY,
            OPCODE_WRITE_SCAN_ENABLE,
            hciCommand(OPCODE_WRITE_SCAN_ENABLE, {0x03}),
            "Enable Inquiry/Page Scan after unbind"
        );
        emitStatus(out, STAGE_USB_READY, "peer config cleared, ready for pairing");
    }
    return out;
}

}  // namespace hfp
