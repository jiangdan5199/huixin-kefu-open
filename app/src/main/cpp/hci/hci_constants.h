#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace hfp {

constexpr uint16_t PSM_SDP = 0x0001;
constexpr uint16_t PSM_RFCOMM = 0x0003;

constexpr uint16_t OPCODE_HCI_RESET = 0x0C03;
constexpr uint16_t OPCODE_SET_EVENT_MASK = 0x0C01;
constexpr uint16_t OPCODE_WRITE_LOCAL_NAME = 0x0C13;
constexpr uint16_t OPCODE_WRITE_EXTENDED_INQUIRY_RESPONSE = 0x0C52;
constexpr uint16_t OPCODE_WRITE_PAGE_TIMEOUT = 0x0C18;
constexpr uint16_t OPCODE_WRITE_INQUIRY_MODE = 0x0C45;
constexpr uint16_t OPCODE_WRITE_SIMPLE_PAIRING_MODE = 0x0C56;
constexpr uint16_t OPCODE_WRITE_CLASS_OF_DEVICE = 0x0C24;
constexpr uint16_t OPCODE_WRITE_SCAN_ENABLE = 0x0C1A;
constexpr uint16_t OPCODE_WRITE_SYNCHRONOUS_FLOW_CONTROL_ENABLE = 0x0C2F;
constexpr uint16_t OPCODE_WRITE_DEFAULT_ERRONEOUS_DATA_REPORTING = 0x0C5B;
constexpr uint16_t OPCODE_INQUIRY = 0x0401;
constexpr uint16_t OPCODE_INQUIRY_CANCEL = 0x0402;
constexpr uint16_t OPCODE_ACCEPT_CONNECTION_REQUEST = 0x0409;
constexpr uint16_t OPCODE_REJECT_CONNECTION_REQUEST = 0x040A;
constexpr uint16_t OPCODE_CREATE_CONNECTION = 0x0405;
constexpr uint16_t OPCODE_DISCONNECT = 0x0406;
constexpr uint16_t OPCODE_ACCEPT_SYNC_CONNECTION_REQUEST = 0x0429;
constexpr uint16_t OPCODE_REJECT_SYNC_CONNECTION_REQUEST = 0x042A;
constexpr uint16_t OPCODE_AUTHENTICATION_REQUESTED = 0x0411;
constexpr uint16_t OPCODE_SET_CONNECTION_ENCRYPTION = 0x0413;
constexpr uint16_t OPCODE_READ_REMOTE_SUPPORTED_FEATURES = 0x041B;
constexpr uint16_t OPCODE_READ_REMOTE_EXTENDED_FEATURES = 0x041C;
constexpr uint16_t OPCODE_LINK_KEY_REPLY = 0x040B;
constexpr uint16_t OPCODE_LINK_KEY_NEG_REPLY = 0x040C;
constexpr uint16_t OPCODE_PIN_CODE_REPLY = 0x040D;
constexpr uint16_t OPCODE_PIN_CODE_NEG_REPLY = 0x040E;
constexpr uint16_t OPCODE_DELETE_STORED_LINK_KEY = 0x0C12;
constexpr uint16_t OPCODE_IO_CAPABILITY_REPLY = 0x042B;
constexpr uint16_t OPCODE_USER_CONFIRM_REPLY = 0x042C;
constexpr uint16_t OPCODE_SETUP_SYNC_CONNECTION = 0x0428;
constexpr uint16_t OPCODE_REALTEK_READ_ROM_VERSION = 0xFC6D;
constexpr uint16_t OPCODE_REALTEK_DOWNLOAD = 0xFC20;

constexpr int REALTEK_VENDOR_ID = 0x0BDA;
constexpr size_t REALTEK_PATCH_CHUNK_SIZE = 252;

constexpr uint8_t HCI_PACKET_COMMAND = 0x01;
constexpr uint8_t HCI_PACKET_ACL = 0x02;
constexpr uint8_t HCI_PACKET_SCO = 0x03;
constexpr uint8_t HCI_PACKET_EVENT = 0x04;

constexpr size_t kScoPcmFrameBytes = 320;
constexpr size_t kScoPacketDefaultBytes = 60;
constexpr size_t kScoPacketMinBytes = 30;
constexpr size_t kScoPacketMaxBytes = 180;
constexpr size_t kScoLinearBufferLimit = 4096;
constexpr size_t kNativeScoPendingPacketLimit = 2048;
constexpr size_t kNativeScoPendingStatusLimit = 128;

constexpr const char* DEFAULT_LOCAL_NAME = "HuixinKefu";

constexpr uint8_t ACCEPT_ROLE_REMAIN_SLAVE = 0x01;
constexpr uint8_t RFCOMM_CTRL_SABM = 0x2F;
constexpr uint8_t RFCOMM_CTRL_UA = 0x63;
constexpr uint8_t RFCOMM_CTRL_DISC = 0x43;
constexpr uint8_t RFCOMM_CTRL_UIH = 0xEF;
constexpr uint8_t RFCOMM_CTRL_UIH_TX = 0xFF;
constexpr uint8_t RFCOMM_CTRL_SABM_TX = 0x3F;
constexpr uint8_t RFCOMM_CTRL_UA_TX = 0x73;
constexpr uint8_t RFCOMM_MCC_TYPE_PN = 0x20;
constexpr uint8_t RFCOMM_MCC_TYPE_MSC = 0x38;
constexpr uint16_t RFCOMM_DEFAULT_MTU = 127;
constexpr uint8_t RFCOMM_DEFAULT_MSC_SIGNALS = 0x8D;
constexpr const char* LINK_KEY_DB_FILE = "/data/user/0/com.huixin.outbound/files/dialer_link_keys.db";


}  // namespace hfp
