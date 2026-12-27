package com.huixin.outbound.hardware.hfp;

import static com.huixin.outbound.hardware.hfp.RawUsbConstants.TAG;

import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbRequest;
import android.os.Build;

import androidx.annotation.Nullable;

import com.huixin.outbound.util.Logger;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * 等时端点请求槽池与等时读写原语：按端点地址复用 {@link UsbRequest} + 直接缓冲区，
 * 所有等时 IO 与异常计数都在同一把 {@code isoIoLock} 下串行执行。
 */
final class RawUsbIsoSlots {

    // 等时请求异常计数下标。
    private static final int ISO_READ_QUEUE = 0;
    private static final int ISO_READ_WAIT = 1;
    private static final int ISO_READ_ZERO = 2;
    private static final int ISO_READ_EXCEPTION = 3;
    private static final int ISO_WRITE_QUEUE = 4;
    private static final int ISO_WRITE_WAIT = 5;
    private static final int ISO_WRITE_EXCEPTION = 6;
    private static final int ISO_REQUEST_INIT = 7;

    private final RawUsbTransport transport;
    private final Object isoIoLock = new Object();
    private final Map<Integer, IsoRequestSlot> isoReadSlots = new HashMap<>();
    private final Map<Integer, IsoRequestSlot> isoWriteSlots = new HashMap<>();
    private final int[] isoIssueCounts = new int[8];

    RawUsbIsoSlots(RawUsbTransport transport) {
        this.transport = transport;
    }

    // ---------------- 读端点 ----------------

