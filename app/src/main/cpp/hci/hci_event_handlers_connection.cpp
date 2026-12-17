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

std::vector<NativeEvent> HfpStackEngine::handleHciConnectionRequest(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    const uint8_t linkType = bytes[12];
    std::array<uint8_t, 6> addr {};
    std::copy(bytes.begin() + 3, bytes.begin() + 9, addr.begin());

    const bool targetMatch = hasTargetAddress_ && addr == targetAddressLe_;

    if (linkType == 0x01) {
        if (!targetMatch) {
            // 尚未绑定任何目标手机时：适配器处于「可被发现」，用户在目标手机的蓝牙列表里
            // 点中适配器就会发起连接。此时对端 MAC 是用户主动选择的结果，比 inquiry 扫描
            // 更可靠（扫描需要对方停在被发现页且被周围干扰吞掉时经常 0 结果）。
            // 把该地址作为「候选目标」上报，由界面展示 MAC 并交由用户确认绑定；
            // 只有已绑定其它目标时才继续拒绝非目标连接。
            if (!hasTargetAddress_) {
                emitStatus(
                    out,
                    STAGE_PAIRING,
                    "incoming peer candidate " + macToString(addr)
                );
                emitOutbound(
                    out,
                    EVENT_OUTBOUND_HCI,
                    STAGE_PAIRING,
                    OPCODE_ACCEPT_CONNECTION_REQUEST,
                    hciCommand(
                        OPCODE_ACCEPT_CONNECTION_REQUEST,
                        hciAcceptConnectionPayload(addr, ACCEPT_ROLE_REMAIN_SLAVE)
                    ),
                    "Accept Connection Request (candidate peer, no target bound yet)"
                );
                return out;
            }
            emitStatus(out, STAGE_PAIRING, "ignore non-target incoming ACL request from " + macToString(addr));
            emitOutbound(
                out,
                EVENT_OUTBOUND_HCI,
                STAGE_PAIRING,
                OPCODE_REJECT_CONNECTION_REQUEST,
                hciCommand(OPCODE_REJECT_CONNECTION_REQUEST, hciRejectConnectionPayload(addr, 0x0F)),
                "Reject Connection Request (non-target peer)"
            );
            return out;
        }

        if (discoverStarted_) {
            emitStatus(out, STAGE_INQUIRY, "incoming connection while inquiry active, cancel inquiry");
            emitOutbound(
                out,
                EVENT_OUTBOUND_HCI,
                STAGE_INQUIRY,
                OPCODE_INQUIRY_CANCEL,
                hciCommand(OPCODE_INQUIRY_CANCEL, {}),
                "HCI Inquiry Cancel (incoming connect request)"
            );
            discoverStarted_ = false;
            inquiryCancelPending_ = false;
        }

        emitStatus(out, STAGE_PAIRING, "incoming ACL connection request from " + macToString(addr));
        emitOutbound(
            out,
            EVENT_OUTBOUND_HCI,
            STAGE_PAIRING,
            OPCODE_ACCEPT_CONNECTION_REQUEST,
            hciCommand(
                OPCODE_ACCEPT_CONNECTION_REQUEST,
                hciAcceptConnectionPayload(addr, ACCEPT_ROLE_REMAIN_SLAVE)
            ),
            "Accept Connection Request (role=remain_slave)"
        );
        return out;
    }

    if (linkType == 0x00 || linkType == 0x02) {
        const bool slcReadyForSco =
            aclHandle_ != 0 &&
            slcPhase_ >= 6 &&
            stage_ >= STAGE_RFCOMM_CONNECTED &&
            stage_ <= STAGE_READY;

        if (!targetMatch) {
            emitStatus(out, STAGE_HFP_SLC, "ignore non-target incoming sync request from " + macToString(addr));
            emitOutbound(
                out,
                EVENT_OUTBOUND_HCI,
                STAGE_HFP_SLC,
                OPCODE_REJECT_SYNC_CONNECTION_REQUEST,
                hciCommand(OPCODE_REJECT_SYNC_CONNECTION_REQUEST, hciRejectConnectionPayload(addr, 0x0F)),
                "Reject Synchronous Connection Request (non-target peer)"
            );
            return out;
        }

        if (!slcReadyForSco) {
            emitStatus(
                out,
                STAGE_HFP_SLC,
                "incoming sync request before SLC ready, reject linkType=" + std::to_string(linkType)
            );
            emitOutbound(
                out,
                EVENT_OUTBOUND_HCI,
                STAGE_HFP_SLC,
                OPCODE_REJECT_SYNC_CONNECTION_REQUEST,
                hciCommand(OPCODE_REJECT_SYNC_CONNECTION_REQUEST, hciRejectConnectionPayload(addr, 0x0D)),
                "Reject Synchronous Connection Request (SLC not ready)"
            );
            return out;
        }

        const size_t profileIndex = scoProfileIndexForRetry(scoRetryCount_);
        const ScoConnectProfile& profile = kScoConnectProfiles[profileIndex];

        std::vector<uint8_t> syncParams;
        syncParams.reserve(21);
        syncParams.insert(syncParams.end(), addr.begin(), addr.end());

        syncParams.push_back(static_cast<uint8_t>(profile.txBandwidth & 0xFF));
        syncParams.push_back(static_cast<uint8_t>((profile.txBandwidth >> 8) & 0xFF));
        syncParams.push_back(static_cast<uint8_t>((profile.txBandwidth >> 16) & 0xFF));
        syncParams.push_back(static_cast<uint8_t>((profile.txBandwidth >> 24) & 0xFF));

        syncParams.push_back(static_cast<uint8_t>(profile.rxBandwidth & 0xFF));
        syncParams.push_back(static_cast<uint8_t>((profile.rxBandwidth >> 8) & 0xFF));
        syncParams.push_back(static_cast<uint8_t>((profile.rxBandwidth >> 16) & 0xFF));
        syncParams.push_back(static_cast<uint8_t>((profile.rxBandwidth >> 24) & 0xFF));

        syncParams.push_back(static_cast<uint8_t>(profile.maxLatency & 0xFF));
        syncParams.push_back(static_cast<uint8_t>((profile.maxLatency >> 8) & 0xFF));

        syncParams.push_back(static_cast<uint8_t>(profile.voiceSetting & 0xFF));
        syncParams.push_back(static_cast<uint8_t>((profile.voiceSetting >> 8) & 0xFF));

        syncParams.push_back(profile.retransmissionEffort);

        syncParams.push_back(static_cast<uint8_t>(profile.packetType & 0xFF));
        syncParams.push_back(static_cast<uint8_t>((profile.packetType >> 8) & 0xFF));

        emitStatus(
            out,
            STAGE_HFP_SLC,
            "incoming sync request linkType=" + std::to_string(linkType) +
                " from=" + macToString(addr) +
                " mode=passive_accept profile=" + std::string(profile.tag) +
                " " + scoProfileSummary(profile)
        );

        // Some AGs send incoming SCO/eSCO request before any RFCOMM RING/+CIEV(callsetup)
        // report. Synthesize an incoming setup signal once so auto-answer can still trigger.
        if (!callActive_ && !callSetupActive_) {
            callSetupActive_ = true;
            callIndicatorValue_ = 0;
            callStateUpdatedMs_ = lastProgressMs_;
            callEverConnected_ = false;
            localHangupPending_ = false;

            if (localOutgoingPending_) {
                callSetupIndicatorValue_ = 3;
                emitStatus(out, STAGE_READY, "HFP outgoing setup detected (sync_fallback)");
                emitStatus(out, STAGE_READY, "HFP call event outgoing_alerting");
            } else {
                callSetupIndicatorValue_ = 1;
                emitStatus(out, STAGE_READY, "HFP incoming ring detected (sync_fallback)");
                emitStatus(out, STAGE_READY, "HFP call event incoming_ringing");
            }
            emitStatus(out, STAGE_READY, "HFP call state active call=0 setup=1");
            emitStatus(
                out,
                STAGE_READY,
                "HFP call indicators call=0 setup=" + std::to_string(callSetupIndicatorValue_)
            );
        }

        emitOutbound(
            out,
            EVENT_OUTBOUND_HCI,
            STAGE_HFP_SLC,
            OPCODE_ACCEPT_SYNC_CONNECTION_REQUEST,
            hciCommand(OPCODE_ACCEPT_SYNC_CONNECTION_REQUEST, syncParams),
            "Accept Synchronous Connection Request profile=" + std::string(profile.tag)
        );
        scoRequested_ = true;
        return out;
    }

    emitStatus(out, STAGE_HFP_SLC, "incoming connection request with unsupported linkType=" + std::to_string(linkType));
    return out;
}


