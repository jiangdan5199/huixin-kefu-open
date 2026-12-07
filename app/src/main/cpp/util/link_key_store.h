#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace hfp {

bool parseHexKey(const std::string& hex, std::array<uint8_t, 16>& out);
std::string encodeHexKey(const std::array<uint8_t, 16>& key);
void loadPersistedLinkKeys(std::unordered_map<std::string, std::array<uint8_t, 16>>& db);
void savePersistedLinkKeys(const std::unordered_map<std::string, std::array<uint8_t, 16>>& db);

}  // namespace hfp
