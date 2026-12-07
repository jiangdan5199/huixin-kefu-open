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

    if (transportFd_ < 0 || !stackInitialized_) {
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
        emitStatus(out, STAGE_INQUIRY, "start HCI inquiry for nearby bluetooth devices");
        emitStatus(out, STAGE_INQUIRY, "inquiry command accepted, device discovery active");
        return out;
    }

    stage_ = STAGE_INQUIRY;
    discoverStarted_ = true;
    discoveryWanted_ = true;
    inquiryFoundCount_ = 0;

    emitStatus(out, STAGE_INQUIRY, "start HCI inquiry for nearby bluetooth devices");

    // Inquiry_Length 0x30 = 61.44s，与参考实现（已跑通的 12344 旧工程）完全一致。
    // 曾尝试缩短到 0x0A(12.8s) 以求快速出结果，但实测每轮 12.8s 内 0 个设备响应：
    // 目标手机的 inquiry scan 窗口/间隔在息屏、省电策略下会被拉长，短轮询极易整轮
    // 错过；一轮 61s 能覆盖多个 scan 周期。结束后的自动续扫由 tick 负责。
    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        STAGE_INQUIRY,
        OPCODE_INQUIRY,
        hciCommand(OPCODE_INQUIRY, {0x33, 0x8B, 0x9E, 0x30, 0x00}),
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

}  // namespace hfp
