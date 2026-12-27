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

HfpStackEngine::HfpStackEngine()
    : stage_(STAGE_IDLE),
      transportFd_(-1),
      vendorId_(0),
      productId_(0),
      nativeScoOverflowReported_(false),
      stackInitialized_(false),
      discoverStarted_(false),
      discoveryWanted_(false),
      inquiryFoundCount_(0),
      inquiryAttemptMs_(0),
      scoRequested_(false),
            scoActive_(false),
            scoHandle_(0),
            scoRetryCount_(0),
            scoRetryBackoffUntilMs_(0),
            scoPacketBytesHint_(kScoPacketDefaultBytes),
        scoTransportPayloadLimit_(0),
            scoTxQueuedPacketCount_(0),
            callActive_(false),
            callSetupActive_(false),
            callStateUpdatedMs_(0),
                        lastClccPollAtMs_(0),
                callIndicatorIndex_(2),
                callSetupIndicatorIndex_(3),
                callIndicatorValue_(0),
                callSetupIndicatorValue_(0),
                localOutgoingPending_(false),
                localHangupPending_(false),
                localAnswerPending_(false),
                callEverConnected_(false),
                scoReason19VerifyPending_(false),
                scoReason19ClccSent_(false),
                scoReason19VerifySinceMs_(0),
    connectRequestPending_(false),
    inquiryCancelPending_(false),
    initSequenceComplete_(false),
    initCompletionMask_(0),
    isRealtekAdapter_(false),
    realtekFirmwareReady_(false),
    realtekPatchInProgress_(false),
    realtekPatchComplete_(false),
    realtekRomVersion_(0),
    realtekPatchCursor_(0),
      aclHandle_(0),
      sdpLocalCid_(0x0040),
      sdpRemoteCid_(0),
      rfcommLocalCid_(0x0041),
      rfcommRemoteCid_(0),
      rfcommChannel_(2),
      l2capIdentifier_(1),
      slcPhase_(0),
      slcCmdSentMs_(0),
      slcCmdRetryCount_(0),
    initCommandCursor_(0),
    initWaitingOpcode_(0),
    initCommandPending_(false),
    aclConnectRetryCount_(0),
        authCommandPending_(false),
        authComplete_(false),
        encryptionCommandPending_(false),
        encryptionComplete_(false),
        remoteFeatureFlowPending_(false),
        remoteExtLastPage_(0),
        remoteExtMaxPage_(0),
        sdpConnectRequested_(false),
        sdpConfigReqHandled_(false),
        sdpConfigRspOk_(false),
        sdpSearchSent_(false),
        sdpSearchRetryCount_(0),
        rfcommConfigReqHandled_(false),
        rfcommConfigRspOk_(false),
                rfcommSabmSent_(false),
            rfcommSabmRetryCount_(0),
                rfcommMuxEstablished_(false),
                rfcommDlciEstablished_(false),
            rfcommPnNegotiated_(false),
            rfcommMscSent_(false),
            rfcommMscExchanged_(false),
            rfcommReconnectPending_(false),
            rfcommAclRefreshPending_(false),
            rfcommTimeoutRecoveryCount_(0),
            rfcommConnectPendingAfterAuth_(false),
            lastTickNowMs_(0),
            lastRfcommConnectAttemptMs_(0),
            rfcommDisconnReopenCount_(0),
            rfcommDeferredReopenPending_(false),
      lastProgressMs_(0),
      stageEnterMs_(0),
      hasTargetAddress_(false),
        pinCode_("0000"),
        localName_(DEFAULT_LOCAL_NAME),
    aclReassemblyActive_(false),
    aclReassemblyCid_(0),
        aclReassemblyExpectedLen_(0) {
    targetAddressLe_.fill(0);
    activeAddressLe_.fill(0);
        loadPersistedLinkKeys(linkKeyDb_);
}

HfpStackEngine::~HfpStackEngine() {
    onUsbTransportDisconnected();
}


