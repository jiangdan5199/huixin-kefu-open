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

std::vector<NativeEvent> HfpStackEngine::handleHciCommandComplete(const std::vector<uint8_t>& bytes) {
    std::vector<NativeEvent> out;
    const uint16_t opcode = static_cast<uint16_t>(bytes[4] | (bytes[5] << 8));
    const uint8_t status = bytes[6];

    if (stage_ == STAGE_STACK_INIT) {
        if (handleHciCommandCompleteInit(out, bytes, opcode, status)) {
            return out;
        }
    }

    if (opcode == OPCODE_INQUIRY) {
        // 部分固件用 Command Complete 而非 Command Status 回应 Inquiry；记录状态便于定位
        // 「扫描命令被拒 → 列表永远为空」这类问题。
        emitStatus(
            out,
            STAGE_INQUIRY,
            "inquiry command complete status=0x" + std::to_string(status) +
                "(" + hciStatusReason(status) + ")",
            status
        );
        return out;
    }

    if (opcode == OPCODE_INQUIRY_CANCEL) {
        handleHciCommandCompleteInquiryCancel(out, status);
        return out;
    }

    if (opcode == OPCODE_CREATE_CONNECTION && status != 0x00) {
        handleHciCommandCompleteCreateConnection(out, status);
        return out;
    }

    if (opcode == OPCODE_DELETE_STORED_LINK_KEY) {
        handleHciCommandCompleteDeleteStoredLinkKey(out, status);
        return out;
    }
    return out;
}


bool HfpStackEngine::handleHciCommandCompleteInit(
    std::vector<NativeEvent>& out,
    const std::vector<uint8_t>& bytes,
    uint16_t opcode,
    uint8_t status
) {
    if (realtekPatchInProgress_) {
        if (status != 0x00) {
            emitStatus(out, STAGE_STACK_INIT, "Realtek patch cmd failed opcode=" + std::to_string(opcode) + ", fallback to generic init");
            realtekPatchInProgress_ = false;
            stageEnterMs_ = 0;
            auto genericInit = queueStandardInitCommands();
            out.insert(out.end(), genericInit.begin(), genericInit.end());
            return true;
        }

        if (opcode == OPCODE_REALTEK_READ_ROM_VERSION) {
            if (bytes.size() < 9) {
                emitStatus(out, STAGE_STACK_INIT, "Realtek ROM version response is too short, fallback to generic init");
                realtekPatchInProgress_ = false;
                stageEnterMs_ = 0;
                auto genericInit = queueStandardInitCommands();
                out.insert(out.end(), genericInit.begin(), genericInit.end());
                return true;
            }

            realtekRomVersion_ = static_cast<uint16_t>(bytes[7] | (bytes[8] << 8));
            realtekPatchImage_ = buildRealtekPatchImage(realtekRomVersion_);
            if (realtekPatchImage_.empty()) {
                emitStatus(out, STAGE_STACK_INIT, "Realtek patch image unavailable for rom=" + std::to_string(realtekRomVersion_) + ", continue generic init");
                realtekPatchInProgress_ = false;
                stageEnterMs_ = 0;
                auto genericInit = queueStandardInitCommands();
                out.insert(out.end(), genericInit.begin(), genericInit.end());
                return true;
            }

            std::ostringstream oss;
            oss << "Realtek ROM version=" << realtekRomVersion_
                << " patchBytes=" << realtekPatchImage_.size();
            emitStatus(out, STAGE_STACK_INIT, oss.str());

            realtekPatchCursor_ = 0;
            auto chunk = queueRealtekPatchChunk();
            out.insert(out.end(), chunk.begin(), chunk.end());
            return true;
        }

        if (opcode == OPCODE_REALTEK_DOWNLOAD) {
            if (realtekPatchCursor_ < realtekPatchImage_.size()) {
                auto chunk = queueRealtekPatchChunk();
                out.insert(out.end(), chunk.begin(), chunk.end());
                return true;
            }

            realtekPatchInProgress_ = false;
            realtekPatchComplete_ = true;
            stageEnterMs_ = 0;
            emitStatus(out, STAGE_STACK_INIT, "Realtek patch download complete, continue HCI init");

            auto genericInit = queueStandardInitCommands();
            out.insert(out.end(), genericInit.begin(), genericInit.end());
            return true;
        }
    }

    const bool optionalInitCmd =
        opcode == OPCODE_WRITE_PAGE_TIMEOUT ||
        opcode == OPCODE_WRITE_INQUIRY_MODE ||
        opcode == OPCODE_WRITE_SIMPLE_PAIRING_MODE ||
        opcode == OPCODE_WRITE_LOCAL_NAME ||
        opcode == OPCODE_WRITE_EXTENDED_INQUIRY_RESPONSE ||
        opcode == OPCODE_WRITE_SYNCHRONOUS_FLOW_CONTROL_ENABLE ||
        opcode == OPCODE_WRITE_DEFAULT_ERRONEOUS_DATA_REPORTING;
    if (isInitOpcode(opcode) && (!initCommandPending_ || opcode != initWaitingOpcode_)) {
        emitStatus(
            out,
            STAGE_STACK_INIT,
            "ignore stale HCI init response opcode=" + std::to_string(opcode) +
                " status=" + std::to_string(status)
        );
        return true;
    }
    if (status != 0x00) {
        if (opcode == OPCODE_SET_EVENT_MASK && !eventMaskFallbackTried_ && initCommandCursor_ > 0) {
            eventMaskFallbackTried_ = true;
            initCommandCursor_--;
            initCommandPending_ = false;
            initWaitingOpcode_ = 0;
            emitStatus(
                out,
                STAGE_STACK_INIT,
                "HCI Set Event Mask failed status=" + std::to_string(status) +
                    ", retry BR/EDR fallback mask"
            );
            queueNextInitCommand(out);
            return false;
        }
        emitStatus(
            out,
            STAGE_STACK_INIT,
            std::string(optionalInitCmd ? "optional " : "") + "HCI init cmd failed opcode=" +
                std::to_string(opcode) + " status=" + std::to_string(status) + ", continue"
        );
    }

    switch (opcode) {
        case OPCODE_HCI_RESET:
            initCompletionMask_ |= 0x01;
            break;
        case OPCODE_SET_EVENT_MASK:
            initCompletionMask_ |= 0x02;
            break;
        case OPCODE_WRITE_PAGE_TIMEOUT:
            initCompletionMask_ |= 0x04;
            break;
        case OPCODE_WRITE_INQUIRY_MODE:
            initCompletionMask_ |= 0x08;
            break;
        case OPCODE_WRITE_SIMPLE_PAIRING_MODE:
            initCompletionMask_ |= 0x10;
            break;
        case OPCODE_WRITE_CLASS_OF_DEVICE:
            initCompletionMask_ |= 0x20;
            break;
        case OPCODE_WRITE_LOCAL_NAME:
            initCompletionMask_ |= 0x40;
            break;
        case OPCODE_WRITE_EXTENDED_INQUIRY_RESPONSE:
            initCompletionMask_ |= 0x400;
            break;
        case OPCODE_WRITE_SCAN_ENABLE:
            initCompletionMask_ |= 0x80;
            break;
        case OPCODE_WRITE_SYNCHRONOUS_FLOW_CONTROL_ENABLE:
            initCompletionMask_ |= 0x100;
            break;
        case OPCODE_WRITE_DEFAULT_ERRONEOUS_DATA_REPORTING:
            initCompletionMask_ |= 0x200;
            break;
        default:
            break;
    }

    if (isInitOpcode(opcode) && initCommandPending_ && opcode == initWaitingOpcode_) {
        initCommandPending_ = false;
        initWaitingOpcode_ = 0;
        queueNextInitCommand(out);
    }

    return false;
}


