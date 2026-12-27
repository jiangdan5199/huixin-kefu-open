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

std::vector<NativeEvent> HfpStackEngine::queueStackInit() {
    std::vector<NativeEvent> out;
    stage_ = STAGE_STACK_INIT;
    stackInitialized_ = true;
    discoverStarted_ = false;
    discoveryWanted_ = false;
    inquiryRestartPending_ = false;
    inquiryMode_ = 0x02;
    eventMaskFallbackTried_ = false;
    scoRequested_ = false;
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
    initSequenceComplete_ = false;
    initCompletionMask_ = 0;
    initCommandOrder_.clear();
    initCommandCursor_ = 0;
    initWaitingOpcode_ = 0;
    initCommandPending_ = false;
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
    rfcommPnNegotiated_ = false;
    rfcommMscSent_ = false;
    rfcommMscExchanged_ = false;
    rfcommReconnectPending_ = false;
    rfcommAclRefreshPending_ = false;
    rfcommTimeoutRecoveryCount_ = 0;
    rfcommDisconnReopenCount_ = 0;
    rfcommDeferredReopenPending_ = false;
    lastRfcommConnectAttemptMs_ = 0;
    stageEnterMs_ = 0;

    emitStatus(out, STAGE_STACK_INIT, "init btstack/hci/l2cap/rfcomm/hfp context");

    if (isRealtekAdapter_) {
        if (!realtekFirmwareReady_) {
            emitStatus(
                out,
                STAGE_STACK_INIT,
                "Realtek adapter detected but firmware not loaded, continue generic init"
            );
        } else {
            realtekPatchInProgress_ = true;
            realtekPatchComplete_ = false;
            realtekPatchCursor_ = 0;
            realtekPatchImage_.clear();

            emitStatus(out, STAGE_STACK_INIT, "Realtek adapter detected, start firmware download flow");
            auto rt = queueRealtekPatchStart();
            out.insert(out.end(), rt.begin(), rt.end());
            return out;
        }
    }

    auto genericInit = queueStandardInitCommands();
    out.insert(out.end(), genericInit.begin(), genericInit.end());
    return out;
}


std::vector<NativeEvent> HfpStackEngine::queueStandardInitCommands() {
    std::vector<NativeEvent> out;

    initCommandOrder_ = {
        OPCODE_HCI_RESET,
        OPCODE_SET_EVENT_MASK,
        OPCODE_WRITE_SIMPLE_PAIRING_MODE,
        OPCODE_WRITE_PAGE_TIMEOUT,
        OPCODE_WRITE_INQUIRY_MODE,
        OPCODE_WRITE_CLASS_OF_DEVICE,
        OPCODE_WRITE_LOCAL_NAME,
        OPCODE_WRITE_EXTENDED_INQUIRY_RESPONSE,
        OPCODE_WRITE_SCAN_ENABLE,
        OPCODE_WRITE_SYNCHRONOUS_FLOW_CONTROL_ENABLE,
        OPCODE_WRITE_DEFAULT_ERRONEOUS_DATA_REPORTING,
    };
    initCommandCursor_ = 0;
    initWaitingOpcode_ = 0;
    initCommandPending_ = false;

    queueNextInitCommand(out);

    return out;
}


void HfpStackEngine::queueNextInitCommand(std::vector<NativeEvent>& out) {
    if (initCommandPending_) {
        return;
    }

    if (initCommandCursor_ >= initCommandOrder_.size()) {
        if (!initSequenceComplete_) {
            initSequenceComplete_ = true;
            stage_ = STAGE_USB_READY;
            emitStatus(out, STAGE_STACK_INIT, "HFP init command sequence complete");
            emitStatus(out, STAGE_USB_READY, "discoverable/passive mode enabled");

            if (connectRequestPending_ && hasTargetAddress_) {
                emitStatus(out, STAGE_USB_READY, "target configured, start active ACL connection");
                auto acl = queueCreateAclConnection();
                out.insert(out.end(), acl.begin(), acl.end());
            }
        }
        return;
    }

    const uint16_t opcode = initCommandOrder_[initCommandCursor_++];
    std::vector<uint8_t> params;
    std::string message;

    switch (opcode) {
        case OPCODE_HCI_RESET:
            params = {};
            message = "HCI Reset";
            break;
        case OPCODE_SET_EVENT_MASK:
            params = eventMaskFallbackTried_
                    ? std::vector<uint8_t>{0xFF, 0xFF, 0xFB, 0xFF, 0x07, 0xF8, 0xBF, 0x00}
                    : std::vector<uint8_t>{0xFF, 0xFF, 0xFB, 0xFF, 0x07, 0xF8, 0xBF, 0x3D};
            message = eventMaskFallbackTried_ ? "Set Event Mask (BR/EDR fallback)" : "Set Event Mask";
            break;
        case OPCODE_WRITE_PAGE_TIMEOUT:
            params = {0x00, 0x60};
            message = "Write Page Timeout";
            break;
        case OPCODE_WRITE_INQUIRY_MODE:
            params = {inquiryMode_};
            message = "Write Inquiry Mode (" + std::to_string(inquiryMode_) + ")";
            break;
        case OPCODE_WRITE_SIMPLE_PAIRING_MODE:
            params = {0x01};
            message = "Enable Secure Simple Pairing";
            break;
        case OPCODE_WRITE_CLASS_OF_DEVICE:
            params = {0x08, 0x04, 0x20};
            message = "Set Class of Device (hands-free audio profile)";
            break;
        case OPCODE_WRITE_LOCAL_NAME:
            params = hciWriteLocalNamePayload(localName_);
            message = "Set Local Name (" + localName_ + ")";
            break;
        case OPCODE_WRITE_EXTENDED_INQUIRY_RESPONSE:
            params = hciWriteExtendedInquiryResponsePayload(localName_);
            message = "Write Extended Inquiry Response (" + localName_ + ")";
            break;
        case OPCODE_WRITE_SCAN_ENABLE:
            params = {0x03};
            message = "Enable Inquiry/Page Scan (discoverable/connectable)";
            break;
        case OPCODE_WRITE_SYNCHRONOUS_FLOW_CONTROL_ENABLE:
            params = {0x00};
            message = "Disable Synchronous Flow Control";
            break;
        case OPCODE_WRITE_DEFAULT_ERRONEOUS_DATA_REPORTING:
            params = {0x01};
            message = "Enable Default Erroneous Data Reporting";
            break;
        default:
            return;
    }

    emitOutbound(out, EVENT_OUTBOUND_HCI, STAGE_STACK_INIT, opcode, hciCommand(opcode, params), message);
    initWaitingOpcode_ = opcode;
    initCommandPending_ = true;
}



}  // namespace hfp