void HfpStackEngine::setScoTransportPayloadLimit(size_t payloadBytes) {
    if (payloadBytes == 0) {
        scoTransportPayloadLimit_ = 0;
        return;
    }

    size_t normalized = std::clamp(payloadBytes, kScoPacketMinBytes, kScoPacketMaxBytes);
    if ((normalized & 0x01u) != 0u) {
        normalized -= 1;
    }

    if (normalized < kScoPacketMinBytes) {
        scoTransportPayloadLimit_ = 0;
        return;
    }

    scoTransportPayloadLimit_ = normalized;
}


std::vector<NativeEvent> HfpStackEngine::onUsbTransportReady(int fileDescriptor, int vendorId, int productId) {
    std::unique_ptr<UsbScoIsoTransport> nativeScoTransport;
    {
        std::lock_guard<std::mutex> lock(nativeScoTransportMutex_);
        nativeScoTransport = std::move(nativeScoTransport_);
        pendingNativeScoPackets_.clear();
        pendingNativeScoStatuses_.clear();
    }
    if (nativeScoTransport) {
        nativeScoTransport->stop();
    }

    transportFd_ = fileDescriptor;
    vendorId_ = vendorId;
    productId_ = productId;
    nativeScoOverflowReported_ = false;

    aclHandle_ = 0;
    sdpRemoteCid_ = 0;
    rfcommRemoteCid_ = 0;
    rfcommChannel_ = 2;
    l2capIdentifier_ = 1;
    slcPhase_ = 0;
    discoverStarted_ = false;
    discoveryWanted_ = false;
    inquiryFoundCount_ = 0;
    inquiryAttemptMs_ = 0;
    scoActive_ = false;
    scoHandle_ = 0;
    scoRetryCount_ = 0;
    scoRetryBackoffUntilMs_ = 0;
    scoPacketBytesHint_ = kScoPacketDefaultBytes;
    scoRxLinearBuffer_.clear();
    scoTxLinearBuffer_.clear();
    asciiControlBuffer_.clear();
    callActive_ = false;
    callSetupActive_ = false;
    callStateUpdatedMs_ = 0;
    lastClccPollAtMs_ = 0;
    callIndicatorIndex_ = 2;
    callSetupIndicatorIndex_ = 3;
    callIndicatorValue_ = 0;
    callSetupIndicatorValue_ = 0;
    localOutgoingPending_ = false;
    localHangupPending_ = false;
    localAnswerPending_ = false;
    callEverConnected_ = false;
    connectRequestPending_ = false;
    inquiryCancelPending_ = false;
    initSequenceComplete_ = false;
    initCompletionMask_ = 0;
    aclConnectRetryCount_ = 0;
    authCommandPending_ = false;
    authComplete_ = false;
    encryptionCommandPending_ = false;
    encryptionComplete_ = false;
    aclReassemblyActive_ = false;
    aclReassemblyCid_ = 0;
    aclReassemblyExpectedLen_ = 0;
    aclReassemblyPayload_.clear();
    remoteFeatureFlowPending_ = false;
    remoteExtLastPage_ = 0;
    remoteExtMaxPage_ = 0;
    sdpConnectRequested_ = false;
    sdpConfigReqHandled_ = false;
    sdpConfigRspOk_ = false;
    sdpSearchSent_ = false;
    sdpSearchRetryCount_ = 0;
    rfcommConfigReqHandled_ = false;
    rfcommConfigRspOk_ = false;
    rfcommSabmSent_ = false;
    rfcommSabmRetryCount_ = 0;
    rfcommMuxEstablished_ = false;
    rfcommDlciEstablished_ = false;
    slcPhase_ = 0;
    slcCmdSentMs_ = 0;
    slcCmdRetryCount_ = 0;
    rfcommPnNegotiated_ = false;
    rfcommMscSent_ = false;
    rfcommMscExchanged_ = false;
    rfcommReconnectPending_ = false;
    rfcommAclRefreshPending_ = false;
    rfcommTimeoutRecoveryCount_ = 0;
    rfcommConnectPendingAfterAuth_ = false;
    lastTickNowMs_ = 0;
    lastRfcommConnectAttemptMs_ = 0;
    rfcommDisconnReopenCount_ = 0;
    rfcommDeferredReopenPending_ = false;
    isRealtekAdapter_ = vendorId_ == REALTEK_VENDOR_ID;
    realtekPatchInProgress_ = false;
    realtekPatchComplete_ = false;
    realtekRomVersion_ = 0;
    realtekPatchCursor_ = 0;
    realtekPatchImage_.clear();
    lastProgressMs_ = 0;
    hasTargetAddress_ = false;
    targetMac_.clear();
    targetAddressLe_.fill(0);
    activeAddressLe_.fill(0);

    stage_ = STAGE_USB_READY;
    stageEnterMs_ = 0;

    std::vector<NativeEvent> out;
    std::ostringstream oss;
    oss << "USB transport ready fd=" << fileDescriptor
        << " vid=0x" << std::hex << std::uppercase << vendorId
        << " pid=0x" << productId;
    emitStatus(out, STAGE_USB_READY, oss.str());

    auto init = queueStackInit();
    out.insert(out.end(), init.begin(), init.end());
    return out;
}


