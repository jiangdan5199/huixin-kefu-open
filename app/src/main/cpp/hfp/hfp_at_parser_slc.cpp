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

void HfpStackEngine::markSlcEstablished(std::vector<NativeEvent>& out) {
    rfcommDisconnReopenCount_ = 0;
    rfcommDeferredReopenPending_ = false;
    if (slcPhase_ < 6) {
        slcPhase_ = 6;
        slcCmdSentMs_ = 0;
        slcCmdRetryCount_ = 0;
        stage_ = (scoActive_ && scoHandle_ != 0) ? STAGE_SCO_ACTIVE : STAGE_HFP_SLC;
        emitStatus(out, stage_, "HFP service level connection established");
        // 启用来电号码显示，不阻塞 SLC 完成态（即使部分手机返回 ERROR 也不影响建链）。
        appendSlcAtCommand(out, 0x2005, "AT+CLIP=1\r", "HFP SLC: AT+CLIP=1");
    }
}


void HfpStackEngine::handleSlcResponses(
    std::vector<NativeEvent>& out,
    const std::string& text,
    const std::string& upperText,
    uint8_t slcPhaseBeforeText
) {
    const bool sawBrsfResponse = upperText.find("+BRSF:") != std::string::npos;
    const bool sawCindList = text.find("+CIND:(") != std::string::npos ||
        text.find("+CIND: (") != std::string::npos;
    const bool sawCindStatus = upperText.find("+CIND:") != std::string::npos && !sawCindList;

    if ((sawBrsfResponse || sawCindList || sawCindStatus) && slcPhase_ < 6) {
        stage_ = STAGE_RFCOMM_CONNECTED;
    }

    if (sawBrsfResponse && slcPhase_ < 2) {
        slcPhase_ = 2;
        // 解析 AG 的能力位：bit7(0x80) = 支持 Codec Negotiation，决定能否协商 mSBC 16kHz。
        int agFeatures = -1;
        const size_t brsfPos = upperText.find("+BRSF:");
        if (brsfPos != std::string::npos) {
            size_t scan = brsfPos + 6;
            while (scan < text.size() && (text[scan] == ' ' || text[scan] == '\t')) {
                ++scan;
            }
            int parsed = 0;
            bool hasDigit = false;
            while (scan < text.size() && text[scan] >= '0' && text[scan] <= '9') {
                parsed = parsed * 10 + (text[scan] - '0');
                hasDigit = true;
                ++scan;
            }
            if (hasDigit) {
                agFeatures = parsed;
            }
        }
        const bool agSupportsCodecNegotiation = agFeatures >= 0 && (agFeatures & 0x80) != 0;
        emitStatus(
            out,
            slcPhase_ >= 6 ? STAGE_HFP_SLC : STAGE_RFCOMM_CONNECTED,
            "HFP AG feature response observed features=" + std::to_string(agFeatures) +
                " codecNegotiation=" + (agSupportsCodecNegotiation ? "yes" : "no")
        );
        auto next = queueSlcCommands();
        out.insert(out.end(), next.begin(), next.end());
    }

    if (sawCindList) {
        int indicatorPosition = 0;
        int callIndex = 0;
        int callSetupIndex = 0;
        size_t scanPos = text.find("+CIND:");

        while (scanPos < text.size()) {
            const size_t quoteOpen = text.find('"', scanPos);
            if (quoteOpen == std::string::npos) {
                break;
            }
            const size_t quoteClose = text.find('"', quoteOpen + 1);
            if (quoteClose == std::string::npos) {
                break;
            }

            std::string indicatorName = text.substr(quoteOpen + 1, quoteClose - quoteOpen - 1);
            std::transform(
                indicatorName.begin(),
                indicatorName.end(),
                indicatorName.begin(),
                [](unsigned char c) { return static_cast<char>(std::tolower(c)); }
            );

            indicatorPosition += 1;
            if (indicatorName == "call") {
                callIndex = indicatorPosition;
            } else if (indicatorName == "callsetup") {
                callSetupIndex = indicatorPosition;
            }

            scanPos = quoteClose + 1;
        }

        if (callIndex > 0 || callSetupIndex > 0) {
            if (slcPhase_ < 3) {
                slcPhase_ = 3;
            }
            if (callIndex > 0) {
                callIndicatorIndex_ = callIndex;
            }
            if (callSetupIndex > 0) {
                callSetupIndicatorIndex_ = callSetupIndex;
            }

            std::ostringstream oss;
            oss << "HFP indicator mapping call=" << callIndicatorIndex_
                << " setup=" << callSetupIndicatorIndex_;
            emitStatus(out, slcPhase_ >= 6 ? STAGE_HFP_SLC : STAGE_RFCOMM_CONNECTED, oss.str());

            auto next = queueSlcCommands();
            out.insert(out.end(), next.begin(), next.end());
        }
    }

    if (sawCindStatus && slcPhase_ <= 4) {
        const size_t cindPos = upperText.find("+CIND:");
        if (cindPos != std::string::npos) {
            size_t scanPos = cindPos + 6;
            size_t lineEnd = text.find_first_of("\r\n", scanPos);
            if (lineEnd == std::string::npos) {
                lineEnd = text.size();
            }
            int indicatorPos = 0;
            while (scanPos < lineEnd) {
                while (scanPos < lineEnd && (text[scanPos] == ' ' || text[scanPos] == ',' || text[scanPos] == '\t')) {
                    scanPos++;
                }
                if (scanPos >= lineEnd || !std::isdigit(static_cast<unsigned char>(text[scanPos]))) {
                    break;
                }
                int val = 0;
                while (scanPos < lineEnd && std::isdigit(static_cast<unsigned char>(text[scanPos]))) {
                    val = val * 10 + (text[scanPos] - '0');
                    scanPos++;
                }
                indicatorPos += 1;
                if (indicatorPos == callIndicatorIndex_) {
                    callIndicatorValue_ = val;
                    callActive_ = val > 0;
                } else if (indicatorPos == callSetupIndicatorIndex_) {
                    callSetupIndicatorValue_ = val;
                    callSetupActive_ = val > 0;
                }
            }
        }
        if (slcPhase_ == 4 && upperText.find("OK") != std::string::npos) {
            auto next = queueSlcCommands();
            out.insert(out.end(), next.begin(), next.end());
        }
    }

    if (slcPhaseBeforeText == 4 && !sawCindStatus && upperText.find("OK") != std::string::npos) {
        auto next = queueSlcCommands();
        out.insert(out.end(), next.begin(), next.end());
    }

    if (slcPhaseBeforeText >= 5 && upperText.find("OK") != std::string::npos) {
        markSlcEstablished(out);
    }
}

}  // namespace hfp
