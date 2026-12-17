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

void HfpStackEngine::handleL2capInfoRequest(
    std::vector<NativeEvent>& out,
    const std::vector<uint8_t>& payload,
    size_t sigOffset,
    uint8_t identifier,
    uint16_t sigLen
) {
    if (sigLen >= 2) {
        const uint16_t infoType = static_cast<uint16_t>(payload[sigOffset + 4] | (payload[sigOffset + 5] << 8));
        std::vector<uint8_t> infoRsp = {
            0x0B,
            identifier,
            0x04,
            0x00,
            static_cast<uint8_t>(infoType & 0xFF),
            static_cast<uint8_t>((infoType >> 8) & 0xFF),
            0x01,
            0x00,
        };
        emitOutbound(
            out,
            EVENT_OUTBOUND_HCI,
            STAGE_L2CAP_CONNECTED,
            0x101B,
            aclL2capPacket(aclHandle_, 0x0001, infoRsp),
            "L2CAP info response (not supported)"
        );

        std::ostringstream oss;
        oss << "L2CAP info req type=0x" << std::hex << std::uppercase
            << std::setw(4) << std::setfill('0') << infoType
            << " -> rsp unsupported";
        emitStatus(out, STAGE_L2CAP_CONNECTED, oss.str());
    }
}


void HfpStackEngine::handleL2capConnectionResponse(
    std::vector<NativeEvent>& out,
    const std::vector<uint8_t>& payload,
    size_t sigOffset,
    uint16_t sigLen
) {
    if (sigLen >= 8) {
        const uint16_t dstCid = static_cast<uint16_t>(payload[sigOffset + 4] | (payload[sigOffset + 5] << 8));
        const uint16_t srcCid = static_cast<uint16_t>(payload[sigOffset + 6] | (payload[sigOffset + 7] << 8));
        const uint16_t result = static_cast<uint16_t>(payload[sigOffset + 8] | (payload[sigOffset + 9] << 8));

        {
            std::ostringstream oss;
            oss << "L2CAP conn rsp dst=0x" << std::hex << std::uppercase
                << std::setw(4) << std::setfill('0') << dstCid
                << " src=0x" << std::setw(4) << srcCid
                << " result=0x" << std::setw(4) << result;
            emitStatus(out, STAGE_L2CAP_CONNECTED, oss.str());
        }

        // Observed on this controller: connection response carries
        // [remote cid, local cid] ordering in this packet stream.
        if (result == 0x0000 && srcCid == sdpLocalCid_) {
            sdpRemoteCid_ = dstCid;
            sdpConfigReqHandled_ = false;
            sdpConfigRspOk_ = false;
            sdpSearchSent_ = false;
            sdpSearchRetryCount_ = 0;
            stage_ = STAGE_L2CAP_CONNECTED;
            emitStatus(out, STAGE_L2CAP_CONNECTED, "L2CAP SDP channel connected");

            emitOutbound(out, EVENT_OUTBOUND_HCI, STAGE_L2CAP_CONNECTED, 0x1005,
                         aclL2capPacket(aclHandle_, 0x0001, l2capConfigReqPayload(sdpRemoteCid_)),
                         "L2CAP config req for SDP");
        }

        if (result == 0x0000 && srcCid == rfcommLocalCid_) {
            const int postStage = (scoActive_ && scoHandle_ != 0) ? STAGE_SCO_ACTIVE : STAGE_L2CAP_CONNECTED;
            rfcommRemoteCid_ = dstCid;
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
            rfcommDeferredReopenPending_ = false;
            stage_ = postStage;
            {
                std::ostringstream oss;
                oss << "L2CAP RFCOMM channel connected localCid=0x" << std::hex << std::uppercase
                    << std::setw(4) << std::setfill('0') << srcCid
                    << " remoteCid=0x" << std::setw(4) << dstCid
                    << " rfcommChannel=" << std::dec << static_cast<int>(rfcommChannel_);
                emitStatus(out, postStage, oss.str());
            }
            emitOutbound(out, EVENT_OUTBOUND_HCI, postStage, 0x1006,
                         aclL2capPacket(aclHandle_, 0x0001, l2capConfigReqPayload(rfcommRemoteCid_)),
                         "L2CAP config req for RFCOMM");
        } else if (result > 0x0001 && srcCid == rfcommLocalCid_) {
            const int postStage = (scoActive_ && scoHandle_ != 0) ? STAGE_SCO_ACTIVE : STAGE_L2CAP_CONNECTED;
            rfcommRemoteCid_ = 0;
            if ((callActive_ || callSetupActive_ || localAnswerPending_) && rfcommDisconnReopenCount_ < 4) {
                rfcommDeferredReopenPending_ = true;
            }
            std::ostringstream oss;
            oss << "L2CAP RFCOMM conn refused result=0x" << std::hex << std::uppercase
                << std::setw(4) << std::setfill('0') << result;
            emitStatus(out, postStage, oss.str());
        }
    }
}


