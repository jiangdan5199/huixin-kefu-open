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

std::vector<int16_t> HfpStackEngine::mixAudio(
    const std::vector<int16_t>& callPcm,
    const std::vector<int16_t>& aiPcm,
    float aiGain
) const {
    const size_t maxSize = std::max(callPcm.size(), aiPcm.size());
    std::vector<int16_t> mixed(maxSize, 0);

    const float gain = std::max(0.0f, std::min(aiGain, 3.0f));
    for (size_t i = 0; i < maxSize; i++) {
        const float callSample = i < callPcm.size() ? static_cast<float>(callPcm[i]) : 0.0f;
        const float aiSample = i < aiPcm.size() ? static_cast<float>(aiPcm[i]) * gain : 0.0f;
        const float sum = callSample + aiSample;
        const float clipped = std::max(-32768.0f, std::min(32767.0f, sum));
        mixed[i] = static_cast<int16_t>(std::lround(clipped));
    }
    return mixed;
}


std::vector<NativeEvent> HfpStackEngine::handleScoPacket(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    if (bytes.size() < 4) {
        return out;
    }

    const uint16_t handleFlags = static_cast<uint16_t>(bytes[1] | (bytes[2] << 8));
    const uint16_t handle = static_cast<uint16_t>(handleFlags & 0x0FFF);
    const uint8_t payloadLen = bytes[3];
    if (bytes.size() < static_cast<size_t>(payloadLen) + 4) {
        return out;
    }

    if (!scoActive_ || scoHandle_ == 0) {
        return out;
    }

    const uint16_t activeScoHandle = static_cast<uint16_t>(scoHandle_ & 0x0FFF);
    if (handle != activeScoHandle) {
        return out;
    }

    std::vector<uint8_t> payload(
        bytes.begin() + 4,
        bytes.begin() + 4 + payloadLen
    );

    if (payloadLen >= kScoPacketMinBytes && payloadLen <= kScoPacketMaxBytes) {
        const size_t observed = static_cast<size_t>(payloadLen);
        if (observed != scoPacketBytesHint_) {
            scoPacketBytesHint_ = observed;
            emitStatus(
                out,
                STAGE_SCO_ACTIVE,
                "SCO packet hint bytes=" + std::to_string(scoPacketBytesHint_)
            );
        }
    }

    scoRxLinearBuffer_.insert(scoRxLinearBuffer_.end(), payload.begin(), payload.end());
    if (scoRxLinearBuffer_.size() > kScoLinearBufferLimit) {
        const size_t dropBytes = scoRxLinearBuffer_.size() - kScoLinearBufferLimit;
        scoRxLinearBuffer_.erase(
            scoRxLinearBuffer_.begin(),
            scoRxLinearBuffer_.begin() + static_cast<std::vector<uint8_t>::difference_type>(dropBytes)
        );
        emitStatus(out, STAGE_SCO_ACTIVE, "SCO RX buffer trimmed bytes=" + std::to_string(dropBytes));
    }

    size_t emitOffset = 0;
    while (emitOffset + kScoPcmFrameBytes <= scoRxLinearBuffer_.size()) {
        std::vector<uint8_t> frame(
            scoRxLinearBuffer_.begin() + static_cast<std::vector<uint8_t>::difference_type>(emitOffset),
            scoRxLinearBuffer_.begin() + static_cast<std::vector<uint8_t>::difference_type>(emitOffset + kScoPcmFrameBytes)
        );

        out.push_back(NativeEvent {
            .type = EVENT_SCO_AUDIO,
            .stage = STAGE_SCO_ACTIVE,
            .code = 0,
            .payload = std::move(frame),
            .message = "SCO RX audio frame320",
        });

        emitOffset += kScoPcmFrameBytes;
    }

    if (emitOffset > 0) {
        scoRxLinearBuffer_.erase(
            scoRxLinearBuffer_.begin(),
            scoRxLinearBuffer_.begin() + static_cast<std::vector<uint8_t>::difference_type>(emitOffset)
        );

        // Some AG devices keep reporting incoming callsetup=1 after ATA while SCO voice is already flowing.
        // Only auto-answer incoming path is allowed to promote by SCO RX; outgoing must wait AG call indicators.
        const bool canPromoteToConnectedBySco =
            !localHangupPending_ &&
            !localOutgoingPending_ &&
            localAnswerPending_ &&
            callSetupIndicatorValue_ <= 1;
        if (!callActive_ && callSetupActive_ && canPromoteToConnectedBySco) {
            const int64_t setupAgeMs =
                (callStateUpdatedMs_ > 0 && lastProgressMs_ >= callStateUpdatedMs_)
                    ? (lastProgressMs_ - callStateUpdatedMs_)
                    : 0;
            if (setupAgeMs >= 1200) {
                callActive_ = true;
                callSetupActive_ = false;
                callIndicatorValue_ = 1;
                callSetupIndicatorValue_ = 0;
                callEverConnected_ = true;
                localAnswerPending_ = false;
                localOutgoingPending_ = false;
                callStateUpdatedMs_ = lastProgressMs_;

                emitStatus(
                    out,
                    STAGE_READY,
                    "HFP call event connected_sco_rx setupAgeMs=" + std::to_string(setupAgeMs)
                );
                emitStatus(out, STAGE_READY, "HFP call state active call=1 setup=0");
                emitStatus(out, STAGE_READY, "HFP call indicators call=1 setup=0");
            }
        }
    }

    return out;
}


