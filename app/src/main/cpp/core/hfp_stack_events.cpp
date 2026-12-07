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

void HfpStackEngine::emitStatus(
    std::vector<NativeEvent>& out,
    int stage,
    const std::string& message,
    int code
) const {
    out.push_back(NativeEvent {
        .type = EVENT_STATUS,
        .stage = stage,
        .code = code,
        .payload = {},
        .message = message,
    });
}


void HfpStackEngine::emitOutbound(
    std::vector<NativeEvent>& out,
    int type,
    int stage,
    int code,
    const std::vector<uint8_t>& payload,
    const std::string& message
) const {
    out.push_back(NativeEvent {
        .type = type,
        .stage = stage,
        .code = code,
        .payload = payload,
        .message = message,
    });
}


bool HfpStackEngine::parseMacToLe(const std::string& mac, std::array<uint8_t, 6>& out) const {
    std::array<uint8_t, 6> tmp {};
    std::istringstream stream(mac);
    std::string token;
    int index = 0;

    while (std::getline(stream, token, ':')) {
        if (index >= 6 || token.empty() || token.size() > 2) {
            return false;
        }
        char* end = nullptr;
        const long value = std::strtol(token.c_str(), &end, 16);
        if (end == nullptr || *end != '\0' || value < 0 || value > 255) {
            return false;
        }
        tmp[index++] = static_cast<uint8_t>(value);
    }

    if (index != 6) {
        return false;
    }

    for (int i = 0; i < 6; i++) {
        out[i] = tmp[5 - i];
    }
    return true;
}


std::string HfpStackEngine::macToString(const std::array<uint8_t, 6>& addrLe) const {
    std::ostringstream oss;
    for (int i = 5; i >= 0; i--) {
        if (i != 5) {
            oss << ':';
        }
        oss << std::hex << std::setw(2) << std::setfill('0') << std::uppercase
            << static_cast<int>(addrLe[i]);
    }
    return oss.str();
}

}  // namespace hfp
