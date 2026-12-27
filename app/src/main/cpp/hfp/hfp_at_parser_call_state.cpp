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

void HfpStackEngine::handleCallStateTransitions(
    std::vector<NativeEvent>& out,
    const std::string& text,
    const AsciiCallContext& context
) {
    auto emitCallEvent = [&](const std::string& key, const std::string& detail = std::string()) {
        std::string msg = "HFP call event " + key;
        if (!detail.empty()) {
            msg += " " + detail;
        }
        emitStatus(out, STAGE_READY, msg);
    };

    std::string compactText = text;
    compactText.erase(
        std::remove_if(
            compactText.begin(),
            compactText.end(),
            [](unsigned char c) { return std::isspace(c) != 0; }
        ),
        compactText.end()
    );
    const std::string callIdleSignal = "+CIEV:" + std::to_string(callIndicatorIndex_) + ",0";

    if (context.sawNoCarrier || context.sawBusy || compactText.find(callIdleSignal) != std::string::npos) {
        if (!callActive_) {
            callSetupIndicatorValue_ = 0;
            callSetupActive_ = false;
        }
    }

    callIndicatorValue_ = callActive_ ? std::max(callIndicatorValue_, 1) : 0;
    callSetupIndicatorValue_ = callSetupActive_ ? std::max(callSetupIndicatorValue_, 1) : 0;

    if (!context.hadCallActive && !context.hadCallSetup && callSetupActive_) {
        localHangupPending_ = false;
        localAnswerPending_ = false;
    }

    if (
        text.find("+CIEV") != std::string::npos ||
        text.find("+CLIP") != std::string::npos ||
        text.find("+CLCC") != std::string::npos
    ) {
        markSlcEstablished(out);
        stage_ = STAGE_READY;
        emitStatus(out, STAGE_READY, "call indicator stream active");
    }

    if (callSetupIndicatorValue_ != context.hadCallSetupValue) {
        if (callSetupIndicatorValue_ == 1) {
            if (localOutgoingPending_ && !context.sawRing && !context.sawClip) {
                emitCallEvent("outgoing_alerting");
            } else {
                emitCallEvent("incoming_ringing");
            }
        } else if (callSetupIndicatorValue_ == 2) {
            emitCallEvent("outgoing_dialing");
        } else if (callSetupIndicatorValue_ == 3) {
            emitCallEvent("outgoing_alerting");
        }
    } else if ((context.sawRing || context.sawClip) && !context.hadCallActive && context.hadCallSetupValue != 1 && !localOutgoingPending_) {
        emitCallEvent("incoming_ringing");
    }

    if (callActive_ && !context.hadCallActive) {
        callEverConnected_ = true;
        localOutgoingPending_ = false;
        localAnswerPending_ = false;
        emitCallEvent(
            "connected",
            "call=" + std::to_string(callIndicatorValue_) +
                " setup=" + std::to_string(callSetupIndicatorValue_)
        );
    }

    const bool callStateChanged = (callActive_ != context.hadCallActive) || (callSetupActive_ != context.hadCallSetup);
    if (context.observedCallSignal || callStateChanged) {
        callStateUpdatedMs_ = lastProgressMs_;
        if (callActive_ || callSetupActive_) {
            stage_ = STAGE_READY;
            std::ostringstream oss;
            oss << "HFP call state active call=" << (callActive_ ? 1 : 0)
                << " setup=" << (callSetupActive_ ? 1 : 0);
            emitStatus(out, STAGE_READY, oss.str());

            const bool enteredNewCall = (!context.hadCallActive && !context.hadCallSetup)
                    && (callActive_ || callSetupActive_);
            if (enteredNewCall && !scoActive_) {
                scoRetryBackoffUntilMs_ = 0;
            }
        } else {
            const bool hadCallSession = context.hadCallActive || context.hadCallSetup || context.hadEverConnected;
            if (hadCallSession) {
                if (localHangupPending_) {
                    if (context.hadCallActive || context.hadEverConnected) {
                        emitCallEvent("local_hangup_connected");
                    } else {
                        emitCallEvent("local_cancel");
                    }
                } else if (context.sawBusy || context.sawNoCarrier || context.sawAtError) {
                    if (context.hadCallActive || context.hadEverConnected) {
                        emitCallEvent("remote_hangup_connected");
                    } else {
                        emitCallEvent("rejected_or_failed");
                    }
                } else if (context.hadCallActive || context.hadEverConnected) {
                    emitCallEvent("remote_hangup_connected");
                } else {
                    emitCallEvent("setup_cleared");
                }
            } else if (localOutgoingPending_ || localAnswerPending_) {
                if (context.sawAtError || context.sawNoCarrier || context.sawBusy) {
                    emitCallEvent("rejected_or_failed", context.sawAtError ? "at_error" : "carrier_or_busy");
                }
            }

            if (!scoActive_) {
                scoRequested_ = false;
                scoRetryCount_ = 0;
                scoRetryBackoffUntilMs_ = 0;
                scoPacketBytesHint_ = kScoPacketDefaultBytes;
                scoRxLinearBuffer_.clear();
                scoTxLinearBuffer_.clear();
            }

            callEverConnected_ = false;
            localOutgoingPending_ = false;
            localHangupPending_ = false;
            localAnswerPending_ = false;
            emitStatus(out, STAGE_READY, "HFP call state idle");
        }
    } else if (
        (localOutgoingPending_ || localAnswerPending_) &&
        (context.sawAtError || context.sawNoCarrier || context.sawBusy)
    ) {
        // 对端在尚未下发 +CIEV 前就直接拒绝 ATD/ATA（返回 ERROR / +CME ERROR / BUSY / NO CARRIER）
        emitCallEvent("rejected_or_failed", context.sawAtError ? "at_error" : "carrier_or_busy");
        callEverConnected_ = false;
        localOutgoingPending_ = false;
        localHangupPending_ = false;
        localAnswerPending_ = false;
        emitStatus(out, STAGE_READY, "HFP call state idle");
    }

    if (context.hadCallValue != callIndicatorValue_ || context.hadCallSetupValue != callSetupIndicatorValue_) {
        emitStatus(
            out,
            STAGE_READY,
            "HFP call indicators call=" + std::to_string(callIndicatorValue_) +
                " setup=" + std::to_string(callSetupIndicatorValue_)
        );
    }
}

}  // namespace hfp
