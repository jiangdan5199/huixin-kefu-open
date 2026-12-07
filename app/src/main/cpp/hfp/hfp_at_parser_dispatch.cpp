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

std::vector<NativeEvent> HfpStackEngine::handleAsciiControl(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    if (bytes.empty()) {
        return out;
    }

    std::string sanitized;
    sanitized.reserve(bytes.size());
    for (uint8_t b : bytes) {
        if ((b >= 0x20 && b <= 0x7E) || b == '\r' || b == '\n' || b == '\t') {
            sanitized.push_back(static_cast<char>(b));
        }
    }
    if (sanitized.empty()) {
        return out;
    }

    asciiControlBuffer_.append(sanitized);
    constexpr size_t kAsciiControlBufferLimit = 2048;
    if (asciiControlBuffer_.size() > kAsciiControlBufferLimit) {
        asciiControlBuffer_.erase(0, asciiControlBuffer_.size() - kAsciiControlBufferLimit);
    }

    std::string text;
    const size_t parseBoundary = asciiControlBuffer_.find_last_of("\r\n");
    if (parseBoundary == std::string::npos) {
        if (asciiControlBuffer_.size() < 256) {
            return out;
        }
        text = asciiControlBuffer_;
        asciiControlBuffer_.clear();
    } else {
        text = asciiControlBuffer_.substr(0, parseBoundary + 1);
        asciiControlBuffer_.erase(0, parseBoundary + 1);
    }

    if (text.empty()) {
        return out;
    }

    const std::string upperText = toUpperAscii(text);

    const uint8_t slcPhaseBeforeText = slcPhase_;

    handleSlcResponses(out, text, upperText, slcPhaseBeforeText);

    AsciiCallContext context {};
    handleCallIndicators(out, text, upperText, context);
    handleCallStateTransitions(out, text, context);

    return out;
}

}  // namespace hfp
