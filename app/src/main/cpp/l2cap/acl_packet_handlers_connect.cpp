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

std::vector<NativeEvent> HfpStackEngine::queueL2capSdpConnect() {
    std::vector<NativeEvent> out;
    if (aclHandle_ == 0) {
        return out;
    }

    sdpConnectRequested_ = true;

    const std::vector<uint8_t> req = l2capConnReqPayload(PSM_SDP, sdpLocalCid_);
    emitOutbound(out, EVENT_OUTBOUND_HCI, STAGE_ACL_CONNECTED, 0x1001,
                 aclL2capPacket(aclHandle_, 0x0001, req), "L2CAP connection request for SDP");
    return out;
}


std::vector<NativeEvent> HfpStackEngine::queueL2capRfcommConnect() {
    std::vector<NativeEvent> out;
    if (aclHandle_ == 0) {
        return out;
    }

    if (!authComplete_) {
        rfcommConnectPendingAfterAuth_ = true;
        emitStatus(out, STAGE_SDP_DONE, "defer RFCOMM L2CAP connect until authentication complete");
        return out;
    }

    if (!encryptionComplete_) {
        rfcommConnectPendingAfterAuth_ = true;
        if (!encryptionCommandPending_ && aclHandle_ != 0) {
            std::vector<uint8_t> encPayload;
            encPayload.push_back(static_cast<uint8_t>(aclHandle_ & 0xFF));
            encPayload.push_back(static_cast<uint8_t>((aclHandle_ >> 8) & 0x0F));
            encPayload.push_back(0x01);
            emitOutbound(
                out,
                EVENT_OUTBOUND_HCI,
                STAGE_SDP_DONE,
                OPCODE_SET_CONNECTION_ENCRYPTION,
                hciCommand(OPCODE_SET_CONNECTION_ENCRYPTION, encPayload),
                "HCI Set Connection Encryption"
            );
            encryptionCommandPending_ = true;
        }
        emitStatus(out, STAGE_SDP_DONE, "defer RFCOMM L2CAP connect until ACL encryption complete");
        return out;
    }

    slcPhase_ = 0;
    asciiControlBuffer_.clear();
    rfcommConnectPendingAfterAuth_ = false;
    rfcommDeferredReopenPending_ = false;

    // 每次发起新的 RFCOMM L2CAP 连接都轮换本地 CID（0x0041~0x004E），防止旧通道断连回包误伤新通道
    rfcommLocalCid_ = (rfcommLocalCid_ < 0x0041 || rfcommLocalCid_ >= 0x004E)
        ? 0x0041
        : static_cast<uint16_t>(rfcommLocalCid_ + 1);
    rfcommRemoteCid_ = 0;
    lastRfcommConnectAttemptMs_ = lastTickNowMs_;

    const int emitStage = (scoActive_ && scoHandle_ != 0) ? STAGE_SCO_ACTIVE : STAGE_SDP_DONE;
    const std::vector<uint8_t> req = l2capConnReqPayload(PSM_RFCOMM, rfcommLocalCid_);
    {
        std::ostringstream oss;
        oss << "RFCOMM L2CAP connect request psm=0x" << std::hex << std::uppercase
            << std::setw(4) << std::setfill('0') << PSM_RFCOMM
            << " localCid=0x" << std::setw(4) << rfcommLocalCid_;
        emitStatus(out, emitStage, oss.str());
    }
    emitOutbound(out, EVENT_OUTBOUND_HCI, emitStage, 0x1002,
                 aclL2capPacket(aclHandle_, 0x0001, req), "L2CAP connection request for RFCOMM");
    return out;
}

void HfpStackEngine::resetRfcommChannelState(bool resetRecoveryCounters) {
    rfcommRemoteCid_ = 0;
    rfcommConfigReqHandled_ = false;
    rfcommConfigRspOk_ = false;
    rfcommSabmSent_ = false;
    rfcommSabmRetryCount_ = 0;
    rfcommMuxEstablished_ = false;
    rfcommDlciEstablished_ = false;
    slcPhase_ = 0;
    rfcommPnNegotiated_ = false;
    rfcommMscSent_ = false;
    rfcommMscExchanged_ = false;
    rfcommReconnectPending_ = false;
    rfcommAclRefreshPending_ = false;
    asciiControlBuffer_.clear();
    if (resetRecoveryCounters) {
        rfcommDisconnReopenCount_ = 0;
        rfcommDeferredReopenPending_ = false;
    }
}

}  // namespace hfp
