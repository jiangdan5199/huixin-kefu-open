#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace hfp {

uint8_t rfcommAddressByte(uint8_t dlci, bool command);
uint8_t rfcommComputeFcs(const uint8_t* data, size_t len);
std::vector<uint8_t> rfcommBuildFrame( uint8_t address, uint8_t control, const std::vector<uint8_t>& info, std::optional<uint8_t> txCredit = std::nullopt );
std::vector<uint8_t> rfcommBuildMcc(uint8_t type, bool command, const std::vector<uint8_t>& value);
bool rfcommParseMcc( const std::vector<uint8_t>& info, uint8_t& type, bool& command, std::vector<uint8_t>& value );
std::vector<uint8_t> rfcommBuildPnPayload(uint8_t dlci, uint16_t mtu, uint8_t credits);
std::vector<uint8_t> rfcommBuildMscPayload(uint8_t dlci, uint8_t signals);

}  // namespace hfp
