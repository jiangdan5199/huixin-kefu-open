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

void HfpStackEngine::appendSlcAtCommand(
    std::vector<NativeEvent>& out,
    int code,
    const std::string& cmd,
    const std::string& msg
) {
    const uint8_t dlci = static_cast<uint8_t>(rfcommChannel_ << 1);
    const std::vector<uint8_t> info(cmd.begin(), cmd.end());
    const std::vector<uint8_t> frame = rfcommBuildFrame(
        rfcommAddressByte(dlci, true),
        RFCOMM_CTRL_UIH_TX,
        info,
        std::optional<uint8_t>{7}
    );
    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        STAGE_RFCOMM_CONNECTED,
        code,
        aclL2capPacket(aclHandle_, rfcommRemoteCid_, frame),
        msg
    );
    slcCmdSentMs_ = lastProgressMs_;
}


std::vector<NativeEvent> HfpStackEngine::queueSlcCommands() {
    std::vector<NativeEvent> out;
    if (aclHandle_ == 0 || rfcommRemoteCid_ == 0 || !rfcommDlciEstablished_) {
        return out;
    }

    // 协商完成之前保持 STAGE_RFCOMM_CONNECTED，避免 Java 侧把「开始发 AT+BRSF」误判为「HFP 已就绪」
    if (slcPhase_ < 6) {
        stage_ = STAGE_RFCOMM_CONNECTED;
    }

    if (slcPhase_ == 0) {
        slcCmdRetryCount_ = 0;
        emitStatus(out, STAGE_RFCOMM_CONNECTED, "start HFP SLC command exchange (AT+BRSF/CIND/CMER)");
        // BRSF=21 = 0b010101：EC/NR(1) + CLI(4) + Remote volume(16)。
        // 引擎当前未实现 AT+BAC/+BCS 编解码协商及 mSBC 编解码器，不可置 bit5 (Codec Negotiation)。
        // 误置 bit5 会导致远端手机等待协商超时或进入异常状态，引发通话破音、杂音或彻底无声。
        // 使用标准的 BRSF=21 告知远端固定采用标准的 CVSD 8kHz 编码，确保所有手机均能稳定建立通话音频。
        appendSlcAtCommand(out, 0x2001, "AT+BRSF=21\r", "HFP SLC: AT+BRSF");
        slcPhase_ = 1;
        slcCmdRetryCount_ = 0;
    } else if (slcPhase_ == 2) {
        appendSlcAtCommand(out, 0x2002, "AT+CIND=?\r", "HFP SLC: AT+CIND=?");
        slcCmdRetryCount_ = 0;
    } else if (slcPhase_ == 3) {
        appendSlcAtCommand(out, 0x2003, "AT+CIND?\r", "HFP SLC: AT+CIND?");
        slcPhase_ = 4;
        slcCmdRetryCount_ = 0;
    } else if (slcPhase_ == 4) {
        appendSlcAtCommand(out, 0x2004, "AT+CMER=3,0,0,1\r", "HFP SLC: AT+CMER");
        slcPhase_ = 5;
        slcCmdRetryCount_ = 0;
    }
    return out;
}


std::vector<NativeEvent> HfpStackEngine::queueSlcCurrentPhaseRetry() {
    std::vector<NativeEvent> out;
    if (aclHandle_ == 0 || rfcommRemoteCid_ == 0 || !rfcommDlciEstablished_ || slcPhase_ >= 6) {
        return out;
    }

    struct RetrySpec {
        uint8_t phase;
        int code;
        const char* cmd;
        const char* msg;
    };
    static constexpr RetrySpec kSpecs[] = {
        {1, 0x2001, "AT+BRSF=21\r", "HFP SLC retry: AT+BRSF"},
        {2, 0x2002, "AT+CIND=?\r", "HFP SLC retry: AT+CIND=?"},
        {4, 0x2003, "AT+CIND?\r", "HFP SLC retry: AT+CIND?"},
        {5, 0x2004, "AT+CMER=3,0,0,1\r", "HFP SLC retry: AT+CMER"},
    };
    for (const auto& spec : kSpecs) {
        if (spec.phase == slcPhase_) {
            emitStatus(out, STAGE_RFCOMM_CONNECTED, "HFP SLC timeout retry phase=" + std::to_string(slcPhase_));
            appendSlcAtCommand(out, spec.code, spec.cmd, spec.msg);
            break;
        }
    }
    return out;
}


std::vector<NativeEvent> HfpStackEngine::sendHfpAtCommand(const std::string& command) {
    std::vector<NativeEvent> out;
    if (aclHandle_ == 0 || rfcommRemoteCid_ == 0 || !rfcommDlciEstablished_) {
        emitStatus(out, stage_, "drop HFP runtime AT because RFCOMM DLCI is not ready");
        return out;
    }

    if (command.empty()) {
        return out;
    }

    std::string at = command;
    while (!at.empty() && (at.back() == '\n' || at.back() == '\r')) {
        at.pop_back();
    }
    if (at.empty()) {
        return out;
    }

    const std::string runtimeCmd = trimAscii(at);
    const std::string runtimeCmdUpper = toUpperAscii(runtimeCmd);
    const bool slcReady =
        slcPhase_ >= 6 ||
        (stage_ >= STAGE_SCO_ACTIVE && stage_ <= STAGE_READY);
    const bool allowEarlyAta =
        runtimeCmdUpper == "ATA" &&
        callSetupActive_ &&
        !callActive_;
    if (!slcReady && !allowEarlyAta) {
        emitStatus(out, stage_, "drop HFP runtime AT because HFP SLC is not ready");
        return out;
    }

    if (runtimeCmdUpper == "ATA") {
        localOutgoingPending_ = false;
        localAnswerPending_ = true;
        emitStatus(out, STAGE_HFP_SLC, "HFP call event local_answer_request");
    } else if (runtimeCmdUpper == "AT+CHUP") {
        localHangupPending_ = true;
        if (callActive_ || callEverConnected_) {
            emitStatus(out, STAGE_HFP_SLC, "HFP call event local_hangup_request");
        } else if (callSetupActive_) {
            emitStatus(out, STAGE_HFP_SLC, "HFP call event local_cancel_request");
        }
    } else if (runtimeCmdUpper.rfind("ATD", 0) == 0) {
        localOutgoingPending_ = true;
        localHangupPending_ = false;
        localAnswerPending_ = false;
        emitStatus(out, STAGE_HFP_SLC, "HFP call event local_outgoing_request");
    }

    at.push_back('\r');

    const uint8_t dlci = static_cast<uint8_t>(rfcommChannel_ << 1);
    const std::vector<uint8_t> info(at.begin(), at.end());
    const std::vector<uint8_t> frame = rfcommBuildFrame(
        rfcommAddressByte(dlci, true),
        RFCOMM_CTRL_UIH_TX,
        info,
        std::optional<uint8_t>{7}
    );
    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        STAGE_HFP_SLC,
        0x2010,
        aclL2capPacket(aclHandle_, rfcommRemoteCid_, frame),
        "HFP runtime AT command"
    );

    std::string loggedAt = at.substr(0, at.size() - 1);
    if (runtimeCmdUpper.rfind("ATD", 0) == 0 && loggedAt.size() > 3) {
        std::string numberPart = loggedAt.substr(3);
        loggedAt = "ATD" + maskNumberForLog(numberPart);
    }
    emitStatus(out, STAGE_HFP_SLC, "runtime HFP AT sent: " + loggedAt);
    return out;
}



}  // namespace hfp
