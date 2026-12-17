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

void HfpStackEngine::handleRfcommUaFrame(std::vector<NativeEvent>& out, uint8_t dlci, uint8_t targetDlci) {
    if (dlci == 0) {
        rfcommMuxEstablished_ = true;
        rfcommReconnectPending_ = false;
        rfcommAclRefreshPending_ = false;
        rfcommTimeoutRecoveryCount_ = 0;
        emitStatus(out, STAGE_L2CAP_CONNECTED, "RFCOMM mux established");
        if (!rfcommDlciEstablished_) {
            auto next = queueRfcommSabm();
            out.insert(out.end(), next.begin(), next.end());
            if (!next.empty()) {
                rfcommSabmSent_ = true;
            }
        }
    } else if (dlci == targetDlci) {
        rfcommPnNegotiated_ = true;
        rfcommDlciEstablished_ = true;
        rfcommReconnectPending_ = false;
        rfcommAclRefreshPending_ = false;
        rfcommTimeoutRecoveryCount_ = 0;
        stage_ = STAGE_RFCOMM_CONNECTED;
        emitStatus(out, STAGE_RFCOMM_CONNECTED, "RFCOMM SABM/UA handshake done");
        auto msc = queueRfcommMscCommand();
        out.insert(out.end(), msc.begin(), msc.end());
    }
}


void HfpStackEngine::handleRfcommSabmFrame(
    std::vector<NativeEvent>& out,
    uint8_t dlci,
    uint8_t targetDlci,
    uint16_t rfcommTxCid
) {
    const uint8_t uaAddress = rfcommAddressByte(dlci, false);
    const std::vector<uint8_t> uaFrame = rfcommBuildFrame(uaAddress, RFCOMM_CTRL_UA_TX, {});
    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        STAGE_RFCOMM_CONNECTED,
        0x1008,
        aclL2capPacket(aclHandle_, rfcommTxCid, uaFrame),
        "RFCOMM UA reply"
    );

    if (dlci == 0) {
        rfcommMuxEstablished_ = true;
        rfcommReconnectPending_ = false;
        rfcommAclRefreshPending_ = false;
        rfcommTimeoutRecoveryCount_ = 0;
        emitStatus(out, STAGE_L2CAP_CONNECTED, "RFCOMM mux established (peer initiated)");
        if (!rfcommDlciEstablished_) {
            auto next = queueRfcommSabm();
            out.insert(out.end(), next.begin(), next.end());
            if (!next.empty()) {
                rfcommSabmSent_ = true;
            }
        }
    } else if (dlci == targetDlci) {
        rfcommPnNegotiated_ = true;
        rfcommDlciEstablished_ = true;
        rfcommReconnectPending_ = false;
        rfcommAclRefreshPending_ = false;
        rfcommTimeoutRecoveryCount_ = 0;
        stage_ = STAGE_RFCOMM_CONNECTED;
        emitStatus(out, STAGE_RFCOMM_CONNECTED, "RFCOMM channel accepted");
        auto msc = queueRfcommMscCommand();
        out.insert(out.end(), msc.begin(), msc.end());
    }
}


void HfpStackEngine::handleRfcommDiscFrame(
    std::vector<NativeEvent>& out,
    uint8_t dlci,
    uint8_t targetDlci,
    uint16_t rfcommTxCid
) {
    const uint8_t uaAddress = rfcommAddressByte(dlci, false);
    const std::vector<uint8_t> uaFrame = rfcommBuildFrame(uaAddress, RFCOMM_CTRL_UA_TX, {});
    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        STAGE_RFCOMM_CONNECTED,
        0x1009,
        aclL2capPacket(aclHandle_, rfcommTxCid, uaFrame),
        "RFCOMM DISC -> UA"
    );

    const int postStage = (scoActive_ && scoHandle_ != 0) ? STAGE_SCO_ACTIVE : STAGE_L2CAP_CONNECTED;
    if (dlci == targetDlci) {
        rfcommDlciEstablished_ = false;
        slcPhase_ = 0;
        rfcommSabmSent_ = false;
        rfcommSabmRetryCount_ = 0;
        rfcommPnNegotiated_ = false;
        rfcommMscSent_ = false;
        rfcommMscExchanged_ = false;
        rfcommReconnectPending_ = false;
        stage_ = postStage;
        asciiControlBuffer_.clear();
        emitStatus(out, postStage, "RFCOMM channel disconnected");

        if (aclHandle_ != 0 && hasTargetAddress_
                && (callActive_ || callSetupActive_ || localAnswerPending_)
                && rfcommDisconnReopenCount_ < 4) {
            rfcommDisconnReopenCount_++;
            emitStatus(out, postStage, "RFCOMM DLCI dropped during call: reopen RFCOMM session");
            auto reopen = queueRfcommSabm();
            out.insert(out.end(), reopen.begin(), reopen.end());
            if (!reopen.empty()) {
                rfcommSabmSent_ = true;
            }
        }
    } else if (dlci == 0) {
        rfcommMuxEstablished_ = false;
        rfcommSabmSent_ = false;
        rfcommSabmRetryCount_ = 0;
        rfcommPnNegotiated_ = false;
        rfcommMscSent_ = false;
        rfcommMscExchanged_ = false;
        rfcommDlciEstablished_ = false;
        slcPhase_ = 0;
        rfcommReconnectPending_ = false;
        stage_ = postStage;
        asciiControlBuffer_.clear();
        emitStatus(out, postStage, "RFCOMM multiplexer disconnected");

        if (aclHandle_ != 0 && hasTargetAddress_
                && (callActive_ || callSetupActive_ || localAnswerPending_)
                && rfcommDisconnReopenCount_ < 4) {
            rfcommDisconnReopenCount_++;
            emitStatus(out, postStage, "RFCOMM mux dropped during call: reopen RFCOMM session");
            auto reopen = queueRfcommSabm();
            out.insert(out.end(), reopen.begin(), reopen.end());
            if (!reopen.empty()) {
                rfcommSabmSent_ = true;
            }
        }
    }
}

}  // namespace hfp
