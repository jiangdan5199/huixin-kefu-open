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

std::vector<NativeEvent> HfpStackEngine::handleHciCommandStatus(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    const uint8_t status = bytes[3];
    const uint16_t opcode = static_cast<uint16_t>(bytes[5] | (bytes[6] << 8));

    if (opcode == OPCODE_CREATE_CONNECTION) {
        handleHciCommandStatusCreateConnection(out, status);
        return out;
    }

    if (opcode == OPCODE_INQUIRY) {
        // 记录搜索命令是否被固件接受：0x0C 表示「已有一轮搜索在进行」，此时新命令被丢弃。
        // 曾经完全没有这条日志，导致「列表一直空白」时无法区分「没扫到设备」与「命令没执行」。
        emitStatus(
            out,
            STAGE_INQUIRY,
            status == 0x00
                ? "inquiry command accepted, device discovery active"
                : ("inquiry command status=0x" + std::to_string(status) +
                   "(" + hciStatusReason(status) + ")"),
            status
        );
        return out;
    }

    if (opcode == OPCODE_READ_REMOTE_SUPPORTED_FEATURES ||
        opcode == OPCODE_READ_REMOTE_EXTENDED_FEATURES) {
        handleHciCommandStatusRemoteFeatures(out, status, opcode);
        return out;
    }

    if (opcode == OPCODE_AUTHENTICATION_REQUESTED) {
        handleHciCommandStatusAuthentication(out, status);
        return out;
    }

    if (opcode == OPCODE_SET_CONNECTION_ENCRYPTION) {
        handleHciCommandStatusEncryption(out, status);
        return out;
    }

    if (opcode == OPCODE_SETUP_SYNC_CONNECTION) {
        handleHciCommandStatusSetupSync(out, status);
        return out;
    }

    if (opcode == OPCODE_ACCEPT_SYNC_CONNECTION_REQUEST) {
        handleHciCommandStatusAcceptSync(out, status);
        return out;
    }

    if (opcode == OPCODE_REJECT_SYNC_CONNECTION_REQUEST) {
        handleHciCommandStatusRejectSync(out, status);
        return out;
    }

    return out;
}


void HfpStackEngine::handleHciCommandStatusCreateConnection(std::vector<NativeEvent>& out, uint8_t status) {
    if (status == 0x00) {
        emitStatus(out, STAGE_PAIRING, "create connection command accepted");
    } else {
        std::ostringstream oss;
        oss << "create connection command status=0x"
            << std::hex << std::uppercase << std::setw(2) << std::setfill('0')
            << static_cast<int>(status)
            << "(" << hciStatusReason(status) << ")";

        emitStatus(out, STAGE_PAIRING, oss.str(), status);

        if (status == 0x0B || status == 0x0C) {
            aclConnectRetryCount_ = 0;
            stage_ = STAGE_USB_READY;
            emitStatus(
                out,
                STAGE_USB_READY,
                status == 0x0B
                    ? "create connection reports already exists, wait incoming/upper-layer reconnect"
                    : "create connection reports transient busy(0x0C), wait incoming/upper-layer reconnect",
                status
            );
            return;
        }

        if (hasTargetAddress_ && aclConnectRetryCount_ < 3) {
            aclConnectRetryCount_++;
            emitStatus(
                out,
                STAGE_PAIRING,
                "retry ACL create connection attempt " + std::to_string(aclConnectRetryCount_) + "/3",
                status
            );
            auto retry = queueCreateAclConnection();
            out.insert(out.end(), retry.begin(), retry.end());
            return;
        }

        stage_ = STAGE_ERROR;
        emitStatus(out, STAGE_ERROR, oss.str(), status);
    }
}


void HfpStackEngine::handleHciCommandStatusRemoteFeatures(
    std::vector<NativeEvent>& out,
    uint8_t status,
    uint16_t opcode
) {
    if (status == 0x00) {
        emitStatus(out, STAGE_PAIRING, "remote feature read command accepted opcode=0x" +
                                           std::to_string(opcode));
    } else {
        remoteFeatureFlowPending_ = false;
        std::ostringstream oss;
        oss << "remote feature read command status=0x"
            << std::hex << std::uppercase << std::setw(2) << std::setfill('0')
            << static_cast<int>(status)
            << "(" << hciStatusReason(status) << "), fallback to direct authentication";
        emitStatus(out, STAGE_PAIRING, oss.str(), status);
        maybeRequestAuthentication(out);
    }
}


