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

#include <sys/types.h>
#include <unistd.h>

namespace hfp {

namespace {

std::string resolveLinkKeyDbPath() {
    std::ifstream cmd("/proc/self/cmdline", std::ios::binary);
    std::string pkg;
    if (cmd.is_open()) {
        std::getline(cmd, pkg, '\0');
    }
    if (!pkg.empty() && pkg.find('/') == std::string::npos) {
        unsigned long userId = static_cast<unsigned long>(::getuid()) / 100000UL;
        return "/data/user/" + std::to_string(userId) + "/" + pkg + "/files/dialer_link_keys.db";
    }
    return LINK_KEY_DB_FILE;
}

}  // namespace

bool parseHexKey(const std::string& hex, std::array<uint8_t, 16>& out) {
    if (hex.size() != 32) {
        return false;
    }

    for (size_t i = 0; i < out.size(); i++) {
        uint8_t hi = 0;
        uint8_t lo = 0;
        if (!hexNibble(hex[i * 2], hi) || !hexNibble(hex[i * 2 + 1], lo)) {
            return false;
        }
        out[i] = static_cast<uint8_t>((hi << 4) | lo);
    }
    return true;
}


std::string encodeHexKey(const std::array<uint8_t, 16>& key) {
    std::ostringstream oss;
    oss << std::hex << std::uppercase << std::setfill('0');
    for (uint8_t b : key) {
        oss << std::setw(2) << static_cast<int>(b);
    }
    return oss.str();
}


void loadPersistedLinkKeys(std::unordered_map<std::string, std::array<uint8_t, 16>>& db) {
    const std::string path = resolveLinkKeyDbPath();
    std::ifstream in(path);
    if (!in.is_open() && path != LINK_KEY_DB_FILE) {
        in.open(LINK_KEY_DB_FILE);
    }
    if (!in.is_open()) {
        return;
    }

    std::string mac;
    std::string hex;
    while (in >> mac >> hex) {
        if (!isValidMacText(mac)) {
            continue;
        }

        std::array<uint8_t, 16> key {};
        if (!parseHexKey(hex, key)) {
            continue;
        }

        db[normalizeMacText(mac)] = key;
    }
}


void savePersistedLinkKeys(const std::unordered_map<std::string, std::array<uint8_t, 16>>& db) {
    const std::string path = resolveLinkKeyDbPath();
    std::ofstream out(path, std::ios::trunc);
    if (!out.is_open() && path != LINK_KEY_DB_FILE) {
        out.open(LINK_KEY_DB_FILE, std::ios::trunc);
    }
    if (!out.is_open()) {
        return;
    }

    for (const auto& item : db) {
        out << normalizeMacText(item.first) << ' ' << encodeHexKey(item.second) << '\n';
    }
}



}  // namespace hfp