void HfpStackEngine::handleL2capConfigRequest(
    std::vector<NativeEvent>& out,
    const std::vector<uint8_t>& payload,
    size_t sigOffset,
    uint8_t identifier,
    uint16_t sigLen
) {
    if (sigLen >= 4) {
        const uint16_t dstCid = static_cast<uint16_t>(payload[sigOffset + 4] | (payload[sigOffset + 5] << 8));
        uint16_t rspSrcCid = dstCid;
        if (dstCid == sdpLocalCid_ && sdpRemoteCid_ != 0) {
            rspSrcCid = sdpRemoteCid_;
        } else if (dstCid == rfcommLocalCid_ && rfcommRemoteCid_ != 0) {
            rspSrcCid = rfcommRemoteCid_;
        }

        std::vector<uint8_t> cfgRsp = {
            0x05,
            identifier,
            0x06,
            0x00,
            static_cast<uint8_t>(rspSrcCid & 0xFF),
            static_cast<uint8_t>((rspSrcCid >> 8) & 0xFF),
            0x00,
            0x00,
            0x00,
            0x00,
        };
        emitOutbound(out, EVENT_OUTBOUND_HCI, STAGE_L2CAP_CONNECTED, 0x1007,
                     aclL2capPacket(aclHandle_, 0x0001, cfgRsp), "L2CAP config rsp");

        if (dstCid == sdpLocalCid_) {
            sdpConfigReqHandled_ = true;
            emitStatus(out, STAGE_L2CAP_CONNECTED, "L2CAP SDP config req handled");
            maybeSendSdpSearch(out);
        }

        if (dstCid == rfcommLocalCid_) {
            rfcommConfigReqHandled_ = true;
            emitStatus(out, (scoActive_ && scoHandle_ != 0) ? STAGE_SCO_ACTIVE : STAGE_L2CAP_CONNECTED,
                       "L2CAP RFCOMM config req handled");
        }
    }
}


void HfpStackEngine::handleL2capConfigResponse(
    std::vector<NativeEvent>& out,
    const std::vector<uint8_t>& payload,
    size_t sigOffset,
    uint16_t sigLen
) {
    if (sigLen >= 6) {
        const uint16_t srcCid = static_cast<uint16_t>(payload[sigOffset + 4] | (payload[sigOffset + 5] << 8));
        const uint16_t result = static_cast<uint16_t>(payload[sigOffset + 8] | (payload[sigOffset + 9] << 8));
        {
            std::ostringstream oss;
            oss << "L2CAP cfg rsp src=0x" << std::hex << std::uppercase
                << std::setw(4) << std::setfill('0') << srcCid
                << " result=0x" << std::setw(4) << result;
            emitStatus(out, STAGE_L2CAP_CONNECTED, oss.str());
        }
        if (result == 0x0000) {
            const bool sdpCfgMatch =
                srcCid == sdpLocalCid_ ||
                (sdpRemoteCid_ != 0 && srcCid == sdpRemoteCid_);
            if (sdpCfgMatch) {
                sdpConfigRspOk_ = true;
                emitStatus(out, STAGE_L2CAP_CONNECTED, "L2CAP SDP config rsp ok");
                maybeSendSdpSearch(out);
            }

            const bool rfcommCfgMatch =
                srcCid == rfcommLocalCid_ ||
                (rfcommRemoteCid_ != 0 && srcCid == rfcommRemoteCid_);
            if (rfcommCfgMatch) {
                rfcommConfigRspOk_ = true;
                emitStatus(out, (scoActive_ && scoHandle_ != 0) ? STAGE_SCO_ACTIVE : STAGE_L2CAP_CONNECTED,
                           "L2CAP RFCOMM config rsp ok");
            }
        }
    }
}

}  // namespace hfp
