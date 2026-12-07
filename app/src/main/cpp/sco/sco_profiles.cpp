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

size_t scoProfileIndexForRetry(uint8_t retryCount) {
    if (kScoConnectProfiles.empty()) {
        return 0;
    }

    if (kScoForceConservativeProfile) {
        return 0;
    }

    return std::min<size_t>(
        static_cast<size_t>(retryCount),
        kScoConnectProfiles.size() - 1
    );
}


size_t scoLastRequestedProfileIndex(uint8_t retryCount) {
    if (kScoConnectProfiles.empty() || retryCount == 0) {
        return 0;
    }

    if (kScoForceConservativeProfile) {
        return 0;
    }

    return std::min<size_t>(
        static_cast<size_t>(retryCount - 1),
        kScoConnectProfiles.size() - 1
    );
}


std::string scoAirModeName(uint8_t airMode) {
    switch (airMode) {
        case 0x00:
            return "u-law";
        case 0x01:
            return "a-law";
        case 0x02:
            return "CVSD";
        case 0x03:
            return "transparent";
        default:
            return "unknown";
    }
}


std::string scoProfileSummary(const ScoConnectProfile& profile) {
    std::ostringstream oss;
    oss << "txBw=" << profile.txBandwidth
        << " rxBw=" << profile.rxBandwidth
        << " maxLat=" << profile.maxLatency
        << " voice=" << hex16String(profile.voiceSetting)
        << " retx=0x" << std::hex << std::uppercase << std::setw(2) << std::setfill('0')
        << static_cast<int>(profile.retransmissionEffort)
        << std::dec
        << " pkt=" << hex16String(profile.packetType);
    return oss.str();
}


std::string scoSetupCompleteSummary(const std::vector<uint8_t>& bytes) {
    std::ostringstream oss;
    oss << "evtLen=" << bytes.size();

    if (bytes.size() >= 6) {
        const uint8_t status = bytes[3];
        const uint16_t handle = static_cast<uint16_t>((bytes[4] | (bytes[5] << 8)) & 0x0FFF);
        oss << " status=" << static_cast<int>(status)
            << "(" << hciStatusReason(status) << ")"
            << " handle=" << handle;
    }

    if (bytes.size() >= 20) {
        const uint8_t linkType = bytes[12];
        const uint8_t txInterval = bytes[13];
        const uint8_t retransWindow = bytes[14];
        const uint16_t rxPacketLength = static_cast<uint16_t>(bytes[15] | (bytes[16] << 8));
        const uint16_t txPacketLength = static_cast<uint16_t>(bytes[17] | (bytes[18] << 8));
        const uint8_t airMode = bytes[19];
        oss << " linkType=" << static_cast<int>(linkType)
            << " txInt=" << static_cast<int>(txInterval)
            << " retransWin=" << static_cast<int>(retransWindow)
            << " rxPktLen=" << rxPacketLength
            << " txPktLen=" << txPacketLength
            << " air=" << static_cast<int>(airMode)
            << "(" << scoAirModeName(airMode) << ")";
    }

    return oss.str();
}



}  // namespace hfp
