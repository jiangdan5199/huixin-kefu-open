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

uint8_t rfcommAddressByte(uint8_t dlci, bool command) {
    return static_cast<uint8_t>((dlci << 2) | (command ? 0x02 : 0x00) | 0x01);
}


uint8_t rfcommComputeFcs(const uint8_t* data, size_t len) {
    uint8_t fcs = 0xFF;
    for (size_t i = 0; i < len; i++) {
        fcs ^= data[i];
        for (int bit = 0; bit < 8; bit++) {
            if ((fcs & 0x01) != 0) {
                fcs = static_cast<uint8_t>((fcs >> 1) ^ 0xE0);
            } else {
                fcs >>= 1;
            }
        }
    }
    return static_cast<uint8_t>(0xFF - fcs);
}


std::vector<uint8_t> rfcommBuildFrame(
    uint8_t address,
    uint8_t control,
    const std::vector<uint8_t>& info,
    std::optional<uint8_t> txCredit
) {
    std::vector<uint8_t> frame;
    frame.reserve(info.size() + 5);

    const uint8_t dlci = static_cast<uint8_t>(address >> 2);
    const bool isUih = (control & 0xEF) == RFCOMM_CTRL_UIH;
    const bool includeCredit = isUih && dlci != 0 && txCredit.has_value();
    const uint8_t frameControl = includeCredit ? static_cast<uint8_t>(control | 0x10) : control;

    frame.push_back(address);
    frame.push_back(frameControl);

    const size_t infoLen = info.size();
    if (infoLen < 128) {
        frame.push_back(static_cast<uint8_t>((infoLen << 1) | 0x01));
    } else {
        // Current SLC/RFCOMM control payloads are short; keep single-octet length semantics.
        frame.push_back(static_cast<uint8_t>(((infoLen & 0x7F) << 1) | 0x01));
    }

    if (includeCredit) {
        frame.push_back(*txCredit);
    }

    frame.insert(frame.end(), info.begin(), info.end());

    const size_t fcsInputLen = isUih ? 2 : 3;
    frame.push_back(rfcommComputeFcs(frame.data(), fcsInputLen));
    return frame;
}


std::vector<uint8_t> rfcommBuildMcc(uint8_t type, bool command, const std::vector<uint8_t>& value) {
    std::vector<uint8_t> info;
    const uint8_t typeOctet = static_cast<uint8_t>((type << 2) | (command ? 0x02 : 0x00) | 0x01);
    info.push_back(typeOctet);
    const size_t valueLen = value.size();
    if (valueLen < 128) {
        info.push_back(static_cast<uint8_t>((valueLen << 1) | 0x01));
    } else {
        info.push_back(static_cast<uint8_t>((valueLen & 0x7F) << 1));
        info.push_back(static_cast<uint8_t>((valueLen >> 7) & 0xFF));
    }

    info.insert(info.end(), value.begin(), value.end());
    return info;
}


bool rfcommParseMcc(
    const std::vector<uint8_t>& info,
    uint8_t& type,
    bool& command,
    std::vector<uint8_t>& value
) {
    if (info.size() < 2) {
        return false;
    }

    type = static_cast<uint8_t>(info[0] >> 2);
    command = (info[0] & 0x02) != 0;

    size_t lengthFieldBytes = 1;
    size_t valueLen = 0;
    if ((info[1] & 0x01) != 0) {
        valueLen = static_cast<size_t>(info[1] >> 1);
    } else {
        if (info.size() < 3) {
            return false;
        }
        lengthFieldBytes = 2;
        valueLen = static_cast<size_t>((info[1] >> 1) | (info[2] << 7));
    }

    const size_t valueOffset = 1 + lengthFieldBytes;
    if (info.size() < valueOffset + valueLen) {
        return false;
    }

    value.assign(
        info.begin() + static_cast<std::vector<uint8_t>::difference_type>(valueOffset),
        info.begin() + static_cast<std::vector<uint8_t>::difference_type>(valueOffset + valueLen)
    );
    return true;
}


std::vector<uint8_t> rfcommBuildPnPayload(uint8_t dlci, uint16_t mtu, uint8_t credits) {
    return {
        dlci,
        0xF0,
        0x00,
        0x00,
        static_cast<uint8_t>(mtu & 0xFF),
        static_cast<uint8_t>((mtu >> 8) & 0xFF),
        0x00,
        credits,
    };
}


std::vector<uint8_t> rfcommBuildMscPayload(uint8_t dlci, uint8_t signals) {
    return {
        static_cast<uint8_t>((dlci << 2) | 0x03),
        signals,
    };
}



}  // namespace hfp
