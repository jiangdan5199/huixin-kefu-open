#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace hfp {

struct ScoConnectProfile {
    uint32_t txBandwidth;
    uint32_t rxBandwidth;
    uint16_t maxLatency;
    uint16_t voiceSetting;
    uint8_t retransmissionEffort;
    uint16_t packetType;
    const char* tag;
};

// Start from the conservative profile, but allow fallback profiles when the peer rejects it.
constexpr bool kScoForceConservativeProfile = false;
// Prefer remote-initiated SCO/eSCO first, then actively request SCO if the peer stays silent.
constexpr bool kScoPreferPassiveAccept = true;
constexpr int64_t kScoPassiveAcceptCallGraceMs = 1200;
constexpr int64_t kScoPassiveAcceptAnswerGraceMs = 1800;

constexpr std::array<ScoConnectProfile, 5> kScoConnectProfiles = {{
    // Most conservative profile: CVSD narrowband + HV1/HV2/HV3 (allows EDR eSCO 2-EV3/3-EV3/2-EV5/3-EV5).
    {8000, 8000, 0x0007, 0x0060, 0x02, 0x0007, "cvsd_min_pkt"},
    // Baseline CVSD profile (existing behavior)
    {16000, 16000, 0x0007, 0x0060, 0x02, 0x003F, "cvsd_base"},
    // Relax latency/retransmission and widen packet mask for broader AG compatibility.
    {16000, 16000, 0x000D, 0x0060, 0xFF, 0x03BF, "cvsd_relaxed"},
    // Narrowband-friendly fallback.
    {8000, 8000, 0x000C, 0x0060, 0xFF, 0x03BF, "narrowband_safe"},
    // eSCO-biased fallback for peers that reject base CVSD constraints.
    {8000, 8000, 0x000D, 0x0060, 0x02, 0x03BF, "esco_alt"},
}};


size_t scoProfileIndexForRetry(uint8_t retryCount);
size_t scoLastRequestedProfileIndex(uint8_t retryCount);
std::string scoAirModeName(uint8_t airMode);
std::string scoProfileSummary(const ScoConnectProfile& profile);
std::string scoSetupCompleteSummary(const std::vector<uint8_t>& bytes);

}  // namespace hfp
