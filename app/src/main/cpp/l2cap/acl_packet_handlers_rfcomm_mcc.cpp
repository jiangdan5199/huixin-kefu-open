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

void HfpStackEngine::handleRfcommUihFrame(
    std::vector<NativeEvent>& out,
    uint8_t dlci,
    uint8_t targetDlci,
    uint8_t control,
    uint16_t rfcommTxCid,
    const std::vector<uint8_t>& info
) {
    if (dlci == 0 && !info.empty()) {
        handleRfcommMccFrame(out, targetDlci, rfcommTxCid, info);
    } else if (dlci == targetDlci && !info.empty()) {
        handleRfcommDataFrame(out, control, info);
    }
}


void HfpStackEngine::handleRfcommMccFrame(
    std::vector<NativeEvent>& out,
    uint8_t targetDlci,
    uint16_t rfcommTxCid,
    const std::vector<uint8_t>& info
) {
    uint8_t mccType = 0;
    bool mccCommand = false;
    std::vector<uint8_t> mccValue;

    if (rfcommParseMcc(info, mccType, mccCommand, mccValue)) {
        if (mccType == RFCOMM_MCC_TYPE_PN && mccValue.size() >= 8) {
            const uint8_t pnDlci = static_cast<uint8_t>(mccValue[0] & 0x3F);
            const uint16_t peerMtu = static_cast<uint16_t>(mccValue[4] | (mccValue[5] << 8));
            const uint8_t peerCredits = mccValue[7] == 0 ? 7 : mccValue[7];

            if (mccCommand) {
                const uint16_t agreedMtu =
                    peerMtu == 0 ? RFCOMM_DEFAULT_MTU : std::min<uint16_t>(peerMtu, RFCOMM_DEFAULT_MTU);
                const std::vector<uint8_t> pnRspPayload = rfcommBuildPnPayload(
                    pnDlci,
                    agreedMtu,
                    peerCredits
                );
                const std::vector<uint8_t> pnRspMcc = rfcommBuildMcc(
                    RFCOMM_MCC_TYPE_PN,
                    false,
                    pnRspPayload
                );
                const std::vector<uint8_t> pnRspFrame = rfcommBuildFrame(
                    rfcommAddressByte(0, false),
                    RFCOMM_CTRL_UIH,
                    pnRspMcc
                );
                emitOutbound(
                    out,
                    EVENT_OUTBOUND_HCI,
                    STAGE_L2CAP_CONNECTED,
                    0x1012,
                    aclL2capPacket(aclHandle_, rfcommTxCid, pnRspFrame),
                    "RFCOMM PN response"
                );
            }

            if (pnDlci == targetDlci) {
                rfcommPnNegotiated_ = true;
                emitStatus(out, STAGE_L2CAP_CONNECTED, "RFCOMM PN negotiated");
                if (!rfcommDlciEstablished_) {
                    auto sabm = queueRfcommSabm();
                    out.insert(out.end(), sabm.begin(), sabm.end());
                    if (!sabm.empty()) {
                        rfcommSabmSent_ = true;
                    }
                }
            }
        } else if (mccType == RFCOMM_MCC_TYPE_MSC && mccValue.size() >= 2) {
            const uint8_t mscDlci = static_cast<uint8_t>(mccValue[0] >> 2);

            if (mccCommand) {
                const std::vector<uint8_t> mscRspMcc = rfcommBuildMcc(
                    RFCOMM_MCC_TYPE_MSC,
                    false,
                    mccValue
                );
                const std::vector<uint8_t> mscRspFrame = rfcommBuildFrame(
                    rfcommAddressByte(0, false),
                    RFCOMM_CTRL_UIH,
                    mscRspMcc
                );
                emitOutbound(
                    out,
                    EVENT_OUTBOUND_HCI,
                    STAGE_RFCOMM_CONNECTED,
                    0x1013,
                    aclL2capPacket(aclHandle_, rfcommTxCid, mscRspFrame),
                    "RFCOMM MSC response"
                );
            }

            if (mscDlci == targetDlci) {
                rfcommMscExchanged_ = true;
                emitStatus(out, STAGE_RFCOMM_CONNECTED, "RFCOMM modem status exchange observed");
                if (slcPhase_ == 0) {
                    auto slc = queueSlcCommands();
                    out.insert(out.end(), slc.begin(), slc.end());
                }
            }
        }
    }
}


void HfpStackEngine::handleRfcommDataFrame(
    std::vector<NativeEvent>& out,
    uint8_t control,
    const std::vector<uint8_t>& info
) {
    std::vector<uint8_t> appData = info;
    if ((control & 0x10) != 0 && !appData.empty() && appData[0] <= 0x07) {
        appData.erase(appData.begin());
    }

    if (!rfcommDlciEstablished_) {
        rfcommPnNegotiated_ = true;
        rfcommDlciEstablished_ = true;
        stage_ = STAGE_RFCOMM_CONNECTED;
        emitStatus(out, STAGE_RFCOMM_CONNECTED, "RFCOMM data channel active");
        auto msc = queueRfcommMscCommand();
        out.insert(out.end(), msc.begin(), msc.end());
    }

    auto controlPart = handleAsciiControl(appData);
    out.insert(out.end(), controlPart.begin(), controlPart.end());
}

}  // namespace hfp
