#pragma once

// UsbScoIsoTransport::Impl 的内部声明：生命周期/线程与报文组帧拆到两个编译单元，
// 实现细节保持不变。
#include "usb_sco_iso_transport.h"

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <condition_variable>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <unistd.h>
#include <atomic>

namespace hfp {

namespace usb_sco_detail {

constexpr uint8_t HCI_PACKET_SCO = 0x03;
constexpr int kMaxInFlightOutboundUrbs = 4;
constexpr int kInboundSubmitCount = 4;
constexpr size_t kRxBufferLimit = 8192;
constexpr size_t kMaxOutboundQueuePackets = 64;
constexpr size_t kMaxScoHciPayloadBytes = 240;

inline int ceilDiv(int value, int divisor) {
    return (value + divisor - 1) / divisor;
}

}  // namespace usb_sco_detail

class UsbScoIsoTransport::Impl {
public:
    Impl(
        const UsbScoTransportConfig& config,
        PacketCallback packetCallback,
        StatusCallback statusCallback
    );

    ~Impl();

    bool start();
    void stop();
    bool queueOutboundScoPacket(const std::vector<uint8_t>& h4Packet);

private:
    struct OwnedUrb {
        usbdevfs_urb* urb = nullptr;
        std::vector<uint8_t> buffer;
        bool inbound = false;
        int packetCount = 0;

        OwnedUrb(bool inboundValue, int packetCountValue, int bufferBytes);
        ~OwnedUrb();
    };

    void runLoop();

    void drainInflightUrbs(
        std::unordered_map<usbdevfs_urb*, std::unique_ptr<OwnedUrb>>& inflight
    );

    bool submitInboundUrb(
        std::unordered_map<usbdevfs_urb*, std::unique_ptr<OwnedUrb>>& inflight
    );

    void submitQueuedOutboundUrbs(
        std::unordered_map<usbdevfs_urb*, std::unique_ptr<OwnedUrb>>& inflight
    );

    bool submitOwnedUrb(
        std::unique_ptr<OwnedUrb> owned,
        std::unordered_map<usbdevfs_urb*, std::unique_ptr<OwnedUrb>>& inflight
    );

    void prepareIsoUrb(OwnedUrb& owned, uint8_t endpointAddress, int packetSize) const;

    void handleCompleted(
        usbdevfs_urb* completed,
        std::unordered_map<usbdevfs_urb*, std::unique_ptr<OwnedUrb>>& inflight
    );

    void handleInboundCompletion(OwnedUrb& owned);
    void emitCompletedScoPackets();

    int countOutboundInflight(
        const std::unordered_map<usbdevfs_urb*, std::unique_ptr<OwnedUrb>>& inflight
    ) const;

    void emitStatus(const std::string& message) const;

    UsbScoTransportConfig config_;
    PacketCallback packetCallback_;
    StatusCallback statusCallback_;
    int fd_ = -1;
    int lastSubmitErrno_ = 0;
    int inboundEmptyUrbs_ = 0;
    int inboundLastFrameErr_ = 0;
    std::atomic<bool> running_{false};
    std::thread worker_;
    mutable std::mutex queueMutex_;
    std::condition_variable cv_;
    std::deque<std::vector<uint8_t>> outboundQueue_;
    std::vector<uint8_t> rxReassembly_;
};

}  // namespace hfp
