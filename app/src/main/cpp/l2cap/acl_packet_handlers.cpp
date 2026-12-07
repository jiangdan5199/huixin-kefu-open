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

std::vector<NativeEvent> HfpStackEngine::handleAclPacket(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    if (bytes.size() < 5) {
        return out;
    }

    const uint16_t handleFlags = static_cast<uint16_t>(bytes[1] | (bytes[2] << 8));
    const uint16_t aclDataLen = static_cast<uint16_t>(bytes[3] | (bytes[4] << 8));
    if (bytes.size() < static_cast<size_t>(aclDataLen) + 5) {
        return out;
    }

    const uint8_t pbFlag = static_cast<uint8_t>((handleFlags >> 12) & 0x03);
    std::vector<uint8_t> aclFragment(bytes.begin() + 5, bytes.begin() + 5 + aclDataLen);

    uint16_t l2capCid = 0;
    std::vector<uint8_t> payload;

    if (pbFlag == 0x01) {
        if (!aclReassemblyActive_) {
            return out;
        }

        aclReassemblyPayload_.insert(aclReassemblyPayload_.end(), aclFragment.begin(), aclFragment.end());
        if (aclReassemblyPayload_.size() < aclReassemblyExpectedLen_) {
            return out;
        }

        l2capCid = aclReassemblyCid_;
        payload.assign(
            aclReassemblyPayload_.begin(),
            aclReassemblyPayload_.begin() + aclReassemblyExpectedLen_
        );

        aclReassemblyActive_ = false;
        aclReassemblyCid_ = 0;
        aclReassemblyExpectedLen_ = 0;
        aclReassemblyPayload_.clear();
    } else {
        if (aclFragment.size() < 4) {
            return out;
        }

        const uint16_t l2capLen = static_cast<uint16_t>(aclFragment[0] | (aclFragment[1] << 8));
        l2capCid = static_cast<uint16_t>(aclFragment[2] | (aclFragment[3] << 8));

        std::vector<uint8_t> l2capPayload(aclFragment.begin() + 4, aclFragment.end());
        if (l2capPayload.size() < l2capLen) {
            aclReassemblyActive_ = true;
            aclReassemblyCid_ = l2capCid;
            aclReassemblyExpectedLen_ = l2capLen;
            aclReassemblyPayload_ = std::move(l2capPayload);
            return out;
        }

        payload.assign(l2capPayload.begin(), l2capPayload.begin() + l2capLen);

        aclReassemblyActive_ = false;
        aclReassemblyCid_ = 0;
        aclReassemblyExpectedLen_ = 0;
        aclReassemblyPayload_.clear();
    }

    if (l2capCid == 0x0001 && payload.size() >= 4) {
        handleL2capSignalling(out, payload);
        return out;
    }

    if (l2capCid == sdpLocalCid_) {
        handleSdpData(out, payload);
        return out;
    }

    if (l2capCid == rfcommLocalCid_) {
        handleRfcommFrames(out, payload, l2capCid);
        return out;
    }

    if (!payload.empty()) {
        handleUnhandledL2capData(out, l2capCid, payload);
    }

    return out;
}


void HfpStackEngine::maybeSendSdpSearch(std::vector<NativeEvent>& out) {
    if (sdpSearchSent_ || aclHandle_ == 0 || sdpRemoteCid_ == 0) {
        return;
    }
    if (!sdpConfigReqHandled_ && !sdpConfigRspOk_) {
        return;
    }
    emitStatus(
        out,
        STAGE_L2CAP_CONNECTED,
        "L2CAP SDP config progressed, send SDP search req=" +
            std::to_string(sdpConfigReqHandled_ ? 1 : 0) +
            " rsp=" + std::to_string(sdpConfigRspOk_ ? 1 : 0)
    );
    auto sdp = queueSdpServiceSearch();
    out.insert(out.end(), sdp.begin(), sdp.end());
    sdpSearchSent_ = true;
}


void HfpStackEngine::handleL2capSignalling(std::vector<NativeEvent>& out, const std::vector<uint8_t>& payload) {
    size_t sigOffset = 0;
    while (sigOffset + 4 <= payload.size()) {
        const uint8_t code = payload[sigOffset];
        const uint8_t identifier = payload[sigOffset + 1];
        const uint16_t sigLen = static_cast<uint16_t>(payload[sigOffset + 2] | (payload[sigOffset + 3] << 8));
        const size_t sigEnd = sigOffset + 4 + static_cast<size_t>(sigLen);
        if (sigEnd > payload.size()) {
            break;
        }

        if (code == 0x0A) {
            handleL2capInfoRequest(out, payload, sigOffset, identifier, sigLen);
        } else if (code == 0x03) {
            handleL2capConnectionResponse(out, payload, sigOffset, sigLen);
        } else if (code == 0x04) {
            handleL2capConfigRequest(out, payload, sigOffset, identifier, sigLen);
        } else if (code == 0x05) {
            handleL2capConfigResponse(out, payload, sigOffset, sigLen);
        } else if (code == 0x06) {
            handleL2capDisconnectRequest(out, payload, sigOffset, identifier, sigLen);
        } else if (code == 0x07) {
            handleL2capDisconnectResponse(out, payload, sigOffset, sigLen);
        } else {
            handleL2capSignallingUnhandled(out, code, identifier, sigLen);
        }

        sigOffset = sigEnd;
    }
}

}  // namespace hfp
