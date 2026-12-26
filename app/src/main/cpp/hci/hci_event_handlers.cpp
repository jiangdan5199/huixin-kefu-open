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

std::vector<NativeEvent> HfpStackEngine::handleHciEvent(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    if (bytes.size() < 3) {
        return out;
    }

    const uint8_t eventCode = bytes[1];

    if (eventCode == 0x0F && bytes.size() >= 7) {
        return handleHciCommandStatus(bytes);
    }

    if (eventCode == 0x0E && bytes.size() >= 7) {
        return handleHciCommandComplete(bytes);
    }

    if (eventCode == 0x04 && bytes.size() >= 13) {
        return handleHciConnectionRequest(bytes);
    }

    if (eventCode == 0x2F) {
        return handleHciExtendedInquiryResult(bytes);
    }

    if (eventCode == 0x02 || eventCode == 0x22) {
        return handleHciInquiryResult(bytes);
    }

    if (eventCode == 0x01 && stage_ == STAGE_INQUIRY) {
        return handleHciInquiryComplete(bytes);
    }

    if (eventCode == 0x03 && bytes.size() >= 13) {
        return handleHciConnectionComplete(bytes);
    }

    if (eventCode == 0x08 && bytes.size() >= 7) {
        return handleHciEncryptionChange(bytes);
    }

    if (eventCode == 0x0B && bytes.size() >= 14) {
        return handleHciRemoteSupportedFeaturesComplete(bytes);
    }

    if (eventCode == 0x23 && bytes.size() >= 16) {
        return handleHciRemoteExtendedFeaturesComplete(bytes);
    }

    if (eventCode == 0x17 && bytes.size() >= 9) {
        return handleHciLinkKeyRequest(bytes);
    }

    if (eventCode == 0x16 && bytes.size() >= 9) {
        return handleHciPinCodeRequest(bytes);
    }

    if (eventCode == 0x31 && bytes.size() >= 9) {
        return handleHciIoCapabilityRequest(bytes);
    }

    if (eventCode == 0x33 && bytes.size() >= 13) {
        return handleHciUserConfirmationRequest(bytes);
    }

    if (eventCode == 0x18 && bytes.size() >= 26) {
        return handleHciLinkKeyNotification(bytes);
    }

    if (eventCode == 0x06 && bytes.size() >= 4) {
        return handleHciAuthComplete(bytes);
    }

    if (eventCode == 0x36 && bytes.size() >= 4) {
        return handleHciSimplePairingComplete(bytes);
    }

    if (eventCode == 0x2C && bytes.size() >= 6) {
        return handleHciSyncConnectionComplete(bytes);
    }

    if (eventCode == 0x05 && bytes.size() >= 7) {
        return handleHciDisconnectionComplete(bytes);
    }

    if ((stage_ == STAGE_STACK_INIT || stage_ == STAGE_INQUIRY || stage_ == STAGE_PAIRING)
        && eventCode != 0x13 && eventCode != 0x1B && eventCode != 0x1D
        && eventCode != 0x0E && eventCode != 0x0F) {
        emitStatus(
            out,
            stage_,
            "unhandled HCI event code=0x" + std::to_string(eventCode) +
                " len=" + std::to_string(bytes.size())
        );
    }

    return out;
}


void HfpStackEngine::maybeRequestAuthentication(std::vector<NativeEvent>& out) {
    if (aclHandle_ == 0 || authCommandPending_ || authComplete_) {
        return;
    }

    const std::string activeMac = macToString(activeAddressLe_);
    if (linkKeyDb_.find(activeMac) != linkKeyDb_.end()) {
        emitStatus(out, STAGE_PAIRING, "cached link key available, request authentication to validate bond");
    } else {
        emitStatus(out, STAGE_PAIRING, "request authentication to trigger bonding/pairing");
    }

    std::vector<uint8_t> authPayload;
    authPayload.push_back(static_cast<uint8_t>(aclHandle_ & 0xFF));
    authPayload.push_back(static_cast<uint8_t>((aclHandle_ >> 8) & 0x0F));
    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        STAGE_PAIRING,
        OPCODE_AUTHENTICATION_REQUESTED,
        hciCommand(OPCODE_AUTHENTICATION_REQUESTED, authPayload),
        "HCI Authentication Requested"
    );
    authCommandPending_ = true;
}

}  // namespace hfp
