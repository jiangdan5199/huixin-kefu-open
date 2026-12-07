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

void HfpStackEngine::handleSdpData(std::vector<NativeEvent>& out, const std::vector<uint8_t>& payload) {
    stage_ = STAGE_SDP_DONE;
    const uint8_t ch = extractRfcommChannelFromSdp(payload);
    if (ch != 0) {
        rfcommChannel_ = ch;
    }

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

    emitStatus(out, STAGE_SDP_DONE, "SDP done, RFCOMM channel=" + std::to_string(rfcommChannel_));
    auto rfcomm = queueL2capRfcommConnect();
    out.insert(out.end(), rfcomm.begin(), rfcomm.end());
}


void HfpStackEngine::handleRfcommFrames(
    std::vector<NativeEvent>& out,
    const std::vector<uint8_t>& payload,
    uint16_t l2capCid
) {
    const uint16_t rfcommTxCid = rfcommRemoteCid_ != 0 ? rfcommRemoteCid_ : l2capCid;
    const uint8_t targetDlci = static_cast<uint8_t>(rfcommChannel_ << 1);
    size_t offset = 0;
    while (offset + 4 <= payload.size()) {
        const uint8_t address = payload[offset];
        const uint8_t control = payload[offset + 1];

        size_t headerLen = 3;
        size_t infoLen = 0;
        if ((payload[offset + 2] & 0x01) != 0) {
            infoLen = static_cast<size_t>(payload[offset + 2] >> 1);
        } else {
            if (offset + 4 > payload.size()) {
                break;
            }
            headerLen = 4;
            infoLen = static_cast<size_t>((payload[offset + 2] >> 1) | (payload[offset + 3] << 7));
        }

        const uint8_t dlci = static_cast<uint8_t>(address >> 2);
        const uint8_t frameType = static_cast<uint8_t>(control & 0xEF);

        // In credit-based flow control, peer UIH frames on DLCI may carry
        // an extra credit octet right after the length field. Determine whether
        // credit is present by validating FCS at candidate frame boundaries.
        size_t creditLen = 0;
        if (
            frameType == RFCOMM_CTRL_UIH &&
            dlci != 0 &&
            (control & 0x10) != 0
        ) {
            const uint8_t expectedFcs = rfcommComputeFcs(payload.data() + offset, 2);
            const size_t frameLenNoCredit = headerLen + infoLen + 1;
            const size_t frameLenWithCredit = headerLen + 1 + infoLen + 1;

            const bool noCreditValid =
                (offset + frameLenNoCredit) <= payload.size() &&
                payload[offset + frameLenNoCredit - 1] == expectedFcs;
            const bool withCreditValid =
                (offset + frameLenWithCredit) <= payload.size() &&
                payload[offset + frameLenWithCredit - 1] == expectedFcs;

            if (withCreditValid && !noCreditValid) {
                creditLen = 1;
            }
        }

        const size_t frameLen = headerLen + creditLen + infoLen + 1;
        if (offset + frameLen > payload.size()) {
            break;
        }

        {
            std::ostringstream oss;
            oss << "RFCOMM rx type=0x" << std::hex << std::uppercase
                << std::setw(2) << std::setfill('0') << static_cast<int>(frameType)
                << " dlci=" << std::dec << static_cast<int>(dlci)
                << " info=" << infoLen;
            emitStatus(out, STAGE_L2CAP_CONNECTED, oss.str());

            if (frameType == RFCOMM_CTRL_UIH && dlci == targetDlci) {
                std::ostringstream dataOss;
                dataOss << "RFCOMM target UIH ctrl=0x" << std::hex << std::uppercase
                    << std::setw(2) << std::setfill('0') << static_cast<int>(control)
                    << std::dec << " info=" << infoLen
                    << " credit=" << creditLen;
                emitStatus(out, STAGE_L2CAP_CONNECTED, dataOss.str());
            }
        }

        std::vector<uint8_t> info;
        if (infoLen > 0) {
            info.insert(
                info.end(),
                payload.begin() + static_cast<std::vector<uint8_t>::difference_type>(offset + headerLen + creditLen),
                payload.begin() + static_cast<std::vector<uint8_t>::difference_type>(offset + headerLen + creditLen + infoLen)
            );
        }

        if (frameType == RFCOMM_CTRL_UA) {
            handleRfcommUaFrame(out, dlci, targetDlci);
        } else if (frameType == RFCOMM_CTRL_SABM) {
            handleRfcommSabmFrame(out, dlci, targetDlci, rfcommTxCid);
        } else if (frameType == RFCOMM_CTRL_DISC) {
            handleRfcommDiscFrame(out, dlci, targetDlci, rfcommTxCid);
        } else if (frameType == RFCOMM_CTRL_UIH) {
            handleRfcommUihFrame(out, dlci, targetDlci, control, rfcommTxCid, info);
        }

        offset += frameLen;
    }
}


void HfpStackEngine::handleUnhandledL2capData(
    std::vector<NativeEvent>& out,
    uint16_t l2capCid,
    const std::vector<uint8_t>& payload
) {
    std::ostringstream oss;
    oss << "L2CAP data unhandled cid=0x" << std::hex << std::uppercase
        << std::setw(4) << std::setfill('0') << l2capCid
        << " len=" << std::dec << payload.size();
    emitStatus(out, STAGE_L2CAP_CONNECTED, oss.str());
}

}  // namespace hfp
