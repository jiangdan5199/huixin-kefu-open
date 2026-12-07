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

void HfpStackEngine::handleL2capDisconnectRequest(
    std::vector<NativeEvent>& out,
    const std::vector<uint8_t>& payload,
    size_t sigOffset,
    uint8_t identifier,
    uint16_t sigLen
) {
    if (sigLen >= 4) {
        const uint16_t dstCid = static_cast<uint16_t>(payload[sigOffset + 4] | (payload[sigOffset + 5] << 8));
        const uint16_t srcCid = static_cast<uint16_t>(payload[sigOffset + 6] | (payload[sigOffset + 7] << 8));

        std::vector<uint8_t> discRsp = {
            0x07,
            identifier,
            0x04,
            0x00,
            static_cast<uint8_t>(dstCid & 0xFF),
            static_cast<uint8_t>((dstCid >> 8) & 0xFF),
            static_cast<uint8_t>(srcCid & 0xFF),
            static_cast<uint8_t>((srcCid >> 8) & 0xFF),
        };
        emitOutbound(
            out,
            EVENT_OUTBOUND_HCI,
            STAGE_L2CAP_CONNECTED,
            0x101C,
            aclL2capPacket(aclHandle_, 0x0001, discRsp),
            "L2CAP disconn rsp"
        );

        const bool sdpMatch =
            dstCid == sdpLocalCid_ || dstCid == sdpRemoteCid_ ||
            srcCid == sdpLocalCid_ || srcCid == sdpRemoteCid_;
        const bool rfcommMatch =
            dstCid == rfcommLocalCid_ || dstCid == rfcommRemoteCid_ ||
            srcCid == rfcommLocalCid_ || srcCid == rfcommRemoteCid_;

        if (sdpMatch) {
            sdpRemoteCid_ = 0;
            sdpConfigReqHandled_ = false;
            sdpConfigRspOk_ = false;
            sdpSearchSent_ = false;
            sdpSearchRetryCount_ = 0;
        }

        if (rfcommMatch) {
            const bool reconnectAfterDisconn = rfcommReconnectPending_;
            const bool recoverDuringCall =
                aclHandle_ != 0 &&
                hasTargetAddress_ &&
                (callActive_ || callSetupActive_ || localAnswerPending_);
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
            stage_ = STAGE_L2CAP_CONNECTED;

            if ((reconnectAfterDisconn || recoverDuringCall) && aclHandle_ != 0) {
                emitStatus(
                    out,
                    STAGE_L2CAP_CONNECTED,
                    reconnectAfterDisconn
                        ? "RFCOMM timeout recovery: reopen RFCOMM channel"
                        : "RFCOMM control channel dropped during call: reopen RFCOMM channel"
                );
                auto reopen = queueL2capRfcommConnect();
                out.insert(out.end(), reopen.begin(), reopen.end());
            }
        }

        std::ostringstream oss;
        oss << "L2CAP disconn req dst=0x" << std::hex << std::uppercase
            << std::setw(4) << std::setfill('0') << dstCid
            << " src=0x" << std::setw(4) << srcCid
            << " handled";
        emitStatus(out, STAGE_L2CAP_CONNECTED, oss.str());
    }
}


void HfpStackEngine::handleL2capDisconnectResponse(
    std::vector<NativeEvent>& out,
    const std::vector<uint8_t>& payload,
    size_t sigOffset,
    uint16_t sigLen
) {
    if (sigLen >= 4) {
        const uint16_t dstCid = static_cast<uint16_t>(payload[sigOffset + 4] | (payload[sigOffset + 5] << 8));
        const uint16_t srcCid = static_cast<uint16_t>(payload[sigOffset + 6] | (payload[sigOffset + 7] << 8));
        const bool rfcommMatch =
            dstCid == rfcommLocalCid_ || dstCid == rfcommRemoteCid_ ||
            srcCid == rfcommLocalCid_ || srcCid == rfcommRemoteCid_;

        if (rfcommMatch) {
            const bool reconnectAfterDisconn = rfcommReconnectPending_;
            const bool recoverDuringCall =
                aclHandle_ != 0 &&
                hasTargetAddress_ &&
                (callActive_ || callSetupActive_ || localAnswerPending_);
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
            stage_ = STAGE_L2CAP_CONNECTED;
            asciiControlBuffer_.clear();

            if ((reconnectAfterDisconn || recoverDuringCall) && aclHandle_ != 0) {
                emitStatus(
                    out,
                    STAGE_L2CAP_CONNECTED,
                    reconnectAfterDisconn
                        ? "RFCOMM timeout recovery: reopen RFCOMM channel"
                        : "RFCOMM control channel dropped during call: reopen RFCOMM channel"
                );
                auto reopen = queueL2capRfcommConnect();
                out.insert(out.end(), reopen.begin(), reopen.end());
            }
        }

        std::ostringstream oss;
        oss << "L2CAP disconn rsp dst=0x" << std::hex << std::uppercase
            << std::setw(4) << std::setfill('0') << dstCid
            << " src=0x" << std::setw(4) << srcCid;
        emitStatus(out, STAGE_L2CAP_CONNECTED, oss.str());
    }
}


void HfpStackEngine::handleL2capSignallingUnhandled(
    std::vector<NativeEvent>& out,
    uint8_t code,
    uint8_t identifier,
    uint16_t sigLen
) {
    std::ostringstream oss;
    oss << "L2CAP sig unhandled code=0x" << std::hex << std::uppercase
        << std::setw(2) << std::setfill('0') << static_cast<int>(code)
        << " id=0x" << std::setw(2) << static_cast<int>(identifier)
        << " len=" << std::dec << sigLen;
    emitStatus(out, STAGE_L2CAP_CONNECTED, oss.str());
}

}  // namespace hfp
