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

std::vector<NativeEvent> HfpStackEngine::setRealtekFirmware(
    const std::vector<uint8_t>& firmware,
    const std::vector<uint8_t>& config
) {
    std::vector<NativeEvent> out;
    realtekFirmwareRaw_ = firmware;
    realtekConfigRaw_ = config;
    realtekPatchImage_.clear();
    realtekPatchCursor_ = 0;
    realtekRomVersion_ = 0;
    realtekFirmwareReady_ = !realtekFirmwareRaw_.empty();

    std::ostringstream oss;
    oss << "Realtek firmware loaded fw=" << realtekFirmwareRaw_.size()
        << " bytes config=" << realtekConfigRaw_.size() << " bytes";
    emitStatus(
        out,
        STAGE_IDLE,
        oss.str(),
        realtekFirmwareReady_ ? 0 : -1
    );
    return out;
}


std::vector<NativeEvent> HfpStackEngine::queueRealtekPatchStart() {
    std::vector<NativeEvent> out;
    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        STAGE_STACK_INIT,
        OPCODE_REALTEK_READ_ROM_VERSION,
        hciCommand(OPCODE_REALTEK_READ_ROM_VERSION, {}),
        "Realtek read ROM version"
    );
    return out;
}


std::vector<NativeEvent> HfpStackEngine::queueRealtekPatchChunk() {
    std::vector<NativeEvent> out;
    if (realtekPatchImage_.empty()) {
        emitStatus(out, STAGE_ERROR, "Realtek patch image is empty");
        return out;
    }

    if (realtekPatchCursor_ >= realtekPatchImage_.size()) {
        return out;
    }

    const size_t remaining = realtekPatchImage_.size() - realtekPatchCursor_;
    const size_t chunkSize = std::min(remaining, REALTEK_PATCH_CHUNK_SIZE);
    const bool isLast = chunkSize == remaining;

    const size_t rawIndex = (realtekPatchCursor_ / REALTEK_PATCH_CHUNK_SIZE) + 1;
    uint8_t index = static_cast<uint8_t>(std::min(rawIndex, static_cast<size_t>(0x7F)));
    if (isLast) {
        index = static_cast<uint8_t>(index | 0x80);
    }

    std::vector<uint8_t> params;
    params.reserve(1 + chunkSize);
    params.push_back(index);
    params.insert(
        params.end(),
        realtekPatchImage_.begin() + static_cast<std::ptrdiff_t>(realtekPatchCursor_),
        realtekPatchImage_.begin() + static_cast<std::ptrdiff_t>(realtekPatchCursor_ + chunkSize)
    );

    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        STAGE_STACK_INIT,
        OPCODE_REALTEK_DOWNLOAD,
        hciCommand(OPCODE_REALTEK_DOWNLOAD, params),
        isLast ? "Realtek patch chunk(last)" : "Realtek patch chunk"
    );

    realtekPatchCursor_ += chunkSize;
    return out;
}


std::vector<uint8_t> HfpStackEngine::buildRealtekPatchImage(uint16_t romVersion) const {
    const std::vector<uint8_t>& fw = realtekFirmwareRaw_;
    if (fw.size() < 18) {
        return {};
    }

    static const char signature[] = "Realtech";
    if (!std::equal(signature, signature + 8, fw.begin())) {
        return {};
    }

    const uint32_t fwVersion = readLe32(fw, 8);
    const uint16_t patchCount = readLe16(fw, 12);
    if (patchCount == 0) {
        return {};
    }

    const size_t chipTableOffset = 14;
    const size_t lenTableOffset = chipTableOffset + static_cast<size_t>(patchCount) * 2;
    const size_t offsetTableOffset = lenTableOffset + static_cast<size_t>(patchCount) * 2;
    const size_t tableEnd = offsetTableOffset + static_cast<size_t>(patchCount) * 4;
    if (tableEnd > fw.size()) {
        return {};
    }

    int selected = -1;
    const uint16_t expectedChipId = static_cast<uint16_t>(romVersion + 1);

    for (uint16_t i = 0; i < patchCount; i++) {
        const uint16_t chipId = readLe16(fw, chipTableOffset + static_cast<size_t>(i) * 2);
        if (chipId == expectedChipId) {
            selected = static_cast<int>(i);
            break;
        }
    }

    if (selected < 0) {
        selected = static_cast<int>(patchCount - 1);
    }

    const size_t selectedIndex = static_cast<size_t>(selected);
    const uint16_t patchLength = readLe16(fw, lenTableOffset + selectedIndex * 2);
    const uint32_t patchOffsetRaw = readLe32(fw, offsetTableOffset + selectedIndex * 4);
    const size_t patchOffset = static_cast<size_t>(patchOffsetRaw);

    if (patchLength == 0 || patchOffset >= fw.size()) {
        return {};
    }

    if (patchOffset > std::numeric_limits<size_t>::max() - patchLength) {
        return {};
    }
    const size_t patchEnd = patchOffset + static_cast<size_t>(patchLength);
    if (patchEnd > fw.size()) {
        return {};
    }

    std::vector<uint8_t> patch(
        fw.begin() + static_cast<std::ptrdiff_t>(patchOffset),
        fw.begin() + static_cast<std::ptrdiff_t>(patchEnd)
    );

    if (patch.size() >= 4) {
        patch[patch.size() - 4] = static_cast<uint8_t>(fwVersion & 0xFF);
        patch[patch.size() - 3] = static_cast<uint8_t>((fwVersion >> 8) & 0xFF);
        patch[patch.size() - 2] = static_cast<uint8_t>((fwVersion >> 16) & 0xFF);
        patch[patch.size() - 1] = static_cast<uint8_t>((fwVersion >> 24) & 0xFF);
    }

    if (!realtekConfigRaw_.empty()) {
        patch.insert(patch.end(), realtekConfigRaw_.begin(), realtekConfigRaw_.end());
    }

    return patch;
}


}  // namespace hfp
