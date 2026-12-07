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

std::vector<NativeEvent> HfpStackEngine::queueRfcommPnCommand() {
    std::vector<NativeEvent> out;
    if (aclHandle_ == 0 || rfcommRemoteCid_ == 0 || !rfcommMuxEstablished_ || rfcommPnNegotiated_) {
        return out;
    }

    const uint8_t dlci = static_cast<uint8_t>(rfcommChannel_ << 1);
    const uint16_t mtu = RFCOMM_DEFAULT_MTU;
    const std::vector<uint8_t> pnPayload = rfcommBuildPnPayload(dlci, mtu, 7);
    const std::vector<uint8_t> mcc = rfcommBuildMcc(RFCOMM_MCC_TYPE_PN, true, pnPayload);
    const std::vector<uint8_t> frame = rfcommBuildFrame(rfcommAddressByte(0, true), RFCOMM_CTRL_UIH, mcc);

    const uint16_t targetCid = rfcommRemoteCid_;
    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        STAGE_L2CAP_CONNECTED,
        0x1010,
        aclL2capPacket(aclHandle_, targetCid, frame),
        "RFCOMM PN command"
    );

    std::ostringstream oss;
    oss << "RFCOMM PN negotiation requested cid=0x" << std::hex << std::uppercase
        << std::setw(4) << std::setfill('0') << targetCid;
    emitStatus(out, STAGE_L2CAP_CONNECTED, oss.str());
    return out;
}


std::vector<NativeEvent> HfpStackEngine::queueRfcommSabm() {
    std::vector<NativeEvent> out;
    if (aclHandle_ == 0 || rfcommRemoteCid_ == 0 || rfcommDlciEstablished_) {
        return out;
    }

    if (rfcommMuxEstablished_ && !rfcommPnNegotiated_) {
        auto pn = queueRfcommPnCommand();
        out.insert(out.end(), pn.begin(), pn.end());
        return out;
    }

    const uint8_t dlci = rfcommMuxEstablished_ ? static_cast<uint8_t>(rfcommChannel_ << 1) : 0x00;
    const uint8_t sabmAttempt = rfcommSabmRetryCount_;
    const uint16_t primaryCid = rfcommRemoteCid_;

    auto emitSabmFrame = [&](uint16_t cid, uint8_t address, uint8_t control, int code, const std::string& label) {
        const std::vector<uint8_t> frame = rfcommBuildFrame(address, control, {});
        emitOutbound(
            out,
            EVENT_OUTBOUND_HCI,
            STAGE_L2CAP_CONNECTED,
            code,
            aclL2capPacket(aclHandle_, cid, frame),
            label
        );

        std::ostringstream oss;
        oss << "RFCOMM SABM tx " << label
            << " cid=0x" << std::hex << std::uppercase << std::setw(4) << std::setfill('0') << cid
            << " addr=0x" << std::setw(2) << static_cast<int>(address)
            << " ctrl=0x" << std::setw(2) << static_cast<int>(control)
            << " fcs=0x" << std::setw(2) << static_cast<int>(frame.back());
        emitStatus(out, dlci == 0 ? STAGE_L2CAP_CONNECTED : STAGE_RFCOMM_CONNECTED, oss.str());
    };

    const uint8_t primaryAddress = rfcommAddressByte(dlci, true);
    emitSabmFrame(
        primaryCid,
        primaryAddress,
        RFCOMM_CTRL_SABM_TX,
        0x1004,
        dlci == 0 ? "RFCOMM mux SABM" : "RFCOMM DLCI SABM"
    );

    // Keep first attempt strict and original-like. Expand compatibility only on retries.
    if (dlci == 0 && sabmAttempt >= 1) {
        const uint8_t compatAddress = rfcommAddressByte(dlci, false);
        if (compatAddress != primaryAddress) {
            emitSabmFrame(primaryCid, compatAddress, RFCOMM_CTRL_SABM_TX, 0x1015, "RFCOMM mux SABM compat-cr0");
        }
    }

    if (dlci == 0 && sabmAttempt >= 2) {
        emitSabmFrame(primaryCid, primaryAddress, RFCOMM_CTRL_SABM, 0x1019, "RFCOMM mux SABM compat-ctrl2F");
    }

    return out;
}


std::vector<NativeEvent> HfpStackEngine::queueRfcommMscCommand() {
    std::vector<NativeEvent> out;
    if (aclHandle_ == 0 || rfcommRemoteCid_ == 0 || !rfcommDlciEstablished_ || rfcommMscSent_) {
        return out;
    }

    const uint8_t dlci = static_cast<uint8_t>(rfcommChannel_ << 1);
    const std::vector<uint8_t> mscPayload = rfcommBuildMscPayload(dlci, RFCOMM_DEFAULT_MSC_SIGNALS);
    const std::vector<uint8_t> mcc = rfcommBuildMcc(RFCOMM_MCC_TYPE_MSC, true, mscPayload);
    const std::vector<uint8_t> frame = rfcommBuildFrame(rfcommAddressByte(0, true), RFCOMM_CTRL_UIH, mcc);

    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        STAGE_RFCOMM_CONNECTED,
        0x1011,
        aclL2capPacket(aclHandle_, rfcommRemoteCid_, frame),
        "RFCOMM MSC command"
    );

    rfcommMscSent_ = true;
    emitStatus(out, STAGE_RFCOMM_CONNECTED, "RFCOMM modem status exchange requested");
    return out;
}



}  // namespace hfp
