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

std::vector<NativeEvent> HfpStackEngine::handleHciEncryptionChange(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    const uint8_t status = bytes[3];
    const uint16_t handle = static_cast<uint16_t>((bytes[4] | (bytes[5] << 8)) & 0x0FFF);
    const uint8_t enabled = bytes[6];

    if (aclHandle_ != 0 && handle == (aclHandle_ & 0x0FFF)) {
        encryptionCommandPending_ = false;

        if (status == 0x00 && enabled != 0x00) {
            encryptionComplete_ = true;
            emitStatus(out, STAGE_PAIRING, "ACL encryption complete");
        } else {
            encryptionComplete_ = true;
            std::ostringstream oss;
            oss << "ACL encryption change status=0x"
                << std::hex << std::uppercase << std::setw(2) << std::setfill('0')
                << static_cast<int>(status)
                << " enabled=0x" << std::setw(2) << static_cast<int>(enabled)
                << ", continue with RFCOMM";
            emitStatus(out, STAGE_PAIRING, oss.str(), status);
        }

        if (rfcommConnectPendingAfterAuth_ && stage_ >= STAGE_SDP_DONE && rfcommRemoteCid_ == 0) {
            auto rfcomm = queueL2capRfcommConnect();
            out.insert(out.end(), rfcomm.begin(), rfcomm.end());
        }
    }
    return out;
}


std::vector<NativeEvent> HfpStackEngine::handleHciSyncConnectionComplete(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    const uint8_t status = bytes[3];
    const uint16_t syncHandle = static_cast<uint16_t>((bytes[4] | (bytes[5] << 8)) & 0x0FFF);
    const std::string completeSummary = scoSetupCompleteSummary(bytes);
    if (status == 0x00) {
        scoHandle_ = syncHandle;
        scoRequested_ = false;
        scoActive_ = true;
        scoRetryCount_ = 0;
        scoRetryBackoffUntilMs_ = 0;
        if (bytes.size() >= 19) {
            const uint16_t txPacketLen = static_cast<uint16_t>(bytes[17] | (bytes[18] << 8));
            if (txPacketLen >= kScoPacketMinBytes && txPacketLen <= kScoPacketMaxBytes) {
                size_t normalizedTx = static_cast<size_t>(txPacketLen) & ~static_cast<size_t>(1);
                if (normalizedTx >= kScoPacketMinBytes) {
                    scoPacketBytesHint_ = normalizedTx;
                }
            }
        }
        scoRxLinearBuffer_.clear();
        scoTxLinearBuffer_.clear();
        stage_ = STAGE_SCO_ACTIVE;
        emitStatus(
            out,
            STAGE_SCO_ACTIVE,
            "SCO audio link active handle=" + std::to_string(scoHandle_) +
                " hint=" + std::to_string(scoPacketBytesHint_) + " " + completeSummary
        );
    } else {
        scoHandle_ = 0;
        scoRequested_ = false;
        scoActive_ = false;
        scoRxLinearBuffer_.clear();
        scoTxLinearBuffer_.clear();
        if (stage_ >= STAGE_HFP_SLC && stage_ <= STAGE_READY) {
            stage_ = STAGE_HFP_SLC;
        }

        const size_t failedProfileIndex = scoLastRequestedProfileIndex(scoRetryCount_);
        const ScoConnectProfile& failedProfile = kScoConnectProfiles[failedProfileIndex];

        if (callActive_ || callSetupActive_) {
            const int64_t baseTs = lastProgressMs_ > 0 ? lastProgressMs_ : 0;
            if (scoRetryBackoffUntilMs_ <= baseTs) {
                const int64_t failBackoffMs =
                    1500 + static_cast<int64_t>(std::min<int>(scoRetryCount_, 5)) * 700;
                scoRetryBackoffUntilMs_ = baseTs + failBackoffMs;
            }

            if (!kScoForceConservativeProfile &&
                status == 0x10 &&
                failedProfileIndex + 1 < kScoConnectProfiles.size()) {
                // Accelerate to next profile on common parameter-compatibility failure.
                scoRetryBackoffUntilMs_ = baseTs + 450;
                const ScoConnectProfile& nextProfile = kScoConnectProfiles[failedProfileIndex + 1];
                emitStatus(
                    out,
                    STAGE_HFP_SLC,
                    "SCO status=16 on profile=" + std::string(failedProfile.tag) +
                        ", fast-switch to " + std::string(nextProfile.tag)
                );
            }

            emitStatus(
                out,
                STAGE_HFP_SLC,
                "SCO setup failed status=" + std::to_string(status) +
                    "(" + hciStatusReason(status) + ") profile=" + std::string(failedProfile.tag) +
                    " " + scoProfileSummary(failedProfile) +
                    " " + completeSummary +
                    " raw=" + hexBytesPreview(bytes) +
                    ", keep HFP and retry during call"
            );
        } else {
            emitStatus(
                out,
                STAGE_HFP_SLC,
                "SCO setup failed status=" + std::to_string(status) +
                    "(" + hciStatusReason(status) + ") profile=" + std::string(failedProfile.tag) +
                    " " + scoProfileSummary(failedProfile) +
                    " " + completeSummary +
                    " raw=" + hexBytesPreview(bytes) +
                    ", keep HFP control link"
            );
        }
    }
    return out;
}


