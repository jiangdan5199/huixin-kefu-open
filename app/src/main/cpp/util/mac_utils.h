#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace hfp {

bool isValidMacText(const std::string& value);
std::string normalizeMacText(std::string value);

}  // namespace hfp