std::vector<NativeEvent> HfpStackEngine::forceScoReconnect(const std::string& reason) {
    std::vector<NativeEvent> out;

    const std::string reconnectReason = reason.empty() ? "manual" : reason;
    const bool callAudioWanted = callActive_ || callSetupActive_;
    const bool slcReadyForSco =
        aclHandle_ != 0 &&
        rfcommRemoteCid_ != 0 &&
        rfcommDlciEstablished_ &&
        slcPhase_ >= 6 &&
        stage_ >= STAGE_RFCOMM_CONNECTED &&
        stage_ <= STAGE_READY;

    if (!callAudioWanted) {
        emitStatus(out, stage_, "skip force SCO reconnect: call audio not wanted reason=" + reconnectReason);
        return out;
    }

    if (!slcReadyForSco) {
        emitStatus(out, stage_, "skip force SCO reconnect: HFP SLC not ready reason=" + reconnectReason);
        return out;
    }

    if (callSetupActive_ && !callActive_ && !localOutgoingPending_) {
        localAnswerPending_ = true;
    }

    scoRetryCount_ = 0;
    scoRetryBackoffUntilMs_ = 0;
    scoPacketBytesHint_ = kScoPacketDefaultBytes;
    scoRxLinearBuffer_.clear();
    scoTxLinearBuffer_.clear();

    if (scoActive_ && scoHandle_ != 0) {
        const uint16_t staleScoHandle = scoHandle_;
        emitOutbound(
            out,
            EVENT_OUTBOUND_HCI,
            STAGE_SCO_ACTIVE,
            OPCODE_DISCONNECT,
            hciCommand(OPCODE_DISCONNECT, hciDisconnectPayload(scoHandle_)),
            "Force SCO reconnect disconnect reason=" + reconnectReason
        );

        scoActive_ = false;
        scoHandle_ = 0;
        scoRequested_ = false;
        scoPacketBytesHint_ = kScoPacketDefaultBytes;
        scoRxLinearBuffer_.clear();
        scoTxLinearBuffer_.clear();
        if (stage_ == STAGE_SCO_ACTIVE) {
            stage_ = STAGE_HFP_SLC;
        }

        emitStatus(
            out,
            STAGE_HFP_SLC,
            "force SCO reconnect: disconnect current SCO handle=" + std::to_string(staleScoHandle) +
                " reason=" + reconnectReason
        );
        return out;
    }

    scoActive_ = false;
    scoHandle_ = 0;
    scoRequested_ = false;

    emitStatus(
        out,
        STAGE_HFP_SLC,
        "force SCO reconnect: request new SCO setup reason=" + reconnectReason
    );

    auto reconnect = queueScoConnect();
    out.insert(out.end(), reconnect.begin(), reconnect.end());
    return out;
}


