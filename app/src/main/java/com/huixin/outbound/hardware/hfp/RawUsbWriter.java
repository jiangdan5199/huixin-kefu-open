package com.huixin.outbound.hardware.hfp;

import static com.huixin.outbound.hardware.hfp.RawUsbConstants.TAG;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;

import android.os.Process;

import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * HCI 出站写路径：单线程写执行器 + 待写计数背压，以及控制 / 批量 / 等时三条写入实现。
 */
final class RawUsbWriter {

    private static final int MAX_PENDING_WRITES = 1024;

    private final RawUsbTransport transport;
    private final AtomicInteger pendingWrites = new AtomicInteger();
    private final ExecutorService writeExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(() -> {
            AppExecutors.boostThreadPriority(Process.THREAD_PRIORITY_AUDIO, Thread.MAX_PRIORITY);
            runnable.run();
        }, "hx-usb-writer");
        thread.setPriority(Thread.MAX_PRIORITY);
        return thread;
    });

    // 以下状态只在单线程写执行器上读写。
    private int consecutiveWriteFailures;
    private int scoIsoFailureStreak;
    private long scoIsoBypassUntilMs;
    private boolean scoUseBulkFallback;

    RawUsbWriter(RawUsbTransport transport) {
        this.transport = transport;
    }

    /** 提交出站 HCI 报文到单线程写执行器；背压满时丢弃。 */
    void submitHciPacket(byte[] hciPacket) {
        if (hciPacket == null || hciPacket.length == 0) {
            return;
        }
        if (transport.transportMode != TransportMode.RAW_USB) {
            Logger.w(TAG, "writeHciPacket ignored: transport not open");
            return;
        }
        final long expectedGeneration = transport.sessionGeneration.get();
        final UsbDeviceConnection expectedConnection = transport.currentConnection;
        if (expectedConnection == null) {
            Logger.w(TAG, "writeHciPacket ignored: connection null");
            return;
        }
        if (pendingWrites.incrementAndGet() > MAX_PENDING_WRITES) {
            pendingWrites.decrementAndGet();
            Logger.w(TAG, "drop outbound hci packet: writer backlog full");
            return;
        }
        final byte[] packet = hciPacket;
        try {
            writeExecutor.execute(() -> {
                try {
                    if (transport.transportMode != TransportMode.RAW_USB
                            || transport.sessionGeneration.get() != expectedGeneration
                            || transport.currentConnection != expectedConnection) {
                        return;
                    }
                    if (!writeRawUsb(packet)) {
                        Logger.d(TAG, "hci packet not delivered type=" + (packet[0] & 0xFF) + " size=" + packet.length);
                    }
                } catch (Throwable error) {
                    Logger.e(TAG, "write hci packet failed", error);
                } finally {
                    pendingWrites.decrementAndGet();
                }
            });
        } catch (Throwable error) {
            pendingWrites.decrementAndGet();
            Logger.e(TAG, "submit hci packet failed", error);
        }
    }

    /** 复位连接与 SCO 写状态。 */
    void resetScoWriteState() {
        scoIsoFailureStreak = 0;
        scoIsoBypassUntilMs = 0L;
        scoUseBulkFallback = false;
        consecutiveWriteFailures = 0;
    }

    /** 仅复位 SCO 等时失败计数与旁路时间窗。 */
    void clearScoIsoFailureState() {
        scoIsoFailureStreak = 0;
        scoIsoBypassUntilMs = 0L;
    }

    // ---------------- 写路径 ----------------

    private boolean writeRawUsb(byte[] data) {
        UsbDeviceConnection connection = transport.currentConnection;
        UsbEndpoint aclOutEndpoint = transport.rawOutEndpoint;
        if (connection == null || aclOutEndpoint == null) {
            return false;
        }
        UsbEndpoint scoOutEndpoint = transport.rawScoOutEndpoint;
        UsbInterface commandInterface = transport.rawCommandInterface;
        RawUsbProtocol protocol = transport.rawProtocol;
        boolean keepHeaderForBulkFallback = false;
        if (data.length == 0) {
            return true;
        }

        // 标准 USB-HCI 的命令包走 EP0 控制请求。
        if (protocol == RawUsbProtocol.USB_HCI && data[0] == 0x01 && commandInterface != null && data.length > 1) {
            byte[] cmdPayload = Arrays.copyOfRange(data, 1, data.length);
            int sent = sendHciCommandControl(connection, commandInterface, cmdPayload);
            if (sent == cmdPayload.length) {
                return true;
            }
            if (writeToEndpoint(connection, aclOutEndpoint, cmdPayload, 0, cmdPayload.length, 1200)) {
                Logger.w(TAG, "controlTransfer for HCI command failed sent=" + sent + " size=" + cmdPayload.length
                        + ", bulk fallback without H4 header succeeded");
                return true;
            }
            // 部分适配器暴露中断端点布局，但仍要求命令带 H4 头走批量端点。
            keepHeaderForBulkFallback = true;
            Logger.w(TAG, "controlTransfer for HCI command failed sent=" + sent + " size=" + cmdPayload.length
                    + ", retry bulk with H4 header");
        }

        if (protocol == RawUsbProtocol.USB_HCI && data[0] == 0x03 && data.length > 1) {
            // USB_HCI 的 SCO 必须留在等时端点上：走 ACL 批量兜底会让部分适配器直接掉链路重新枚举。
            long now = System.currentTimeMillis();
            if (scoUseBulkFallback) {
                if (writeScoViaBulkFallback(connection, aclOutEndpoint, data)) {
                    return true;
                }
                Logger.w(TAG, "SCO bulk fallback failed, trying isoc endpoint");
            }

            if (scoOutEndpoint != null && now >= scoIsoBypassUntilMs) {
                if (writeScoIsoHciPacket(connection, scoOutEndpoint, data, 120)) {
                    scoIsoFailureStreak = 0;
                    scoIsoBypassUntilMs = 0L;
                    return true;
                }
                scoIsoFailureStreak += 1;
                if (scoIsoFailureStreak >= 6) {
                    Integer switchedAlt = transport.recoverNextScoAlt("isoc_write_fail");
                    if (switchedAlt != null) {
                        UsbEndpoint endpoint = transport.rawScoOutEndpoint != null ? transport.rawScoOutEndpoint : scoOutEndpoint;
                        return writeScoIsoHciPacket(connection, endpoint, data, 120);
                    }
                    if (writeScoViaBulkFallback(connection, aclOutEndpoint, data)) {
                        scoIsoFailureStreak = 0;
                        scoIsoBypassUntilMs = 0L;
                        scoUseBulkFallback = true;
                        Logger.w(TAG, "SCO fallback to bulk endpoint succeeded (isoc unavailable)");
                        return true;
                    }
                    scoIsoBypassUntilMs = now + 3000L;
                    scoIsoFailureStreak = 0;
                    Logger.w(TAG, "SCO isoc unstable and bulk fallback failed, pause SCO tx for 3000ms");
                }
            }
            return false;
        }

        byte[] aclPayload;
        if (protocol == RawUsbProtocol.USB_HCI && !keepHeaderForBulkFallback
                && (data[0] == 0x01 || data[0] == 0x02) && data.length > 1) {
            // USB_HCI 的命令/ACL 数据不带 H4 类型字节。
            aclPayload = Arrays.copyOfRange(data, 1, data.length);
        } else {
            aclPayload = data;
        }
        return writeToEndpoint(connection, aclOutEndpoint, aclPayload, 0, aclPayload.length, 1200);
    }

    private boolean writeScoViaBulkFallback(UsbDeviceConnection connection, UsbEndpoint aclOutEndpoint,
                                            byte[] scoH4Packet) {
        if (scoH4Packet.length == 0) {
            return true;
        }
        // 标准 USB-HCI 批量端点期望不带 H4 类型字节的 SCO 包。
        if (scoH4Packet.length > 1) {
            byte[] stripped = Arrays.copyOfRange(scoH4Packet, 1, scoH4Packet.length);
            if (writeToEndpoint(connection, aclOutEndpoint, stripped, 0, stripped.length, 1200)) {
                return true;
            }
        }
        // 部分厂商传输在批量兜底时仍要求保留 H4 头。
        return writeToEndpoint(connection, aclOutEndpoint, scoH4Packet, 0, scoH4Packet.length, 1200);
    }

    private int sendHciCommandControl(UsbDeviceConnection connection, UsbInterface usbInterface,
                                      byte[] commandPayload) {
        if (commandPayload.length == 0) {
            return 0;
        }
        int[] requestTypes = {
                UsbConstants.USB_DIR_OUT | UsbConstants.USB_TYPE_CLASS,
                UsbConstants.USB_DIR_OUT | UsbConstants.USB_TYPE_CLASS | 0x01
        };
        int[] indexes = usbInterface.getId() == 0 ? new int[]{0} : new int[]{usbInterface.getId(), 0};
        for (int requestType : requestTypes) {
            for (int index : indexes) {
                int sent = connection.controlTransfer(requestType, 0, 0, index,
                        commandPayload, commandPayload.length, 1200);
                if (sent == commandPayload.length) {
                    return sent;
                }
            }
        }
        return -1;
    }

    private boolean writeToEndpoint(UsbDeviceConnection connection, UsbEndpoint outEndpoint,
                                    byte[] payload, int offset, int length, int timeoutMs) {
        if (length <= 0) {
            return true;
        }
        int chunkLimit;
        if (outEndpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_ISOC) {
            int packet = outEndpoint.getMaxPacketSize();
            chunkLimit = packet > 0 ? packet : 48;
        } else {
            chunkLimit = 512;
        }

        int position = offset;
        int end = offset + length;
        while (position < end) {
            int chunkSize = Math.min(chunkLimit, end - position);
            int written;
            if (outEndpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_ISOC) {
                written = transport.isoSlots.writeIsoChunk(connection, outEndpoint, payload, position, chunkSize, timeoutMs);
            } else {
                written = connection.bulkTransfer(outEndpoint, payload, position, chunkSize, timeoutMs);
            }
            if (written <= 0) {
                consecutiveWriteFailures += 1;
                if (consecutiveWriteFailures == 1 || consecutiveWriteFailures % 50 == 0) {
                    Logger.w(TAG, "usb write failed streak=" + consecutiveWriteFailures
                            + " ep=" + RawUsbLog.describeEndpoint(outEndpoint) + " chunkSize=" + chunkSize);
                }
                if (outEndpoint.getType() != UsbConstants.USB_ENDPOINT_XFER_ISOC
                        && (connection.getFileDescriptor() < 0 || consecutiveWriteFailures >= 20)) {
                    transport.notifyTransportBroken("write_error");
                }
                return false;
            }
            position += written;
        }
        if (consecutiveWriteFailures > 0) {
            Logger.i(TAG, "usb write recovered after streak=" + consecutiveWriteFailures);
            consecutiveWriteFailures = 0;
        }
        return true;
    }

    private boolean writeScoIsoHciPacket(UsbDeviceConnection connection, UsbEndpoint scoOutEndpoint,
                                         byte[] scoH4Packet, int timeoutMs) {
        if (scoOutEndpoint == null || scoH4Packet.length <= 1) {
            return false;
        }
        byte[] packet = Arrays.copyOfRange(scoH4Packet, 1, scoH4Packet.length);
        if (packet.length < 3) {
            Logger.w(TAG, "SCO isoc write rejected: packet too short size=" + packet.length);
            return false;
        }

        int frameLen = (packet[2] & 0xFF) + 3;
        if (packet.length != frameLen) {
            Logger.w(TAG, "SCO isoc write rejected: invalid HCI packet size=" + packet.length
                    + " frameLen=" + frameLen);
            return false;
        }

        int transferLimit = scoOutEndpoint.getMaxPacketSize() > 0 ? scoOutEndpoint.getMaxPacketSize() : 48;
        if (frameLen <= transferLimit) {
            return transport.isoSlots.writeIsoChunk(connection, scoOutEndpoint, packet, 0, frameLen, timeoutMs) == frameLen;
        }

        int offset = 0;
        while (offset < frameLen) {
            int chunkSize = Math.min(transferLimit, frameLen - offset);
            int written = transport.isoSlots.writeIsoChunk(connection, scoOutEndpoint, packet, offset, chunkSize, timeoutMs);
            if (written != chunkSize) {
                Logger.w(TAG, "SCO isoc write fragmented chunk failed frameLen=" + frameLen
                        + " mps=" + transferLimit + " offset=" + offset + " chunk=" + chunkSize);
                return false;
            }
            offset += written;
        }
        return true;
    }
}
