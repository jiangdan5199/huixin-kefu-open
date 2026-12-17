package com.huixin.outbound.hardware.hfp;

import static com.huixin.outbound.hardware.hfp.RawUsbConstants.SCO_DEFAULT_HCI_PACKET_BYTES;
import static com.huixin.outbound.hardware.hfp.RawUsbConstants.SCO_HCI_HEADER_BYTES;
import static com.huixin.outbound.hardware.hfp.RawUsbConstants.TAG;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.os.Process;

import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.util.Arrays;

/**
 * 读循环与 HCI 分帧：事件中断 IN、ACL 批量 IN、SCO 等时 IN 轮询，并把字节流重组为
 * 带 H4 类型字节的完整 HCI 报文后回调监听者。
 */
final class RawUsbReader {

    private static final int HCI_READ_TIMEOUT_MS = 150;
    private static final int SCO_ACTIVE_READ_TIMEOUT_MS = 80;
    private static final long SCO_IDLE_SLEEP_MS = 120L;
    private static final int FAST_ERROR_THRESHOLD_MS = 15;
    private static final int MAX_CONSECUTIVE_FAST_ERRORS = 20;

    private final RawUsbTransport transport;
    private final Object scoPendingLock = new Object();

    private volatile byte[] hciAclPending = new byte[0];
    private volatile byte[] hciEventPending = new byte[0];
    private volatile byte[] hciScoPending = new byte[0];
    private volatile boolean running;
    private volatile Thread eventReaderThread;
    private volatile Thread aclReaderThread;
    private volatile Thread scoReaderThread;

    RawUsbReader(RawUsbTransport transport) {
        this.transport = transport;
    }

    // ---------------- 读循环与分帧 ----------------

    void startReadLoop() {
        final UsbDeviceConnection connection = transport.currentConnection;
        final UsbEndpoint aclInEndpoint = transport.rawInEndpoint;
        final UsbEndpoint eventEndpoint = transport.rawEventEndpoint;
        final UsbEndpoint scoInEndpoint = transport.rawScoInEndpoint;
        if (connection == null || aclInEndpoint == null) {
            return;
        }

        running = true;
        if (eventEndpoint != null && eventEndpoint != aclInEndpoint) {
            Thread eventThread = new Thread(
                    () -> runBulkOrInterruptLoop(connection, eventEndpoint),
                    "hx-usb-event-rx");
            eventThread.setPriority(Thread.NORM_PRIORITY);
            eventReaderThread = eventThread;
            eventThread.start();
        }

        Thread aclThread = new Thread(
                () -> runBulkOrInterruptLoop(connection, aclInEndpoint),
                "hx-usb-acl-rx");
        aclThread.setPriority(Thread.NORM_PRIORITY);
        aclReaderThread = aclThread;
        aclThread.start();

        if (scoInEndpoint != null) {
            Thread scoThread = new Thread(
                    () -> runScoLoop(connection, scoInEndpoint),
                    "hx-usb-sco-rx");
            scoThread.setPriority(Thread.NORM_PRIORITY);
            scoReaderThread = scoThread;
            scoThread.start();
        }
    }

    private void runBulkOrInterruptLoop(UsbDeviceConnection connection, UsbEndpoint endpoint) {
        AppExecutors.boostThreadPriority(Process.THREAD_PRIORITY_AUDIO, Thread.MAX_PRIORITY);
        byte[] buffer = new byte[4096];
        int fastErrorStreak = 0;
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                if (connection.getFileDescriptor() < 0) {
                    Logger.w(TAG, "usb connection lost, stop read loop ep=" + RawUsbLog.describeEndpoint(endpoint));
                    transport.notifyTransportBroken("device_disconnected");
                    break;
                }
                long startedAt = android.os.SystemClock.elapsedRealtime();
                int readSize = readFromEndpoint(connection, endpoint, buffer, HCI_READ_TIMEOUT_MS);
                if (readSize > 0) {
                    fastErrorStreak = 0;
                    dispatchRawUsbPacket(endpoint, Arrays.copyOf(buffer, readSize));
                } else if (readSize == 0) {
                    fastErrorStreak = 0;
                } else {
                    long elapsed = android.os.SystemClock.elapsedRealtime() - startedAt;
                    if (connection.getFileDescriptor() < 0) {
                        transport.notifyTransportBroken("device_disconnected");
                        break;
                    }
                    if (elapsed < FAST_ERROR_THRESHOLD_MS) {
                        fastErrorStreak++;
                        if (fastErrorStreak >= MAX_CONSECUTIVE_FAST_ERRORS) {
                            Logger.w(TAG, "usb read fast error streak=" + fastErrorStreak
                                    + " ep=" + RawUsbLog.describeEndpoint(endpoint));
                            transport.notifyTransportBroken("read_error");
                            break;
                        }
                        Thread.sleep(5L);
                    } else {
                        fastErrorStreak = 0;
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            } catch (Throwable error) {
                if (!running) {
                    break;
                }
                Logger.e(TAG, "raw usb read loop failed ep=" + RawUsbLog.describeEndpoint(endpoint), error);
                transport.notifyTransportBroken("read_failed: " + error.getMessage());
                break;
            }
        }
    }