void HfpStackEngine::handleHciCommandCompleteInquiryCancel(std::vector<NativeEvent>& out, uint8_t status) {
    if (status == 0x00) {
        emitStatus(out, STAGE_INQUIRY, "inquiry canceled");
    } else {
        emitStatus(
            out,
            STAGE_INQUIRY,
            "inquiry cancel returned status=" + std::to_string(status) + ", continue connect flow",
            status
        );
    }

    discoverStarted_ = false;
    inquiryCancelPending_ = false;

    if (inquiryRestartPending_ && discoveryWanted_ && !hasTargetAddress_) {
        inquiryRestartPending_ = false;
        auto restarted = startDiscovery();
        out.insert(out.end(), restarted.begin(), restarted.end());
        return;
    }
    inquiryRestartPending_ = false;

    if (connectRequestPending_ && hasTargetAddress_) {
        auto acl = queueCreateAclConnection();
        out.insert(out.end(), acl.begin(), acl.end());
    }
}


void HfpStackEngine::handleHciCommandCompleteCreateConnection(std::vector<NativeEvent>& out, uint8_t status) {
    if (status == 0x0B || status == 0x0C) {
        aclConnectRetryCount_ = 0;
        stage_ = STAGE_USB_READY;
        emitStatus(
            out,
            STAGE_USB_READY,
            status == 0x0B
                ? "create connection command rejected with already-exists, wait incoming/upper-layer reconnect"
                : "create connection command rejected with transient busy(0x0C), wait incoming/upper-layer reconnect",
            status
        );
        return;
    }

    stage_ = STAGE_ERROR;
    emitStatus(
        out,
        STAGE_ERROR,
        "create connection command rejected status=" + std::to_string(status),
        status
    );
}


void HfpStackEngine::handleHciCommandCompleteDeleteStoredLinkKey(std::vector<NativeEvent>& out, uint8_t status) {
    if (status == 0x00) {
        emitStatus(out, STAGE_PAIRING, "delete stored link key accepted");
    } else {
        emitStatus(
            out,
            STAGE_PAIRING,
            "delete stored link key failed status=" + std::to_string(status),
            status
        );
    }
}

}  // namespace hfp
