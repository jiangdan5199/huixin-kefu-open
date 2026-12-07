#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace hfp {

std::vector<uint8_t> hciDeleteStoredLinkKeyPayload(const std::array<uint8_t, 6>& bdAddrLe, bool deleteAll = false);
std::vector<uint8_t> hciDisconnectPayload(uint16_t handle, uint8_t reason = 0x13);
std::string hciStatusReason(uint8_t status);

}  // namespace hfp
