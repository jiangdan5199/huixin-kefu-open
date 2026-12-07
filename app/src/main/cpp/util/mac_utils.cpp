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

bool isValidMacText(const std::string& value) {
    if (value.size() != 17) {
        return false;
    }

    for (size_t i = 0; i < value.size(); i++) {
        const char ch = value[i];
        if ((i + 1) % 3 == 0) {
            if (ch != ':') {
                return false;
            }
        } else if (!std::isxdigit(static_cast<unsigned char>(ch))) {
            return false;
        }
    }
    return true;
}


std::string normalizeMacText(std::string value) {
    std::transform(
        value.begin(),
        value.end(),
        value.begin(),
        [](unsigned char c) { return static_cast<char>(std::toupper(c)); }
    );
    return value;
}



}  // namespace hfp