std::vector<NativeEvent> HfpStackEngine::feedIncoming(const std::vector<uint8_t>& bytes, int64_t nowMs) {
    std::vector<NativeEvent> out;
    if (bytes.empty()) {
        return out;
    }

    lastProgressMs_ = nowMs;

    const uint8_t packetType = bytes[0];
    if (packetType == HCI_PACKET_EVENT) {
        auto part = handleHciEvent(bytes);
        out.insert(out.end(), part.begin(), part.end());
        return out;
    }

    if (packetType == HCI_PACKET_ACL) {
        auto part = handleAclPacket(bytes);
        out.insert(out.end(), part.begin(), part.end());
        return out;
    }

    if (packetType == HCI_PACKET_SCO) {
        auto part = handleScoPacket(bytes);
        out.insert(out.end(), part.begin(), part.end());
        return out;
    }

    // Some USB HCI adapters deliver raw event/ACL payload without H4 packet type byte.
    if (looksLikeRawHciEvent(bytes)) {
        std::vector<uint8_t> framed;
        framed.reserve(bytes.size() + 1);
        framed.push_back(HCI_PACKET_EVENT);
        framed.insert(framed.end(), bytes.begin(), bytes.end());
        auto part = handleHciEvent(framed);
        out.insert(out.end(), part.begin(), part.end());
        return out;
    }

    if (looksLikeRawAclPacket(bytes)) {
        std::vector<uint8_t> framed;
        framed.reserve(bytes.size() + 1);
        framed.push_back(HCI_PACKET_ACL);
        framed.insert(framed.end(), bytes.begin(), bytes.end());
        auto part = handleAclPacket(framed);
        out.insert(out.end(), part.begin(), part.end());
        return out;
    }

    auto asciiPart = handleAsciiControl(bytes);
    out.insert(out.end(), asciiPart.begin(), asciiPart.end());
    return out;
}

void HfpStackEngine::onUsbTransportDisconnected() {
    std::unique_ptr<UsbScoIsoTransport> transport;
    {
        std::lock_guard<std::mutex> lock(nativeScoTransportMutex_);
        transport = std::move(nativeScoTransport_);
        pendingNativeScoPackets_.clear();
        pendingNativeScoStatuses_.clear();
    }
    if (transport) {
        transport->stop();
    }
    transportFd_ = -1;
    stackInitialized_ = false;
    initSequenceComplete_ = false;
    initCommandPending_ = false;
    discoverStarted_ = false;
    discoveryWanted_ = false;
    inquiryRestartPending_ = false;
    connectRequestPending_ = false;
    aclConnectRetryCount_ = 0;
    aclHandle_ = 0;
    slcPhase_ = 0;
    rfcommRemoteCid_ = 0;
    rfcommDlciEstablished_ = false;
    scoRequested_ = false;
    scoActive_ = false;
    scoHandle_ = 0;
    callActive_ = false;
    callSetupActive_ = false;
    callIndicatorValue_ = 0;
    callSetupIndicatorValue_ = 0;
    callEverConnected_ = false;
    localOutgoingPending_ = false;
    localHangupPending_ = false;
    localAnswerPending_ = false;
    scoReason19VerifyPending_ = false;
    scoReason19ClccSent_ = false;
    scoReason19VerifySinceMs_ = 0;
    stage_ = STAGE_IDLE;
}

}  // namespace hfp