std::vector<NativeEvent> HfpStackEngine::injectScoAudio(const std::vector<uint8_t>& audioChunk) {
    std::vector<NativeEvent> out;
    if (!scoActive_ || scoHandle_ == 0 || audioChunk.empty()) {
        return out;
    }

    scoTxLinearBuffer_.insert(scoTxLinearBuffer_.end(), audioChunk.begin(), audioChunk.end());

    const size_t packetBytes = std::clamp(
        scoTransportPayloadLimit_ >= kScoPacketMinBytes
            ? std::min(scoPacketBytesHint_, scoTransportPayloadLimit_)
            : scoPacketBytesHint_,
        kScoPacketMinBytes,
        kScoPacketMaxBytes
    );

    while (scoTxLinearBuffer_.size() >= packetBytes) {
        std::vector<uint8_t> packet;
        packet.reserve(packetBytes + 4);
        packet.push_back(HCI_PACKET_SCO);
        packet.push_back(static_cast<uint8_t>(scoHandle_ & 0xFF));
        packet.push_back(static_cast<uint8_t>((scoHandle_ >> 8) & 0x0F));
        packet.push_back(static_cast<uint8_t>(packetBytes));
        packet.insert(
            packet.end(),
            scoTxLinearBuffer_.begin(),
            scoTxLinearBuffer_.begin() + static_cast<std::vector<uint8_t>::difference_type>(packetBytes)
        );

        bool queuedToNativeTransport = false;
        {
            std::lock_guard<std::mutex> lock(nativeScoTransportMutex_);
            if (nativeScoTransport_ != nullptr) {
                queuedToNativeTransport = nativeScoTransport_->queueOutboundScoPacket(packet);
            }
        }

        if (queuedToNativeTransport) {
            // 每 50 包（≈1 秒）才发一次状态事件：避免每包一次的 JNI 字符串开销
            // 把 Java 侧的下行投递节奏拖到 1x 以下，造成播放队列欠载（断续/破音）。
            scoTxQueuedPacketCount_++;
            if (scoTxQueuedPacketCount_ % 50 == 1) {
                emitStatus(
                    out,
                    STAGE_SCO_ACTIVE,
                    "native SCO TX audio chunk queued bytes=" + std::to_string(packetBytes)
                );
            }
        } else {
            if (nativeScoTransport_ != nullptr) {
                emitStatus(out, STAGE_SCO_ACTIVE, "native SCO TX enqueue failed, fallback to Java USB path");
            }

            emitOutbound(
                out,
                EVENT_OUTBOUND_HCI,
                STAGE_SCO_ACTIVE,
                0x3001,
                packet,
                "SCO TX audio chunk"
            );
        }

        scoTxLinearBuffer_.erase(
            scoTxLinearBuffer_.begin(),
            scoTxLinearBuffer_.begin() + static_cast<std::vector<uint8_t>::difference_type>(packetBytes)
        );
    }

    if (scoTxLinearBuffer_.size() > kScoLinearBufferLimit) {
        const size_t dropBytes = scoTxLinearBuffer_.size() - kScoLinearBufferLimit;
        scoTxLinearBuffer_.erase(
            scoTxLinearBuffer_.begin(),
            scoTxLinearBuffer_.begin() + static_cast<std::vector<uint8_t>::difference_type>(dropBytes)
        );
        emitStatus(out, STAGE_SCO_ACTIVE, "SCO TX buffer trimmed bytes=" + std::to_string(dropBytes));
    }

    return out;
}


std::vector<NativeEvent> HfpStackEngine::queueScoConnect() {
    std::vector<NativeEvent> out;
    if (aclHandle_ == 0 || scoRequested_) {
        return out;
    }

    const size_t profileIndex = scoProfileIndexForRetry(scoRetryCount_);
    const ScoConnectProfile& profile = kScoConnectProfiles[profileIndex];

    std::vector<uint8_t> params;
    params.push_back(static_cast<uint8_t>(aclHandle_ & 0xFF));
    params.push_back(static_cast<uint8_t>((aclHandle_ >> 8) & 0xFF));

    params.push_back(static_cast<uint8_t>(profile.txBandwidth & 0xFF));
    params.push_back(static_cast<uint8_t>((profile.txBandwidth >> 8) & 0xFF));
    params.push_back(static_cast<uint8_t>((profile.txBandwidth >> 16) & 0xFF));
    params.push_back(static_cast<uint8_t>((profile.txBandwidth >> 24) & 0xFF));

    params.push_back(static_cast<uint8_t>(profile.rxBandwidth & 0xFF));
    params.push_back(static_cast<uint8_t>((profile.rxBandwidth >> 8) & 0xFF));
    params.push_back(static_cast<uint8_t>((profile.rxBandwidth >> 16) & 0xFF));
    params.push_back(static_cast<uint8_t>((profile.rxBandwidth >> 24) & 0xFF));

    params.push_back(static_cast<uint8_t>(profile.maxLatency & 0xFF));
    params.push_back(static_cast<uint8_t>((profile.maxLatency >> 8) & 0xFF));

    params.push_back(static_cast<uint8_t>(profile.voiceSetting & 0xFF));
    params.push_back(static_cast<uint8_t>((profile.voiceSetting >> 8) & 0xFF));

    params.push_back(profile.retransmissionEffort);

    params.push_back(static_cast<uint8_t>(profile.packetType & 0xFF));
    params.push_back(static_cast<uint8_t>((profile.packetType >> 8) & 0xFF));

    emitOutbound(out, EVENT_OUTBOUND_HCI, STAGE_SCO_ACTIVE, OPCODE_SETUP_SYNC_CONNECTION,
                 hciCommand(OPCODE_SETUP_SYNC_CONNECTION, params),
                 "Setup Synchronous Connection profile=" + std::string(profile.tag));

    scoRequested_ = true;
    emitStatus(
        out,
        STAGE_SCO_ACTIVE,
        "request SCO audio link profile=" + std::string(profile.tag) +
            " mode=" + (kScoForceConservativeProfile ? std::string("forced_conservative") : std::string("adaptive")) +
            " idx=" + std::to_string(profileIndex) +
            " retry=" + std::to_string(scoRetryCount_) +
            " " + scoProfileSummary(profile)
    );
    return out;
}



}  // namespace hfp