std::vector<NativeEvent> HfpStackEngine::handleHciConnectionComplete(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    const uint8_t status = bytes[3];
    std::array<uint8_t, 6> peerAddr {};
    std::copy(bytes.begin() + 6, bytes.begin() + 12, peerAddr.begin());
    const std::string peerMac = macToString(peerAddr);

    if (status != 0x00) {
        std::ostringstream oss;
        oss << "ACL connection complete failed status=0x"
            << std::hex << std::uppercase << std::setw(2) << std::setfill('0')
            << static_cast<int>(status)
            << "(" << hciStatusReason(status) << ")"
            << " peer=" << peerMac;

        stage_ = STAGE_PAIRING;
        emitStatus(out, STAGE_PAIRING, oss.str(), status);

        if (status == 0x0B || status == 0x0C) {
            aclConnectRetryCount_ = 0;
            stage_ = STAGE_USB_READY;
            emitStatus(
                out,
                STAGE_USB_READY,
                status == 0x0B
                    ? "ACL already exists, wait incoming/upper-layer reconnect"
                    : "ACL create transient busy(0x0C), wait incoming/upper-layer reconnect",
                status
            );
            return out;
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
            return out;
        }

        if (isAuthRelatedAclFailure(status)) {
            linkKeyDb_.erase(peerMac);
            savePersistedLinkKeys(linkKeyDb_);
            emitOutbound(
                out,
                EVENT_OUTBOUND_HCI,
                STAGE_PAIRING,
                OPCODE_DELETE_STORED_LINK_KEY,
                hciCommand(OPCODE_DELETE_STORED_LINK_KEY, hciDeleteStoredLinkKeyPayload(peerAddr)),
                "Delete stored link key after repeated ACL auth-related failure"
            );
            stage_ = STAGE_USB_READY;
            emitStatus(
                out,
                STAGE_USB_READY,
                "fallback to discoverable/passive mode after repeated ACL auth-related failure",
                status
            );
            return out;
        }

        emitStatus(out, STAGE_ERROR, oss.str(), status);
        return out;
    }

    aclHandle_ = static_cast<uint16_t>(bytes[4] | (bytes[5] << 8));
    std::copy(peerAddr.begin(), peerAddr.end(), activeAddressLe_.begin());
    aclReassemblyActive_ = false;
    aclReassemblyCid_ = 0;
    aclReassemblyExpectedLen_ = 0;
    aclReassemblyPayload_.clear();
    stage_ = STAGE_ACL_CONNECTED;
    discoverStarted_ = false;
    connectRequestPending_ = false;
    inquiryCancelPending_ = false;
    aclConnectRetryCount_ = 0;
    sdpConfigReqHandled_ = false;
    sdpConfigRspOk_ = false;
    sdpSearchSent_ = false;
    sdpSearchRetryCount_ = 0;
    sdpConnectRequested_ = false;
    authCommandPending_ = false;
    authComplete_ = false;
    encryptionCommandPending_ = false;
    encryptionComplete_ = false;
    remoteFeatureFlowPending_ = true;
    remoteExtLastPage_ = 0;
    remoteExtMaxPage_ = 0;
    rfcommConfigReqHandled_ = false;
    rfcommConfigRspOk_ = false;
    rfcommSabmSent_ = false;
    rfcommSabmRetryCount_ = 0;
    rfcommMuxEstablished_ = false;
    rfcommDlciEstablished_ = false;
    slcPhase_ = 0;
    rfcommPnNegotiated_ = false;
    rfcommMscSent_ = false;
    rfcommMscExchanged_ = false;
    rfcommReconnectPending_ = false;
    rfcommAclRefreshPending_ = false;
    rfcommTimeoutRecoveryCount_ = 0;
    rfcommConnectPendingAfterAuth_ = false;
    rfcommDisconnReopenCount_ = 0;
    rfcommDeferredReopenPending_ = false;
    lastRfcommConnectAttemptMs_ = 0;
    scoRequested_ = false;
    scoActive_ = false;
    scoHandle_ = 0;
    scoRetryCount_ = 0;
    scoRetryBackoffUntilMs_ = 0;
    scoPacketBytesHint_ = kScoPacketDefaultBytes;
    scoRxLinearBuffer_.clear();
    scoTxLinearBuffer_.clear();
    callActive_ = false;
    callSetupActive_ = false;
    callStateUpdatedMs_ = 0;
    lastClccPollAtMs_ = 0;
    callIndicatorValue_ = 0;
    callSetupIndicatorValue_ = 0;
    localOutgoingPending_ = false;
    localHangupPending_ = false;
    localAnswerPending_ = false;
    callEverConnected_ = false;

    emitStatus(out, STAGE_ACL_CONNECTED, "ACL link connected, handle=" + std::to_string(aclHandle_));

    std::vector<uint8_t> featurePayload;
    featurePayload.push_back(static_cast<uint8_t>(aclHandle_ & 0xFF));
    featurePayload.push_back(static_cast<uint8_t>((aclHandle_ >> 8) & 0x0F));
    emitStatus(out, STAGE_PAIRING, "read remote supported features before authentication");
    emitOutbound(
        out,
        EVENT_OUTBOUND_HCI,
        STAGE_PAIRING,
        OPCODE_READ_REMOTE_SUPPORTED_FEATURES,
        hciCommand(OPCODE_READ_REMOTE_SUPPORTED_FEATURES, featurePayload),
        "HCI Read Remote Supported Features"
    );
    return out;
}

}  // namespace hfp
