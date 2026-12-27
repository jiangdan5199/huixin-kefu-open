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

void HfpStackEngine::handleCallIndicators(
    std::vector<NativeEvent>& out,
    const std::string& text,
    const std::string& upperText,
    AsciiCallContext& context
) {
    context.hadCallActive = callActive_;
    context.hadCallSetup = callSetupActive_;
    context.hadCallValue = callIndicatorValue_;
    context.hadCallSetupValue = callSetupIndicatorValue_;
    context.hadEverConnected = callEverConnected_;
    context.observedCallSignal = false;

    context.sawRing = upperText.find("RING") != std::string::npos;
    context.sawClip = upperText.find("+CLIP") != std::string::npos;
    context.sawNoCarrier = upperText.find("NO CARRIER") != std::string::npos;
    context.sawBusy = upperText.find("BUSY") != std::string::npos;
    auto containsStandaloneError = [](const std::string& upper) -> bool {
        if (upper.find("+CME ERROR") != std::string::npos) {
            return true;
        }
        size_t pos = upper.find("ERROR");
        while (pos != std::string::npos) {
            const bool leftBoundary = pos == 0 || !std::isalnum(static_cast<unsigned char>(upper[pos - 1]));
            const size_t after = pos + 5;
            const bool rightBoundary = after >= upper.size() || !std::isalnum(static_cast<unsigned char>(upper[after]));
            if (leftBoundary && rightBoundary) {
                return true;
            }
            pos = upper.find("ERROR", after);
        }
        return false;
    };
    context.sawAtError = containsStandaloneError(upperText);

    auto normalizeCallerNumber = [&](std::string value) {
        value = trimAscii(std::move(value));
        std::string normalized;
        normalized.reserve(value.size());
        for (char ch : value) {
            const bool isDigit = ch >= '0' && ch <= '9';
            if (isDigit || ch == '+' || ch == '*' || ch == '#') {
                normalized.push_back(ch);
            }
        }
        return normalized;
    };

    auto emitCallPartyNumber = [&](const std::string& raw, const std::string& prefix, const std::string& source) {
        const std::string normalized = normalizeCallerNumber(raw);
        if (normalized.empty()) {
            return;
        }

        emitStatus(
            out,
            STAGE_READY,
            prefix + maskNumberForLog(normalized) + " source=" + source
        );
    };

    auto emitCallerNumber = [&](const std::string& raw, const std::string& source) {
        emitCallPartyNumber(raw, "HFP caller number=", source);
    };

    auto emitDialedNumber = [&](const std::string& raw, const std::string& source) {
        emitCallPartyNumber(raw, "HFP dialed number=", source);
    };

    if (context.sawRing || context.sawClip) {
        context.observedCallSignal = true;
        if (callSetupIndicatorValue_ == 0 && !callActive_) {
            callSetupIndicatorValue_ = 1;
        }
        callSetupActive_ = callSetupIndicatorValue_ > 0;
        emitStatus(out, STAGE_READY, "HFP incoming ring detected");
    }

    if (context.sawClip) {
        size_t clipScanPos = 0;
        while (clipScanPos < upperText.size()) {
            const size_t tagPos = upperText.find("+CLIP", clipScanPos);
            if (tagPos == std::string::npos) {
                break;
            }

            size_t lineEnd = text.find_first_of("\r\n", tagPos);
            if (lineEnd == std::string::npos) {
                lineEnd = text.size();
            }

            const size_t quoteOpen = text.find('"', tagPos);
            if (quoteOpen != std::string::npos && quoteOpen < lineEnd) {
                const size_t quoteClose = text.find('"', quoteOpen + 1);
                if (quoteClose != std::string::npos && quoteClose < lineEnd) {
                    emitCallerNumber(
                        text.substr(quoteOpen + 1, quoteClose - quoteOpen - 1),
                        "clip"
                    );
                }
            }

            clipScanPos = lineEnd;
        }
    }

    auto parseCiev = [&](size_t& parsePos, int& indicator, int& value) -> bool {
        const size_t tagPos = upperText.find("+CIEV", parsePos);
        if (tagPos == std::string::npos) {
            return false;
        }

        size_t pos = upperText.find(':', tagPos);
        if (pos == std::string::npos) {
            parsePos = tagPos + 5;
            return false;
        }
        pos++;

        while (pos < upperText.size() && std::isspace(static_cast<unsigned char>(upperText[pos]))) {
            pos++;
        }
        if (pos >= upperText.size() || !std::isdigit(static_cast<unsigned char>(upperText[pos]))) {
            parsePos = pos;
            return false;
        }

        int idx = 0;
        while (pos < upperText.size() && std::isdigit(static_cast<unsigned char>(upperText[pos]))) {
            idx = idx * 10 + (upperText[pos] - '0');
            pos++;
        }

        while (pos < upperText.size() && std::isspace(static_cast<unsigned char>(upperText[pos]))) {
            pos++;
        }
        if (pos >= upperText.size() || upperText[pos] != ',') {
            parsePos = pos;
            return false;
        }
        pos++;

        while (pos < upperText.size() && std::isspace(static_cast<unsigned char>(upperText[pos]))) {
            pos++;
        }
        if (pos >= upperText.size() || !std::isdigit(static_cast<unsigned char>(upperText[pos]))) {
            parsePos = pos;
            return false;
        }

        int val = 0;
        while (pos < upperText.size() && std::isdigit(static_cast<unsigned char>(upperText[pos]))) {
            val = val * 10 + (upperText[pos] - '0');
            pos++;
        }

        indicator = idx;
        value = val;
        parsePos = pos;
        return true;
    };

    size_t parsePos = 0;
    while (parsePos < upperText.size()) {
        int indicator = 0;
        int value = 0;
        if (!parseCiev(parsePos, indicator, value)) {
            size_t next = upperText.find("+CIEV", parsePos);
            if (next == std::string::npos) {
                break;
            }
            parsePos = next + 5;
            continue;
        }

        context.observedCallSignal = true;
        if (indicator == callIndicatorIndex_) {
            callIndicatorValue_ = value;
            callActive_ = value > 0;
            if (callActive_) {
                scoReason19VerifyPending_ = false;
                scoReason19ClccSent_ = false;
            }
        } else if (indicator == callSetupIndicatorIndex_) {
            if (value == 1 && localOutgoingPending_ && !context.sawRing && !context.sawClip) {
                callSetupIndicatorValue_ = 3;
            } else {
                callSetupIndicatorValue_ = value;
            }
            callSetupActive_ = value > 0;
        }
    }

    auto parseClccField = [&](size_t& pos, size_t end, int& outValue) -> bool {
        while (
            pos < end &&
            (std::isspace(static_cast<unsigned char>(text[pos])) || text[pos] == ',')
        ) {
            pos++;
        }

        if (pos >= end || !std::isdigit(static_cast<unsigned char>(text[pos]))) {
            return false;
        }

        int value = 0;
        while (pos < end && std::isdigit(static_cast<unsigned char>(text[pos]))) {
            value = value * 10 + (text[pos] - '0');
            pos++;
        }

        outValue = value;
        return true;
    };

    bool clccSeen = false;
    bool clccHasActive = false;
    bool clccHasHeld = false;
    int clccSetupValue = 0;
    size_t clccScanPos = 0;
    while (clccScanPos < upperText.size()) {
        const size_t tagPos = upperText.find("+CLCC", clccScanPos);
        if (tagPos == std::string::npos) {
            break;
        }

        const size_t colonPos = upperText.find(':', tagPos);
        if (colonPos == std::string::npos) {
            clccScanPos = tagPos + 5;
            continue;
        }

        size_t lineEnd = text.find_first_of("\r\n", colonPos + 1);
        if (lineEnd == std::string::npos) {
            lineEnd = text.size();
        }

        size_t pos = colonPos + 1;
        int idx = 0;
        int dir = 0;
        int status = 0;
        int mode = 0;
        int mpty = 0;

        if (
            parseClccField(pos, lineEnd, idx) &&
            parseClccField(pos, lineEnd, dir) &&
            parseClccField(pos, lineEnd, status) &&
            parseClccField(pos, lineEnd, mode) &&
            parseClccField(pos, lineEnd, mpty)
        ) {
            clccSeen = true;

            const size_t quoteOpen = text.find('"', pos);
            if (quoteOpen != std::string::npos && quoteOpen < lineEnd) {
                const size_t quoteClose = text.find('"', quoteOpen + 1);
                if (quoteClose != std::string::npos && quoteClose < lineEnd) {
                    const bool isOutgoingClccEntry = dir == 0 || status == 2 || status == 3;
                    if (isOutgoingClccEntry) {
                        emitDialedNumber(
                            text.substr(quoteOpen + 1, quoteClose - quoteOpen - 1),
                            "clcc"
                        );
                    } else {
                        emitCallerNumber(
                            text.substr(quoteOpen + 1, quoteClose - quoteOpen - 1),
                            "clcc"
                        );
                    }
                }
            }

            // 3GPP TS 27.007: status=0 Active, status=1 Held（保持通话不可误算成已接通）
            if (status == 0) {
                clccHasActive = true;
            } else if (status == 1) {
                clccHasHeld = true;
            } else if (status == 2) {
                clccSetupValue = std::max(clccSetupValue, 2);
            } else if (status == 3) {
                clccSetupValue = std::max(clccSetupValue, 3);
            } else if (status == 4 || status == 5) {
                clccSetupValue = std::max(clccSetupValue, 1);
            }
        }

        clccScanPos = lineEnd;
    }

    if (clccSeen) {
        context.observedCallSignal = true;
        if (clccHasActive) {
            callActive_ = true;
            callSetupActive_ = false;
            callIndicatorValue_ = 1;
            callSetupIndicatorValue_ = 0;
            if (scoReason19VerifyPending_) {
                scoReason19VerifyPending_ = false;
                scoReason19ClccSent_ = false;
                emitStatus(out, STAGE_READY, "HFP call event sco_audio_preempted");
            }
        } else if (clccSetupValue > 0) {
            callActive_ = false;
            callSetupActive_ = true;
            callIndicatorValue_ = 0;
            callSetupIndicatorValue_ = clccSetupValue;
        } else if (clccHasHeld) {
            if (scoReason19VerifyPending_) {
                scoReason19VerifyPending_ = false;
                scoReason19ClccSent_ = false;
                emitStatus(out, STAGE_READY, "HFP call event sco_audio_preempted");
            }
        } else {
            callActive_ = false;
            callSetupActive_ = false;
            callIndicatorValue_ = 0;
            callSetupIndicatorValue_ = 0;
            scoReason19VerifyPending_ = false;
            scoReason19ClccSent_ = false;
        }

        emitStatus(
            out,
            STAGE_READY,
            "HFP CLCC parsed active=" + std::to_string(callActive_ ? 1 : 0) +
                " setup=" + std::to_string(callSetupIndicatorValue_)
        );

        // Keep media path stable when AG CLCC is stale but SCO voice already confirmed connected.
        if (
            !clccHasActive &&
            !clccHasHeld &&
            clccSetupValue > 0 &&
            scoActive_ &&
            callEverConnected_ &&
            !localHangupPending_ &&
            !context.sawNoCarrier &&
            !context.sawBusy
        ) {
            callActive_ = true;
            callSetupActive_ = false;
            callIndicatorValue_ = 1;
            callSetupIndicatorValue_ = 0;
            emitStatus(out, STAGE_READY, "HFP call state latch active by SCO");
        }
    } else if (
        scoReason19VerifyPending_ &&
        scoReason19ClccSent_ &&
        upperText.find("OK") != std::string::npos &&
        upperText.find('+') == std::string::npos &&
        upperText.find("ERROR") == std::string::npos &&
        upperText.find("RING") == std::string::npos &&
        upperText.find("BUSY") == std::string::npos &&
        upperText.find("NO CARRIER") == std::string::npos
    ) {
        // AT+CLCC 返回空列表（OK 且无 +CLCC 项）→ 远端确实已挂断
        context.observedCallSignal = true;
        callActive_ = false;
        callSetupActive_ = false;
        callIndicatorValue_ = 0;
        callSetupIndicatorValue_ = 0;
        scoReason19VerifyPending_ = false;
        scoReason19ClccSent_ = false;
    }
}

}  // namespace hfp
