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

std::vector<NativeEvent> HfpStackEngine::tick(int64_t nowMs) {
    std::vector<NativeEvent> out;
    lastTickNowMs_ = nowMs;

    auto nativeScoEvents = drainNativeScoTransportEvents(nowMs);
    out.insert(out.end(), nativeScoEvents.begin(), nativeScoEvents.end());

    if (stage_ == STAGE_STACK_INIT && !initSequenceComplete_ && !realtekPatchInProgress_) {
        if (stageEnterMs_ == 0) {
            stageEnterMs_ = nowMs;
        } else if (nowMs - stageEnterMs_ > 8000) {
            initSequenceComplete_ = true;
            stage_ = STAGE_USB_READY;
            emitStatus(out, STAGE_STACK_INIT, "init ack timeout, continue passive discoverable mode");
        }
    }

    if (stage_ == STAGE_RFCOMM_CONNECTED && rfcommMscExchanged_ && slcPhase_ == 0) {
        auto slc = queueSlcCommands();
        out.insert(out.end(), slc.begin(), slc.end());
        slcCmdSentMs_ = nowMs;
    } else if (
        stage_ == STAGE_RFCOMM_CONNECTED &&
        aclHandle_ != 0 &&
        rfcommRemoteCid_ != 0 &&
        rfcommDlciEstablished_ &&
        rfcommMscExchanged_ &&
        slcPhase_ >= 1 &&
        slcPhase_ < 6
    ) {
        if (slcCmdSentMs_ == 0) {
            slcCmdSentMs_ = nowMs;
        } else if (nowMs - slcCmdSentMs_ >= 1800 && slcCmdRetryCount_ < 3) {
            slcCmdRetryCount_++;
            slcCmdSentMs_ = nowMs;
            auto retry = queueSlcCurrentPhaseRetry();
            out.insert(out.end(), retry.begin(), retry.end());
        }
    }

    if (
        rfcommDeferredReopenPending_ &&
        aclHandle_ != 0 &&
        rfcommRemoteCid_ == 0 &&
        rfcommDisconnReopenCount_ < 4 &&
        (callActive_ || callSetupActive_ || localAnswerPending_ || rfcommReconnectPending_) &&
        (lastRfcommConnectAttemptMs_ == 0 || nowMs - lastRfcommConnectAttemptMs_ >= 1200)
    ) {
        rfcommDeferredReopenPending_ = false;
        rfcommDisconnReopenCount_++;
        auto reopen = queueL2capRfcommConnect();
        out.insert(out.end(), reopen.begin(), reopen.end());
        lastProgressMs_ = nowMs;
    }

    if ((stage_ == STAGE_L2CAP_CONNECTED || (stage_ == STAGE_SCO_ACTIVE && !rfcommDlciEstablished_))
            && aclHandle_ != 0) {
        // Progress immediately when config handshake is complete. Waiting for a quiet idle window
        // can stall RFCOMM/SLC if peer traffic keeps refreshing progress timestamps.
        if (sdpRemoteCid_ != 0 && !sdpSearchSent_ && sdpConfigReqHandled_ && sdpConfigRspOk_) {
            auto sdp = queueSdpServiceSearch();
            out.insert(out.end(), sdp.begin(), sdp.end());
            sdpSearchSent_ = true;
            sdpSearchRetryCount_ = 0;
            lastProgressMs_ = nowMs;
        }

        if (rfcommRemoteCid_ != 0 && !rfcommDlciEstablished_ && rfcommConfigReqHandled_ &&
            rfcommConfigRspOk_ && !rfcommSabmSent_) {
            const int emitStage = (stage_ == STAGE_SCO_ACTIVE) ? STAGE_SCO_ACTIVE : STAGE_L2CAP_CONNECTED;
            {
                std::ostringstream oss;
                oss << "RFCOMM ready to send SABM rfcommChannel=" << std::dec << static_cast<int>(rfcommChannel_)
                    << " remoteCid=0x" << std::hex << std::uppercase << std::setw(4) << std::setfill('0')
                    << rfcommRemoteCid_;
                emitStatus(out, emitStage, oss.str());
            }
            auto sabm = queueRfcommSabm();
            out.insert(out.end(), sabm.begin(), sabm.end());
            rfcommSabmSent_ = true;
            rfcommSabmRetryCount_ = 0;
            rfcommReconnectPending_ = false;
            rfcommAclRefreshPending_ = false;
            lastProgressMs_ = nowMs;
        }
    }

    if ((stage_ == STAGE_L2CAP_CONNECTED || (stage_ == STAGE_SCO_ACTIVE && !rfcommDlciEstablished_))
            && aclHandle_ != 0 && lastProgressMs_ > 0 && nowMs - lastProgressMs_ > 1200) {
        const int diagStage = stage_;
        if (sdpRemoteCid_ != 0 && !sdpSearchSent_ && sdpConfigReqHandled_ && sdpConfigRspOk_) {
            auto sdp = queueSdpServiceSearch();
            out.insert(out.end(), sdp.begin(), sdp.end());
            sdpSearchSent_ = true;
            sdpSearchRetryCount_ = 0;
            lastProgressMs_ = nowMs;
        }

        if (rfcommRemoteCid_ != 0 && !rfcommDlciEstablished_ && rfcommConfigReqHandled_ &&
            rfcommConfigRspOk_ && !rfcommSabmSent_) {
            auto sabm = queueRfcommSabm();
            out.insert(out.end(), sabm.begin(), sabm.end());
            rfcommSabmSent_ = true;
            rfcommSabmRetryCount_ = 0;
            rfcommReconnectPending_ = false;
            rfcommAclRefreshPending_ = false;
            lastProgressMs_ = nowMs;
        }

        if (sdpRemoteCid_ != 0 && sdpSearchSent_ && sdpSearchRetryCount_ < 3) {
            const uint16_t retryCid = sdpRemoteCid_;
            std::ostringstream oss;
            oss << "SDP search pending, retry " << (static_cast<int>(sdpSearchRetryCount_) + 1)
                << "/3 cid=0x" << std::hex << std::uppercase << std::setw(4) << std::setfill('0') << retryCid;
            emitStatus(out, diagStage, oss.str());
            auto sdpRetry = queueSdpServiceSearch(retryCid);
            out.insert(out.end(), sdpRetry.begin(), sdpRetry.end());
            sdpSearchRetryCount_++;
            lastProgressMs_ = nowMs;
        }

        if (rfcommRemoteCid_ != 0 && rfcommSabmSent_ && !rfcommMuxEstablished_ && rfcommSabmRetryCount_ < 3) {
            std::ostringstream oss;
            oss << "RFCOMM SABM pending, retry " << (static_cast<int>(rfcommSabmRetryCount_) + 1)
                << "/3 channel=" << std::dec << static_cast<int>(rfcommChannel_)
                << " remoteCid=0x" << std::hex << std::uppercase << std::setw(4) << std::setfill('0')
                << rfcommRemoteCid_;
            emitStatus(out, diagStage, oss.str());
            rfcommSabmRetryCount_++;
            auto sabmRetry = queueRfcommSabm();
            out.insert(out.end(), sabmRetry.begin(), sabmRetry.end());
            if (sabmRetry.empty() && rfcommSabmRetryCount_ > 0) {
                rfcommSabmRetryCount_--;
            }
            lastProgressMs_ = nowMs;
        }

        if (rfcommRemoteCid_ != 0 && rfcommSabmSent_ && !rfcommMuxEstablished_ &&
            rfcommSabmRetryCount_ >= 3 && !rfcommReconnectPending_) {
            if (rfcommTimeoutRecoveryCount_ >= 2 && aclHandle_ != 0 && !rfcommAclRefreshPending_ && !scoActive_) {
                emitStatus(
                    out,
                    diagStage,
                    "RFCOMM repeated timeout, escalate to ACL refresh channel=" +
                        std::to_string(static_cast<int>(rfcommChannel_))
                );

                emitOutbound(
                    out,
                    EVENT_OUTBOUND_HCI,
                    diagStage,
                    OPCODE_DISCONNECT,
                    hciCommand(OPCODE_DISCONNECT, hciDisconnectPayload(aclHandle_)),
                    "Disconnect old ACL after repeated RFCOMM timeout"
                );

                rfcommAclRefreshPending_ = true;
                rfcommReconnectPending_ = false;
                rfcommTimeoutRecoveryCount_ = 0;
                lastProgressMs_ = nowMs;
                return out;
            }

            if (rfcommDisconnReopenCount_ < 4) {
                {
                    std::ostringstream oss;
                    oss << "RFCOMM SABM timeout, request RFCOMM L2CAP reconnect channel="
                        << std::dec << static_cast<int>(rfcommChannel_) << " remoteCid=0x"
                        << std::hex << std::uppercase << std::setw(4) << std::setfill('0') << rfcommRemoteCid_;
                    emitStatus(out, diagStage, oss.str());
                }

                std::vector<uint8_t> discReq = {
                    0x06,
                    l2capIdentifier_++,
                    0x04,
                    0x00,
                    static_cast<uint8_t>(rfcommRemoteCid_ & 0xFF),
                    static_cast<uint8_t>((rfcommRemoteCid_ >> 8) & 0xFF),
                    static_cast<uint8_t>(rfcommLocalCid_ & 0xFF),
                    static_cast<uint8_t>((rfcommLocalCid_ >> 8) & 0xFF),
                };

                emitOutbound(
                    out,
                    EVENT_OUTBOUND_HCI,
                    diagStage,
                    0x101D,
                    aclL2capPacket(aclHandle_, 0x0001, discReq),
                    "L2CAP disconn req for RFCOMM timeout recovery"
                );

                rfcommReconnectPending_ = true;
                rfcommTimeoutRecoveryCount_++;
                lastProgressMs_ = nowMs;
            }
        }

        if (rfcommReconnectPending_ && lastProgressMs_ > 0 && nowMs - lastProgressMs_ > 1500) {
            emitStatus(
                out,
                diagStage,
                "RFCOMM reconnect wait timeout, force reopen channel=" +
                    std::to_string(static_cast<int>(rfcommChannel_))
            );
            resetRfcommChannelState(false);
            if (rfcommDisconnReopenCount_ < 4) {
                rfcommDisconnReopenCount_++;
                auto rfcommReconnect = queueL2capRfcommConnect();
                out.insert(out.end(), rfcommReconnect.begin(), rfcommReconnect.end());
            }
            lastProgressMs_ = nowMs;
        }

        if (sdpSearchSent_ && sdpSearchRetryCount_ >= 3 && rfcommRemoteCid_ == 0 && !scoActive_) {
            stage_ = STAGE_SDP_DONE;
            std::ostringstream oss;
            oss << "SDP response timeout, fallback to default RFCOMM channel="
                << std::dec << static_cast<int>(rfcommChannel_) << " localCid=0x"
                << std::hex << std::uppercase << std::setw(4) << std::setfill('0') << rfcommLocalCid_;
            emitStatus(
                out,
                STAGE_SDP_DONE,
                oss.str()
            );
            auto rfcomm = queueL2capRfcommConnect();
            out.insert(out.end(), rfcomm.begin(), rfcomm.end());
            lastProgressMs_ = nowMs;
        }
    }

    const bool callAudioWanted = callActive_ || callSetupActive_;
    const bool slcReadyForSco =
        aclHandle_ != 0 &&
        slcPhase_ >= 6 &&
        stage_ >= STAGE_RFCOMM_CONNECTED &&
        stage_ <= STAGE_READY;

    if (scoReason19VerifyPending_) {
        if (!scoReason19ClccSent_ && slcReadyForSco && rfcommDlciEstablished_ && rfcommRemoteCid_ != 0) {
            const uint8_t dlci = static_cast<uint8_t>(rfcommChannel_ << 1);
            const std::string clccCmd = "AT+CLCC\r";
            const std::vector<uint8_t> info(clccCmd.begin(), clccCmd.end());
            const std::vector<uint8_t> frame = rfcommBuildFrame(
                rfcommAddressByte(dlci, true),
                RFCOMM_CTRL_UIH_TX,
                info,
                std::optional<uint8_t>{7}
            );
            emitOutbound(
                out,
                EVENT_OUTBOUND_HCI,
                STAGE_HFP_SLC,
                0x2012,
                aclL2capPacket(aclHandle_, rfcommRemoteCid_, frame),
                "HFP reason=19 AT+CLCC verify"
            );
            emitStatus(out, STAGE_HFP_SLC, "runtime HFP AT sent: AT+CLCC (reason19 verify)");
            scoReason19ClccSent_ = true;
            lastClccPollAtMs_ = nowMs;
        } else if (nowMs - scoReason19VerifySinceMs_ >= 1500) {
            const bool hadEverConnected = callEverConnected_ || callActive_;
            callActive_ = false;
            callSetupActive_ = false;
            callIndicatorValue_ = 0;
            callSetupIndicatorValue_ = 0;
            callStateUpdatedMs_ = nowMs;
            scoReason19VerifyPending_ = false;
            scoReason19ClccSent_ = false;
            callEverConnected_ = false;
            localOutgoingPending_ = false;
            localHangupPending_ = false;
            localAnswerPending_ = false;
            emitStatus(out, STAGE_READY,
                    hadEverConnected ? "HFP call event remote_hangup_connected" : "HFP call event setup_cleared");
            emitStatus(out, STAGE_READY, "HFP call state idle");
            emitStatus(out, STAGE_READY, "HFP call indicators call=0 setup=0");
        }
    }

    if (
        slcReadyForSco &&
        (localAnswerPending_ || localOutgoingPending_) &&
        callSetupActive_ &&
        !callActive_ &&
        rfcommDlciEstablished_ &&
        rfcommRemoteCid_ != 0
    ) {
        if (lastClccPollAtMs_ == 0 || nowMs - lastClccPollAtMs_ >= 2500) {
            const uint8_t dlci = static_cast<uint8_t>(rfcommChannel_ << 1);
            const std::string clccCmd = "AT+CLCC\r";
            const std::vector<uint8_t> info(clccCmd.begin(), clccCmd.end());
            const std::vector<uint8_t> frame = rfcommBuildFrame(
                rfcommAddressByte(dlci, true),
                RFCOMM_CTRL_UIH_TX,
                info,
                std::optional<uint8_t>{7}
            );

            emitOutbound(
                out,
                EVENT_OUTBOUND_HCI,
                STAGE_HFP_SLC,
                0x2011,
                aclL2capPacket(aclHandle_, rfcommRemoteCid_, frame),
                "HFP runtime AT+CLCC poll"
            );
            emitStatus(out, STAGE_HFP_SLC, "runtime HFP AT sent: AT+CLCC");
            lastClccPollAtMs_ = nowMs;
        }
    } else if (!callSetupActive_ || callActive_) {
        lastClccPollAtMs_ = 0;
    }

    if (!callAudioWanted && !scoActive_) {
        scoRetryCount_ = 0;
        scoRetryBackoffUntilMs_ = 0;
        scoPacketBytesHint_ = kScoPacketDefaultBytes;
        scoRxLinearBuffer_.clear();
        scoTxLinearBuffer_.clear();
    }

    const bool shouldActivelyRequestSco =
        callActive_ || (callSetupActive_ && (localAnswerPending_ || localOutgoingPending_));

    if (slcReadyForSco && shouldActivelyRequestSco && !scoActive_ && !scoRequested_) {
        bool passiveWaitActive = false;
        if (kScoPreferPassiveAccept) {
            const int64_t referenceMs =
                callStateUpdatedMs_ > 0 ? callStateUpdatedMs_ : lastProgressMs_;
            const int64_t graceMs = callActive_
                ? kScoPassiveAcceptCallGraceMs
                : kScoPassiveAcceptAnswerGraceMs;
            passiveWaitActive =
                referenceMs > 0 && nowMs >= referenceMs && (nowMs - referenceMs) < graceMs;
        }

        if (!passiveWaitActive && (scoRetryBackoffUntilMs_ == 0 || nowMs >= scoRetryBackoffUntilMs_)) {
            if (kScoPreferPassiveAccept) {
                emitStatus(
                    out,
                    STAGE_HFP_SLC,
                    "passive SCO wait expired, request local SCO setup"
                );
            }

            auto sco = queueScoConnect();
            out.insert(out.end(), sco.begin(), sco.end());
            if (!sco.empty()) {
                const uint8_t nextRetry = static_cast<uint8_t>(
                    std::min<int>(static_cast<int>(scoRetryCount_) + 1, 8)
                );
                scoRetryCount_ = nextRetry;
                const int64_t backoffMs = 1200 + static_cast<int64_t>(std::min<int>(nextRetry, 5)) * 800;
                scoRetryBackoffUntilMs_ = nowMs + backoffMs;
            }
        }
    }

    // 持续搜索：一轮 inquiry 结束（discoverStarted_ 归零）后自动起下一轮；
    // 单轮 Inquiry_Length = 0x0C (15.36s)，静默超过 28s 说明固件未回报 Inquiry Complete，此时重起一轮。
    if (discoveryWanted_ && stage_ == STAGE_INQUIRY && nowMs - inquiryAttemptMs_ > 1'200
            && (!discoverStarted_ || (lastProgressMs_ > 0 && nowMs - lastProgressMs_ > 28'000))) {
        auto inquiry = startDiscovery();
        out.insert(out.end(), inquiry.begin(), inquiry.end());
        inquiryAttemptMs_ = nowMs;
        lastProgressMs_ = nowMs;
    }

    return out;
}

}  // namespace hfp