    private void runScoLoop(UsbDeviceConnection connection, UsbEndpoint scoInEndpoint) {
        AppExecutors.boostThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO, Thread.MAX_PRIORITY);
        byte[] buffer = new byte[4096];
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                if (connection.getFileDescriptor() < 0) {
                    break;
                }
                int handle = transport.currentScoHandle;
                boolean semanticActive = handle >= 1 && handle <= 0x0FFF;
                if (transport.useNativeScoTransport || !semanticActive) {
                    Thread.sleep(SCO_IDLE_SLEEP_MS);
                    continue;
                }
                int scoSize = readFromEndpoint(connection, scoInEndpoint, buffer, SCO_ACTIVE_READ_TIMEOUT_MS);
                if (scoSize > 0) {
                    dispatchRawUsbPacket(scoInEndpoint, Arrays.copyOf(buffer, scoSize));
                } else {
                    Thread.sleep(4L);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            } catch (Throwable error) {
                if (!running) {
                    break;
                }
                Logger.w(TAG, "usb sco read loop error", error);
                if (connection.getFileDescriptor() < 0) {
                    break;
                }
                try {
                    Thread.sleep(50L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    /** 停止读循环并中断读线程。 */
    void stopReadLoop() {
        running = false;
        interruptThread(eventReaderThread);
        eventReaderThread = null;
        interruptThread(aclReaderThread);
        aclReaderThread = null;
        interruptThread(scoReaderThread);
        scoReaderThread = null;
    }

    private static void interruptThread(Thread thread) {
        if (thread != null) {
            thread.interrupt();
        }
    }

    /** 清空全部半包缓存。 */
    void clearPending() {
        hciAclPending = new byte[0];
        hciEventPending = new byte[0];
        clearScoPending();
    }

    /** 清空 SCO 半包缓存。 */
    void clearScoPending() {
        synchronized (scoPendingLock) {
            hciScoPending = new byte[0];
        }
    }

    private void dispatchRawUsbPacket(UsbEndpoint endpoint, byte[] payload) {
        if (payload.length == 0) {
            return;
        }
        if (transport.rawProtocol != RawUsbProtocol.USB_HCI) {
            deliver(payload);
            return;
        }
        switch (endpoint.getType()) {
            case UsbConstants.USB_ENDPOINT_XFER_INT:
                dispatchHciStream(0x04, 2, payload);
                break;
            case UsbConstants.USB_ENDPOINT_XFER_ISOC:
                synchronized (scoPendingLock) {
                    dispatchUsbHciScoStream(payload);
                }
                break;
            default:
                dispatchHciStream(0x02, 4, payload);
                break;
        }
    }

    /**
     * 事件 / ACL / 自带帧头的 SCO 流分帧：{@code headerBytes} 为头部长度（长度字段位于头尾），
     * 不足一帧的尾部留到下一块。
     */
    private void dispatchHciStream(int typeByte, int headerBytes, byte[] chunk) {
        byte[] pending;
        if (typeByte == 0x04) {
            pending = hciEventPending;
        } else if (typeByte == 0x02) {
            pending = hciAclPending;
        } else {
            pending = hciScoPending;
        }

        byte[] merged = new byte[pending.length + chunk.length];
        System.arraycopy(pending, 0, merged, 0, pending.length);
        System.arraycopy(chunk, 0, merged, pending.length, chunk.length);

        int offset = 0;
        while (offset + headerBytes <= merged.length) {
            int payloadLen;
            if (headerBytes == 2) {
                payloadLen = merged[offset + 1] & 0xFF;
            } else if (headerBytes == 4) {
                payloadLen = (merged[offset + 2] & 0xFF) | ((merged[offset + 3] & 0xFF) << 8);
            } else {
                payloadLen = merged[offset + 2] & 0xFF;
            }
            int frameLen = headerBytes + payloadLen;
            if (offset + frameLen > merged.length) {
                break;
            }
            byte[] framed = new byte[frameLen + 1];
            framed[0] = (byte) typeByte;
            System.arraycopy(merged, offset, framed, 1, frameLen);
            deliver(framed);
            offset += frameLen;
        }

        byte[] remain = offset < merged.length ? Arrays.copyOfRange(merged, offset, merged.length) : new byte[0];
        if (typeByte == 0x04) {
            hciEventPending = remain;
        } else if (typeByte == 0x02) {
            hciAclPending = remain;
        } else {
            hciScoPending = remain;
        }
    }

    /** 已知 SCO 句柄与负载长度时，按定长负载切帧并补 HCI SCO 头。 */
    private void dispatchUsbHciScoStream(byte[] chunk) {
        int scoHandle = transport.currentScoHandle;
        int payloadBytes = resolveScoIngressPayloadBytes();
        if (scoHandle < 1 || scoHandle > 0x0FFF || payloadBytes < 1 || payloadBytes > 0xFF) {
            dispatchHciStream(0x03, 3, chunk);
            return;
        }

        synchronized (scoPendingLock) {
            byte[] pending = hciScoPending;
            byte[] merged = new byte[pending.length + chunk.length];
            System.arraycopy(pending, 0, merged, 0, pending.length);
            System.arraycopy(chunk, 0, merged, pending.length, chunk.length);

            int offset = 0;
            while (offset + payloadBytes <= merged.length) {
                byte[] framed = new byte[payloadBytes + 4];
                framed[0] = 0x03;
                framed[1] = (byte) (scoHandle & 0xFF);
                framed[2] = (byte) ((scoHandle >> 8) & 0x0F);
                framed[3] = (byte) payloadBytes;
                System.arraycopy(merged, offset, framed, 4, payloadBytes);
                deliver(framed);
                offset += payloadBytes;
            }
            hciScoPending = offset < merged.length
                    ? Arrays.copyOfRange(merged, offset, merged.length) : new byte[0];
        }
    }

    private void deliver(byte[] packet) {
        RawUsbTransport.IncomingPacketListener listener = transport.incomingPacketListener;
        if (listener == null) {
            return;
        }
        try {
            listener.onHciPacket(packet);
        } catch (Throwable error) {
            Logger.w(TAG, "incoming packet listener failed", error);
        }
    }

    // ---------------- 读端点 ----------------

    private int readFromEndpoint(UsbDeviceConnection connection, UsbEndpoint endpoint, byte[] buffer, int timeoutMs) {
        if (endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_ISOC) {
            return transport.isoSlots.readIsoChunk(connection, endpoint, buffer, timeoutMs);
        }
        return connection.bulkTransfer(endpoint, buffer, 0, buffer.length, timeoutMs);
    }

    // ---------------- SCO 传输配置发布 ----------------

    private int resolveScoIngressPayloadBytes() {
        int contextHint = transport.currentScoPayloadBytes;
        if (contextHint >= 1 && contextHint <= 0xFF) {
            return contextHint;
        }
        UsbEndpoint endpoint = transport.rawScoInEndpoint != null ? transport.rawScoInEndpoint : transport.rawScoOutEndpoint;
        if (endpoint == null || endpoint.getMaxPacketSize() < SCO_DEFAULT_HCI_PACKET_BYTES) {
            return 0;
        }
        int rawPayloadBytes = Math.max(0, endpoint.getMaxPacketSize() - SCO_HCI_HEADER_BYTES);
        int evenPayloadBytes = rawPayloadBytes % 2 == 0 ? rawPayloadBytes : rawPayloadBytes - 1;
        return evenPayloadBytes >= 30 && evenPayloadBytes <= 180 ? evenPayloadBytes : 0;
    }
}
