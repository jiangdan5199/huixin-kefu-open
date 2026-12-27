#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace hfp {

std::string trimAscii(std::string value);
std::string toUpperAscii(std::string value);
bool hexNibble(char ch, uint8_t& out);
std::string hex16String(uint16_t value);
std::string hexBytesPreview(const std::vector<uint8_t>& data, size_t maxBytes = 32);
bool isAuthRelatedAclFailure(uint8_t status);
bool isInitOpcode(uint16_t opcode);
uint16_t readLe16(const std::vector<uint8_t>& data, size_t offset);
uint32_t readLe32(const std::vector<uint8_t>& data, size_t offset);
bool looksLikeRawHciEvent(const std::vector<uint8_t>& bytes);
bool looksLikeRawAclPacket(const std::vector<uint8_t>& bytes);
std::string maskNumberForLog(const std::string& num);

}  // namespace hfp