void HfpStackEngine::handleHciCommandStatusAuthentication(std::vector<NativeEvent>& out, uint8_t status) {
    if (status == 0x00) {
        authCommandPending_ = true;
        emitStatus(out, STAGE_PAIRING, "authentication requested command accepted");
    } else {
        authCommandPending_ = false;
        authComplete_ = false;
        encryptionCommandPending_ = false;
        encryptionComplete_ = false;

        std::ostringstream oss;
        oss << "authentication request command status=0x"
            << std::hex << std::uppercase << std::setw(2) << std::setfill('0')
            << static_cast<int>(status)
            << "(" << hciStatusReason(status) << "), fallback to SDP";
        emitStatus(out, STAGE_PAIRING, oss.str(), status);

        if (!sdpConnectRequested_ && aclHandle_ != 0) {
            auto l2 = queueL2capSdpConnect();
            out.insert(out.end(), l2.begin(), l2.end());
        }
    }
}


void HfpStackEngine::handleHciCommandStatusEncryption(std::vector<NativeEvent>& out, uint8_t status) {
    if (status == 0x00) {
        encryptionCommandPending_ = true;
        emitStatus(out, STAGE_PAIRING, "set connection encryption command accepted");
    } else {
        encryptionCommandPending_ = false;
        encryptionComplete_ = true;
        std::ostringstream oss;
        oss << "set connection encryption status=0x"
            << std::hex << std::uppercase << std::setw(2) << std::setfill('0')
            << static_cast<int>(status)
            << "(" << hciStatusReason(status) << "), continue with RFCOMM";
        emitStatus(out, STAGE_PAIRING, oss.str(), status);

        if (rfcommConnectPendingAfterAuth_ && stage_ >= STAGE_SDP_DONE && rfcommRemoteCid_ == 0) {
            auto rfcomm = queueL2capRfcommConnect();
            out.insert(out.end(), rfcomm.begin(), rfcomm.end());
        }
    }
}


void HfpStackEngine::handleHciCommandStatusSetupSync(std::vector<NativeEvent>& out, uint8_t status) {
    const size_t profileIndex = scoLastRequestedProfileIndex(scoRetryCount_);
    const ScoConnectProfile& profile = kScoConnectProfiles[profileIndex];
    if (status == 0x00) {
        emitStatus(
            out,
            STAGE_HFP_SLC,
            "setup sync command accepted profile=" + std::string(profile.tag) +
                " " + scoProfileSummary(profile)
        );
    } else {
        scoRequested_ = false;
        std::ostringstream oss;
        oss << "setup sync command rejected status="
            << static_cast<int>(status)
            << "(" << hciStatusReason(status) << ")"
            << " profile=" << profile.tag
            << " " << scoProfileSummary(profile);
        emitStatus(out, STAGE_HFP_SLC, oss.str(), status);
    }
}


void HfpStackEngine::handleHciCommandStatusAcceptSync(std::vector<NativeEvent>& out, uint8_t status) {
    const size_t profileIndex = scoLastRequestedProfileIndex(scoRetryCount_);
    const ScoConnectProfile& profile = kScoConnectProfiles[profileIndex];
    if (status == 0x00) {
        emitStatus(
            out,
            STAGE_HFP_SLC,
            "accept sync request command accepted profile=" + std::string(profile.tag) +
                " " + scoProfileSummary(profile)
        );
    } else {
        scoRequested_ = false;
        std::ostringstream oss;
        oss << "accept sync request command rejected status="
            << static_cast<int>(status)
            << "(" << hciStatusReason(status) << ")"
            << " profile=" << profile.tag
            << " " << scoProfileSummary(profile);
        emitStatus(out, STAGE_HFP_SLC, oss.str(), status);
    }
}


void HfpStackEngine::handleHciCommandStatusRejectSync(std::vector<NativeEvent>& out, uint8_t status) {
    if (status == 0x00) {
        emitStatus(out, STAGE_HFP_SLC, "reject sync request command accepted");
    } else {
        emitStatus(
            out,
            STAGE_HFP_SLC,
            "reject sync request command status=" + std::to_string(status) +
                "(" + hciStatusReason(status) + ")",
            status
        );
    }
}

}  // namespace hfp
