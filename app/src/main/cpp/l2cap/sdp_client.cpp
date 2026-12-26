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

std::vector<NativeEvent> HfpStackEngine::queueSdpServiceSearch(uint16_t cidOverride) {
    std::vector<NativeEvent> out;
    if (aclHandle_ == 0) {
        return out;
    }

    const uint16_t targetCid = cidOverride != 0 ? cidOverride : sdpRemoteCid_;
    if (targetCid == 0) {
        return out;
    }

    const std::vector<uint8_t> payload = l2capSdpSearchPayload();
    emitOutbound(out, EVENT_OUTBOUND_HCI, STAGE_L2CAP_CONNECTED, 0x1003,
                 aclL2capPacket(aclHandle_, targetCid, payload),
                 "SDP service search for Hands-Free profile");
    return out;
}


std::string HfpStackEngine::parseInquiryNameFromEir(const std::vector<uint8_t>& eir) const {
    std::string shortName;
    size_t index = 0;

    while (index < eir.size()) {
        const uint8_t fieldLen = eir[index];
        if (fieldLen == 0) {
            break;
        }

        const size_t fieldEnd = index + static_cast<size_t>(fieldLen);
        if (fieldEnd >= eir.size()) {
            break;
        }

        const uint8_t type = eir[index + 1];
        if ((type == 0x09 || type == 0x08) && fieldLen > 1) {
            std::string name(
                reinterpret_cast<const char*>(eir.data() + index + 2),
                static_cast<size_t>(fieldLen - 1)
            );

            name.erase(
                std::remove_if(
                    name.begin(),
                    name.end(),
                    [](char c) {
                        const unsigned char uc = static_cast<unsigned char>(c);
                        // 保留 UTF-8 多字节字符（如中文设备名），仅过滤 ASCII 控制字符。
                        return uc < 0x20 || uc == 0x7F;
                    }
                ),
                name.end()
            );

            if (!name.empty()) {
                if (type == 0x09) {
                    return name;
                }
                if (shortName.empty()) {
                    shortName = name;
                }
            }
        }

        index += static_cast<size_t>(fieldLen) + 1;
    }

    return shortName;
}


uint8_t HfpStackEngine::extractRfcommChannelFromSdp(const std::vector<uint8_t>& payload) const {
    if (payload.size() < 2) {
        return 0;
    }

    auto findChannelNearServiceUuid = [&](uint16_t serviceUuid, size_t searchWindow) -> uint8_t {
        for (size_t i = 0; i + 2 < payload.size(); i++) {
            if (
                payload[i] == 0x19 &&
                payload[i + 1] == static_cast<uint8_t>((serviceUuid >> 8) & 0xFF) &&
                payload[i + 2] == static_cast<uint8_t>(serviceUuid & 0xFF)
            ) {
                const size_t end = std::min(payload.size(), i + searchWindow);
                for (size_t j = i + 3; j + 2 < end; j++) {
                    if (payload[j] == 0x19 && payload[j + 1] == 0x00 && payload[j + 2] == 0x03) {
                        for (size_t k = j + 3; k + 1 < end; k++) {
                            if (payload[k] == 0x08) {
                                const uint8_t ch = payload[k + 1];
                                if (ch >= 1 && ch <= 30) {
                                    return ch;
                                }
                            }
                        }
                    }
                }
            }
        }
        return 0;
    };

    if (const uint8_t hfpAgChannel = findChannelNearServiceUuid(0x111F, 96); hfpAgChannel != 0) {
        return hfpAgChannel;
    }

    // Fall back only if the expected HFP AG record is not visible in this fragment.
    for (size_t i = 0; i + 2 < payload.size(); i++) {
        if (payload[i] == 0x19 && payload[i + 1] == 0x00 && payload[i + 2] == 0x03) {
            const size_t end = std::min(payload.size(), i + 20);
            for (size_t j = i + 3; j + 1 < end; j++) {
                if (payload[j] == 0x08) {
                    const uint8_t ch = payload[j + 1];
                    if (ch >= 1 && ch <= 30) {
                        return ch;
                    }
                }
            }
        }
    }

    return 0;
}



}  // namespace hfp