std::vector<NativeEvent> HfpStackEngine::handleHciDisconnectionComplete(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    const uint16_t disconnectedHandle = static_cast<uint16_t>((bytes[4] | (bytes[5] << 8)) & 0x0FFF);
    const uint8_t reason = bytes[6];
    const uint16_t aclHandleMasked = static_cast<uint16_t>(aclHandle_ & 0x0FFF);
    const uint16_t scoHandleMasked = static_cast<uint16_t>(scoHandle_ & 0x0FFF);
    const bool aclMatch = aclHandle_ != 0 && disconnectedHandle == aclHandleMasked;
    const bool scoMatch = scoHandle_ != 0 && disconnectedHandle == scoHandleMasked;

    if (!aclMatch) {
        scoRequested_ = false;
        if (scoMatch) {
            scoActive_ = false;
            scoHandle_ = 0;
            scoPacketBytesHint_ = kScoPacketDefaultBytes;
            scoRxLinearBuffer_.clear();
            scoTxLinearBuffer_.clear();
            if (stage_ == STAGE_SCO_ACTIVE) {
                stage_ = STAGE_HFP_SLC;
            }
            emitStatus(
                out,
                STAGE_HFP_SLC,
                "SCO disconnected handle=" + std::to_string(disconnectedHandle) +
                    " reason=" + std::to_string(reason)
            );

            // Some phones terminate SCO with reason=19 when remote party hangs up OR when switching audio to Earpiece/WeChat.
            // If local hangup was requested, clear immediately; otherwise poll AT+CLCC to confirm before treating as hung up.
            if (reason == 19 && (callActive_ || callSetupActive_)) {
                if (localHangupPending_) {
                    const bool hadEverConnected = callEverConnected_ || callActive_;
                    callActive_ = false;
                    callSetupActive_ = false;
                    callSetupIndicatorValue_ = 0;
                    callIndicatorValue_ = 0;
                    callStateUpdatedMs_ = lastProgressMs_;
                    emitStatus(out, STAGE_READY,
                            hadEverConnected ? "HFP call event local_hangup_connected" : "HFP call event local_cancel");
                    emitStatus(out, STAGE_READY, "HFP call state idle");
                    emitStatus(out, STAGE_READY, "HFP call indicators call=0 setup=0");
                    scoRequested_ = false;
                    scoRetryCount_ = 0;
                    scoRetryBackoffUntilMs_ =
                        std::max<int64_t>(scoRetryBackoffUntilMs_, lastProgressMs_ + 2500);
                    callEverConnected_ = false;
                    localOutgoingPending_ = false;
                    localHangupPending_ = false;
                    localAnswerPending_ = false;
                    scoReason19VerifyPending_ = false;
                    scoReason19ClccSent_ = false;
                } else {
                    scoReason19VerifyPending_ = true;
                    scoReason19ClccSent_ = false;
                    scoReason19VerifySinceMs_ = lastProgressMs_;
                    lastClccPollAtMs_ = 0;
                    scoRetryBackoffUntilMs_ =
                        std::max<int64_t>(scoRetryBackoffUntilMs_, lastProgressMs_ + 2000);
                    emitStatus(out, STAGE_READY, "SCO reason=19 verify via AT+CLCC");
                }
            }
        } else {
            emitStatus(
                out,
                stage_,
                "non-ACL disconnection ignored handle=" + std::to_string(disconnectedHandle) +
                    " reason=" + std::to_string(reason)
            );
        }
        return out;
    }

    aclHandle_ = 0;
    sdpRemoteCid_ = 0;
    rfcommRemoteCid_ = 0;
    aclReassemblyActive_ = false;
    aclReassemblyCid_ = 0;
    aclReassemblyExpectedLen_ = 0;
    aclReassemblyPayload_.clear();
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
    callIndicatorValue_ = 0;
    callSetupIndicatorValue_ = 0;
    localOutgoingPending_ = false;
    localHangupPending_ = false;
    localAnswerPending_ = false;
    callEverConnected_ = false;
    scoReason19VerifyPending_ = false;
    scoReason19ClccSent_ = false;
    scoReason19VerifySinceMs_ = 0;
    discoverStarted_ = false;
    inquiryCancelPending_ = false;
    authCommandPending_ = false;
    authComplete_ = false;
    encryptionCommandPending_ = false;
    encryptionComplete_ = false;
    remoteFeatureFlowPending_ = false;
    remoteExtLastPage_ = 0;
    remoteExtMaxPage_ = 0;
    sdpConfigReqHandled_ = false;
    sdpConfigRspOk_ = false;
    sdpSearchSent_ = false;
    sdpSearchRetryCount_ = 0;
    sdpConnectRequested_ = false;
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
    rfcommTimeoutRecoveryCount_ = 0;
    rfcommConnectPendingAfterAuth_ = false;
    rfcommDeferredReopenPending_ = false;
    rfcommDisconnReopenCount_ = 0;
    lastRfcommConnectAttemptMs_ = 0;
    stage_ = STAGE_USB_READY;
    emitStatus(
        out,
        STAGE_ERROR,
        "ACL disconnected handle=" + std::to_string(disconnectedHandle) +
            " reason=" + std::to_string(reason) + "(" + hciStatusReason(reason) + ")",
        reason
    );

    if (rfcommAclRefreshPending_ && hasTargetAddress_) {
        rfcommAclRefreshPending_ = false;
        emitStatus(out, STAGE_PAIRING, "ACL refresh complete, recreate ACL connection");
        auto aclRetry = queueCreateAclConnection();
        out.insert(out.end(), aclRetry.begin(), aclRetry.end());
    } else {
        rfcommAclRefreshPending_ = false;
    }

    return out;
}

}  // namespace hfp
