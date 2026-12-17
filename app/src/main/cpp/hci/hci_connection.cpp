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

std::vector<NativeEvent> HfpStackEngine::queueCreateAclConnection() {
    std::vector<NativeEvent> out;
    if (!hasTargetAddress_) {
        emitStatus(out, STAGE_ERROR, "cannot create ACL link without target address");
        return out;
    }

    stage_ = STAGE_PAIRING;
    connectRequestPending_ = false;
    inquiryCancelPending_ = false;
    sdpConfigReqHandled_ = false;
    sdpConfigRspOk_ = false;
    sdpSearchSent_ = false;
    sdpSearchRetryCount_ = 0;
    sdpConnectRequested_ = false;
    authCommandPending_ = false;
    authComplete_ = false;
    encryptionCommandPending_ = false;
    encryptionComplete_ = false;
    aclReassemblyActive_ = false;
    aclReassemblyCid_ = 0;
    aclReassemblyExpectedLen_ = 0;
    aclReassemblyPayload_.clear();
    remoteFeatureFlowPending_ = false;
    remoteExtLastPage_ = 0;
    remoteExtMaxPage_ = 0;
    rfcommConfigReqHandled_ = false;
    rfcommConfigRspOk_ = false;
    rfcommSabmSent_ = false;
    rfcommSabmRetryCount_ = 0;
    rfcommMuxEstablished_ = false;
    rfcommDlciEstablished_ = false;
    rfcommPnNegotiated_ = false;
    rfcommMscSent_ = false;
    rfcommMscExchanged_ = false;
    rfcommReconnectPending_ = false;
    rfcommAclRefreshPending_ = false;
    rfcommTimeoutRecoveryCount_ = 0;
    rfcommConnectPendingAfterAuth_ = false;
    rfcommDisconnReopenCount_ = 0;
    rfcommDeferredReopenPending_ = false;
    lastRfcommConnectAttemptMs_ = 0;
    scoRequested_ = false;
    scoActive_ = false;
    scoHandle_ = 0;
    scoRetryCount_ = 0;
    scoRetryBackoffUntilMs_ = 0;
    scoPacketBytesHint_ = kScoPacketDefaultBytes;
    scoRxLinearBuffer_.clear();
    scoTxLinearBuffer_.clear();
    callActive_ = false;
    callSetupActive_ = false;
    callStateUpdatedMs_ = 0;
    lastClccPollAtMs_ = 0;
    callIndicatorIndex_ = 2;
    callSetupIndicatorIndex_ = 3;
    callIndicatorValue_ = 0;
    callSetupIndicatorValue_ = 0;
    localOutgoingPending_ = false;
    localHangupPending_ = false;
    localAnswerPending_ = false;
    slcPhase_ = 0;
    slcCmdSentMs_ = 0;
    slcCmdRetryCount_ = 0;
    callEverConnected_ = false;
    emitStatus(out, STAGE_PAIRING, "create ACL connection and begin pairing/bonding");

    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        STAGE_PAIRING,
        OPCODE_CREATE_CONNECTION,
        hciCommand(OPCODE_CREATE_CONNECTION, hciCreateConnectionPayload(targetAddressLe_)),
        "HCI Create Connection"
    );

    return out;
}


std::vector<NativeEvent> HfpStackEngine::forceControlLinkReconnect(const std::string& reason) {
    std::vector<NativeEvent> out;

    const std::string reconnectReason = trimAscii(reason).empty() ? "manual" : trimAscii(reason);
    const bool allowIdleStallRecovery =
        reconnectReason.rfind("hfp_slc_stalled", 0) == 0 ||
        reconnectReason.rfind("slc_stalled", 0) == 0;
    const bool callControlWanted = callActive_ || callSetupActive_ || localAnswerPending_ || allowIdleStallRecovery;
    const bool slcReady =
        slcPhase_ >= 6 ||
        (stage_ >= STAGE_SCO_ACTIVE && stage_ <= STAGE_READY);

    if (!callControlWanted) {
        emitStatus(out, stage_, "skip control reconnect: call control not wanted reason=" + reconnectReason);
        return out;
    }

    if (aclHandle_ == 0) {
        emitStatus(out, stage_, "skip control reconnect: ACL not ready reason=" + reconnectReason);
        return out;
    }

    if (slcReady) {
        emitStatus(out, stage_, "skip control reconnect: HFP SLC already ready reason=" + reconnectReason);
        return out;
    }

    rfcommRemoteCid_ = 0;
    rfcommConfigReqHandled_ = false;
    rfcommConfigRspOk_ = false;
    rfcommSabmSent_ = false;
    rfcommSabmRetryCount_ = 0;
    rfcommMuxEstablished_ = false;
    rfcommDlciEstablished_ = false;
    rfcommPnNegotiated_ = false;
    rfcommMscSent_ = false;
    rfcommMscExchanged_ = false;
    rfcommReconnectPending_ = false;
    rfcommAclRefreshPending_ = false;
    rfcommTimeoutRecoveryCount_ = 0;
    rfcommConnectPendingAfterAuth_ = false;
    rfcommDisconnReopenCount_ = 0;
    rfcommDeferredReopenPending_ = false;
    lastRfcommConnectAttemptMs_ = 0;
    slcPhase_ = 0;
    slcCmdSentMs_ = 0;
    slcCmdRetryCount_ = 0;
    asciiControlBuffer_.clear();
    stage_ = STAGE_L2CAP_CONNECTED;

    emitStatus(
        out,
        STAGE_L2CAP_CONNECTED,
        "RFCOMM targeted recovery: reopen RFCOMM channel reason=" + reconnectReason
    );

    auto reopen = queueL2capRfcommConnect();
    out.insert(out.end(), reopen.begin(), reopen.end());
    if (reopen.empty()) {
        emitStatus(out, STAGE_L2CAP_CONNECTED, "skip control reconnect: RFCOMM reopen payload unavailable reason=" + reconnectReason);
    }

    return out;
}



}  // namespace hfp