    int readIsoChunk(UsbDeviceConnection connection, UsbEndpoint endpoint, byte[] target, int timeoutMs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return -1;
        }
        synchronized (isoIoLock) {
            int packetSize = endpoint.getMaxPacketSize();
            int requestSize;
            if (target.length == 0) {
                requestSize = 0;
            } else if (packetSize > 0) {
                requestSize = Math.min(packetSize * 3, target.length);
            } else {
                requestSize = Math.min(256, target.length);
            }
            if (requestSize <= 0) {
                return -1;
            }
            IsoRequestSlot slot = obtainIsoRequestSlot(isoReadSlots, connection, endpoint, requestSize);
            if (slot == null) {
                return -1;
            }

            try {
                slot.buffer.clear();
                if (!slot.request.queue(slot.buffer, requestSize)) {
                    logIsoIssue(ISO_READ_QUEUE, "read_queue_failed", endpoint, "size=" + requestSize);
                    return -1;
                }
                UsbRequest completed = connection.requestWait(timeoutMs);
                if (completed == null) {
                    logIsoIssue(ISO_READ_WAIT, "read_wait_timeout", endpoint, "size=" + requestSize);
                    discardTimedOutSlot(isoReadSlots, endpoint.getAddress(), slot);
                    return -1;
                }
                if (completed != slot.request) {
                    logIsoIssue(ISO_READ_WAIT, "read_wait_mismatch", endpoint,
                            "completed=" + RawUsbLog.describeEndpoint(completed.getEndpoint()));
                    discardTimedOutSlot(isoReadSlots, endpoint.getAddress(), slot);
                    return -1;
                }
                int size = Math.min(slot.buffer.position(), requestSize);
                if (size <= 0) {
                    int count = ++isoIssueCounts[ISO_READ_ZERO];
                    if (count <= 3 || count % 100 == 0) {
                        Logger.i(TAG, "isoc read completed with zero bytes ep=" + RawUsbLog.describeEndpoint(endpoint)
                                + " count=" + count);
                    }
                }
                if (size > 0) {
                    slot.buffer.flip();
                    slot.buffer.get(target, 0, size);
                }
                return size;
            } catch (Throwable error) {
                logIsoIssue(ISO_READ_EXCEPTION, "read_exception", endpoint, RawUsbLog.describeError(error));
                return -1;
            }
        }
    }

    // ---------------- 写路径 ----------------

    int writeIsoChunk(UsbDeviceConnection connection, UsbEndpoint endpoint, byte[] payload,
                      int offset, int size, int timeoutMs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return -1;
        }
        synchronized (isoIoLock) {
            IsoRequestSlot slot = obtainIsoRequestSlot(isoWriteSlots, connection, endpoint, size);
            if (slot == null) {
                return -1;
            }
            try {
                slot.buffer.clear();
                slot.buffer.put(payload, offset, size);
                slot.buffer.flip();
                if (!slot.request.queue(slot.buffer, size)) {
                    logIsoIssue(ISO_WRITE_QUEUE, "write_queue_failed", endpoint, "size=" + size);
                    return -1;
                }
                UsbRequest completed = connection.requestWait(timeoutMs);
                if (completed == null) {
                    logIsoIssue(ISO_WRITE_WAIT, "write_wait_timeout", endpoint, "size=" + size);
                    discardTimedOutSlot(isoWriteSlots, endpoint.getAddress(), slot);
                    return -1;
                }
                if (completed == slot.request) {
                    return size;
                }
                logIsoIssue(ISO_WRITE_WAIT, "write_wait_mismatch", endpoint,
                        "completed=" + RawUsbLog.describeEndpoint(completed.getEndpoint()));
                discardTimedOutSlot(isoWriteSlots, endpoint.getAddress(), slot);
                return -1;
            } catch (Throwable error) {
                logIsoIssue(ISO_WRITE_EXCEPTION, "write_exception", endpoint, RawUsbLog.describeError(error));
                return -1;
            }
        }
    }

    @Nullable
    private IsoRequestSlot obtainIsoRequestSlot(Map<Integer, IsoRequestSlot> slotMap,
                                                UsbDeviceConnection connection,
                                                UsbEndpoint endpoint, int requiredSize) {
        int key = endpoint.getAddress();
        IsoRequestSlot existing = slotMap.get(key);
        if (existing != null && existing.connection == connection && existing.buffer.capacity() >= requiredSize) {
            return existing;
        }
        if (existing != null) {
            closeRequestQuietly(existing.request);
            slotMap.remove(key);
        }

        UsbRequest request = new UsbRequest();
        if (!request.initialize(connection, endpoint)) {
            logIsoIssue(ISO_REQUEST_INIT, "request_init_failed", endpoint, "requiredSize=" + requiredSize);
            closeRequestQuietly(request);
            return null;
        }
        IsoRequestSlot slot = new IsoRequestSlot(connection, request, ByteBuffer.allocateDirect(requiredSize));
        slotMap.put(key, slot);
        return slot;
    }

    void closeIsoSlots() {
        synchronized (isoIoLock) {
            for (IsoRequestSlot slot : isoReadSlots.values()) {
                closeRequestQuietly(slot.request);
            }
            isoReadSlots.clear();
            for (IsoRequestSlot slot : isoWriteSlots.values()) {
                closeRequestQuietly(slot.request);
            }
            isoWriteSlots.clear();
        }
    }

    /** 复位等时请求异常计数。 */
    void resetIssueCounts() {
        synchronized (isoIoLock) {
            Arrays.fill(isoIssueCounts, 0);
        }
    }

    private static void discardTimedOutSlot(Map<Integer, IsoRequestSlot> slotMap,
                                            int endpointAddress, IsoRequestSlot slot) {
        slotMap.remove(endpointAddress);
        try {
            slot.request.cancel();
        } catch (Throwable ignored) {
        }
        closeRequestQuietly(slot.request);
    }

    private static void closeRequestQuietly(UsbRequest request) {
        try {
            request.close();
        } catch (Throwable error) {
            Logger.w(TAG, "close usb request failed", error);
        }
    }

    // ---------------- 日志与描述 ----------------

    /** 计数并在低频下打印等时请求异常（调用方必须持有 isoIoLock）。 */
    private void logIsoIssue(int index, String phase, UsbEndpoint endpoint, String detail) {
        int count = ++isoIssueCounts[index];
        if (count > 3 && count % 50 != 0) {
            return;
        }
        UsbInterface scoInterface = transport.rawScoInterface;
        Logger.w(TAG, "isoc " + phase + " ep=" + RawUsbLog.describeEndpoint(endpoint)
                + " alt=" + (scoInterface == null ? -1 : scoInterface.getAlternateSetting())
                + " count=" + count + " " + detail);
    }

    // ---------------- 内部数据结构 ----------------

    private static final class IsoRequestSlot {
        final UsbDeviceConnection connection;
        final UsbRequest request;
        final ByteBuffer buffer;

        IsoRequestSlot(UsbDeviceConnection connection, UsbRequest request, ByteBuffer buffer) {
            this.connection = connection;
            this.request = request;
            this.buffer = buffer;
        }
    }
}
