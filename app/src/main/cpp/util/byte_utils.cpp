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

std::string trimAscii(std::string value) {
    while (!value.empty() && std::isspace(static_cast<unsigned char>(value.front()))) {
        value.erase(value.begin());
    }
    while (!value.empty() && std::isspace(static_cast<unsigned char>(value.back()))) {
        value.pop_back();
    }
    return value;
}


std::string toUpperAscii(std::string value) {
    std::transform(
        value.begin(),
        value.end(),
        value.begin(),
        [](unsigned char c) { return static_cast<char>(std::toupper(c)); }
    );
    return value;
}


bool hexNibble(char ch, uint8_t& out) {
    if (ch >= '0' && ch <= '9') {
        out = static_cast<uint8_t>(ch - '0');
        return true;
    }
    if (ch >= 'a' && ch <= 'f') {
        out = static_cast<uint8_t>(ch - 'a' + 10);
        return true;
    }
    if (ch >= 'A' && ch <= 'F') {
        out = static_cast<uint8_t>(ch - 'A' + 10);
        return true;
    }
    return false;
}


std::string hex16String(uint16_t value) {
    std::ostringstream oss;
    oss << "0x" << std::hex << std::uppercase << std::setw(4) << std::setfill('0')
        << static_cast<int>(value);
    return oss.str();
}


std::string hexBytesPreview(const std::vector<uint8_t>& data, size_t maxBytes) {
    std::ostringstream oss;
    oss << std::hex << std::uppercase << std::setfill('0');
    const size_t limit = std::min(maxBytes, data.size());
    for (size_t i = 0; i < limit; i++) {
        if (i != 0) {
            oss << ' ';
        }
        oss << std::setw(2) << static_cast<int>(data[i]);
    }
    if (data.size() > limit) {
        oss << " ...(" << std::dec << data.size() << "B)";
    }
    return oss.str();
}


bool isAuthRelatedAclFailure(uint8_t status) {
    return status == 0x03 ||  // hardware failure can indicate broken/stale controller key path
        status == 0x05 ||
        status == 0x06 ||
        status == 0x17 ||
        status == 0x25 ||
        status == 0x29 ||
        status == 0x2F;
}


bool isInitOpcode(uint16_t opcode) {
    return opcode == OPCODE_HCI_RESET ||
        opcode == OPCODE_SET_EVENT_MASK ||
    opcode == OPCODE_WRITE_PAGE_TIMEOUT ||
        opcode == OPCODE_WRITE_INQUIRY_MODE ||
        opcode == OPCODE_WRITE_SIMPLE_PAIRING_MODE ||
        opcode == OPCODE_WRITE_CLASS_OF_DEVICE ||
        opcode == OPCODE_WRITE_LOCAL_NAME ||
        opcode == OPCODE_WRITE_EXTENDED_INQUIRY_RESPONSE ||
    opcode == OPCODE_WRITE_SCAN_ENABLE ||
    opcode == OPCODE_WRITE_SYNCHRONOUS_FLOW_CONTROL_ENABLE ||
    opcode == OPCODE_WRITE_DEFAULT_ERRONEOUS_DATA_REPORTING;
}


uint16_t readLe16(const std::vector<uint8_t>& data, size_t offset) {
    return static_cast<uint16_t>(data[offset] | (data[offset + 1] << 8));
}


uint32_t readLe32(const std::vector<uint8_t>& data, size_t offset) {
    return static_cast<uint32_t>(
        data[offset] |
        (data[offset + 1] << 8) |
        (data[offset + 2] << 16) |
        (data[offset + 3] << 24)
    );
}


bool looksLikeRawHciEvent(const std::vector<uint8_t>& bytes) {
    if (bytes.size() < 2) {
        return false;
    }

    const size_t payloadLen = static_cast<size_t>(bytes[1]);
    return bytes.size() >= payloadLen + 2;
}


bool looksLikeRawAclPacket(const std::vector<uint8_t>& bytes) {
    if (bytes.size() < 4) {
        return false;
    }

    const size_t payloadLen = static_cast<size_t>(bytes[2] | (bytes[3] << 8));
    return bytes.size() >= payloadLen + 4;
}


std::string maskNumberForLog(const std::string& num) {
    std::string suffix;
    std::string core = num;
    if (!core.empty() && core.back() == ';') {
        suffix = ";";
        core.pop_back();
    }
    if (core.size() >= 11) {
        return core.substr(0, 3) + "****" + core.substr(core.size() - 4) + suffix;
    }
    if (core.size() >= 7) {
        return core.substr(0, 2) + "****" + core.substr(core.size() - 2) + suffix;
    }
    if (core.size() >= 5) {
        return core.substr(0, 1) + "****" + core.substr(core.size() - 1) + suffix;
    }
    return num;
}


}  // namespace hfp
