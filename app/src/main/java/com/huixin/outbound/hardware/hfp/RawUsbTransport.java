package com.huixin.outbound.hardware.hfp;

import static com.huixin.outbound.hardware.hfp.RawUsbConstants.SCO_DEFAULT_HCI_PACKET_BYTES;
import static com.huixin.outbound.hardware.hfp.RawUsbConstants.SCO_HCI_HEADER_BYTES;
import static com.huixin.outbound.hardware.hfp.RawUsbConstants.TAG;

import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;

import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * USB 蓝牙适配器 RAW USB 传输层（标准 USB-HCI：命令走 EP0 控制传输、事件走中断 IN、ACL 走批量 IN/OUT、
 * SCO 走等时 IN/OUT）。
 *
 * <p>端点选择、SCO alt 探测顺序与降级、等时读写与 HCI 分帧逻辑均按硬件验证过的参考实现移植：
 * 只在「等时端点不可用」时才退到批量兜底，避免部分适配器直接掉链路重新枚举。
 *
 * <p>所有 USB IO 都在专用读线程 / 单线程写执行器上执行，绝不阻塞主线程。
 *
 * <p>本类持有传输状态与打开 / 关闭生命周期；端点选择、SCO alt 探测、等时请求槽、读循环分帧与
 * 写出站队列分别由 {@link RawUsbInterfaceSelector}、{@link RawUsbScoAltProber}、{@link RawUsbIsoSlots}、
 * {@link RawUsbReader} 与 {@link RawUsbWriter} 承担。
 */
public class RawUsbTransport implements HfpBridgeController.HciPacketSink {

    private static volatile RawUsbTransport instance;

    /** 入站 HCI 报文（已补 H4 类型字节：0x01 命令 / 0x02 ACL / 0x03 SCO / 0x04 事件）。 */
    public interface IncomingPacketListener {
        void onHciPacket(byte[] packet);
    }

    /** SCO 原生传输配置变更。 */
    public interface ScoTransportListener {
        void onScoTransportReady(int fileDescriptor, int interfaceNumber, int alternateSetting,
                                 int inEndpointAddress, int outEndpointAddress,
                                 int inMaxPacketSize, int outMaxPacketSize);

        void onScoTransportStopped(String reason);
    }

    /** USB 物理链路断开或读写不可恢复失败通知。 */
    public interface TransportErrorListener {
        void onTransportBroken(String reason);
    }

    private final Object stateLock = new Object();
    final Map<Integer, Integer> stableScoAltByInterface = new HashMap<>();
    final AtomicLong sessionGeneration = new AtomicLong();
    private final ExecutorService errorNotifyExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "hx-usb-err");
        thread.setPriority(Thread.NORM_PRIORITY);
        return thread;
    });

    final RawUsbIsoSlots isoSlots;
    final RawUsbReader reader;
    final RawUsbWriter writer;
    final RawUsbScoAltProber prober;

    volatile IncomingPacketListener incomingPacketListener;
    volatile ScoTransportListener scoTransportListener;
    volatile TransportErrorListener transportErrorListener;
    volatile TransportMode transportMode = TransportMode.NONE;
    volatile RawUsbProtocol rawProtocol = RawUsbProtocol.H4_BULK;
    volatile UsbDevice currentDevice;
    volatile UsbDeviceConnection currentConnection;
    volatile UsbInterface rawCommandInterface;
    volatile List<UsbInterface> rawClaimedInterfaces = Collections.emptyList();
    volatile UsbEndpoint rawInEndpoint, rawOutEndpoint, rawEventEndpoint;
    volatile UsbInterface rawScoInterface;
    volatile UsbEndpoint rawScoInEndpoint, rawScoOutEndpoint;
    volatile List<Integer> rawScoProbeOrder = Collections.emptyList();
    volatile int currentScoHandle;
    volatile int currentScoPayloadBytes;
    volatile boolean useNativeScoTransport;
    volatile boolean scoAltHardwareApplied;

    private RawUsbTransport() {
        isoSlots = new RawUsbIsoSlots(this);
        reader = new RawUsbReader(this);
        writer = new RawUsbWriter(this);
        prober = new RawUsbScoAltProber(this);
    }

    public static RawUsbTransport get() {
        if (instance == null) {
            synchronized (RawUsbTransport.class) {
                if (instance == null) {
                    instance = new RawUsbTransport();
                }
            }
        }
        return instance;
    }

    public void setIncomingPacketListener(IncomingPacketListener listener) {
        this.incomingPacketListener = listener;
    }

    public void setScoTransportListener(ScoTransportListener listener) {
        this.scoTransportListener = listener;
    }

    public void setTransportErrorListener(TransportErrorListener listener) {
        this.transportErrorListener = listener;
    }

    public boolean isOpen() {
        return transportMode == TransportMode.RAW_USB;
    }

    /** 当前 SCO 单包可承载的负载字节数提示（0 表示未知）。 */
    public int getScoPayloadCapacityHint() {
        return currentScoPayloadBytes;
    }

    /** 认领接口、应用 alt 设置并启动读循环；连接本身由 {@link UsbBtDongleManager} 持有。 */
    public boolean open(UsbDevice device, UsbDeviceConnection connection) {
        if (device == null || connection == null) {
            Logger.w(TAG, "open rejected: device or connection is null");
            return false;
        }
        synchronized (stateLock) {
            teardownLocked("reopen");
            sessionGeneration.incrementAndGet();
            // 必须在 tryOpenRawUsbTransport 之前落位：写路径、读循环、alt 探测与 SCO 配置发布
            // 都直接读这两个字段，缺失会导致 HCI 命令静默丢弃、读循环不启动。
            currentDevice = device;
            currentConnection = connection;
            if (!tryOpenRawUsbTransport(device, connection)) {
                teardownLocked("open_failed");
                return false;
            }
            reader.startReadLoop();
            return true;
        }
    }

    /** 停止读循环并释放接口；不关闭连接（连接生命周期属于 UsbBtDongleManager）。 */
    public void close() {
        synchronized (stateLock) {
            teardownLocked("closed");
        }
    }

    /** 原生栈接管 SCO 读写后，Java 侧不再读等时端点。 */
    public void setUseNativeScoTransport(boolean enabled) {
        synchronized (stateLock) {
            useNativeScoTransport = enabled;
        }
    }

    /** 更新 SCO 句柄与负载长度上下文；上下文变化时清空半包缓存。 */
    public void updateScoFrameContext(int handle, int payloadBytes) {
        synchronized (stateLock) {
            int normalizedHandle = handle >= 1 && handle <= 0x0FFF ? handle : 0;
            int normalizedPayload = payloadBytes >= 1 && payloadBytes <= 0xFF
                    ? payloadBytes : currentScoPayloadBytes;
            boolean changed = currentScoHandle != normalizedHandle
                    || (normalizedHandle == 0 && currentScoPayloadBytes != 0)
                    || (payloadBytes >= 1 && payloadBytes <= 0xFF && currentScoPayloadBytes != normalizedPayload);
            currentScoHandle = normalizedHandle;
            currentScoPayloadBytes = normalizedHandle == 0 ? 0 : normalizedPayload;
            if (changed) {
                reader.clearScoPending();
                Logger.i(TAG, "SCO frame context handle=" + currentScoHandle + " payload=" + currentScoPayloadBytes);
            }
        }
    }

    /** 记录当前 SCO alt 为稳定值，作为下次启动探测的次选回退。 */
    public void markScoRouteStable(String reason) {
        synchronized (stateLock) {
            UsbInterface scoInterface = rawScoInterface;
            if (scoInterface == null || scoInterface.getAlternateSetting() < 2) {
                return;
            }
            int alt = scoInterface.getAlternateSetting();
            Integer previous = stableScoAltByInterface.get(scoInterface.getId());
            if (previous != null && previous == alt) {
                return;
            }
            stableScoAltByInterface.put(scoInterface.getId(), alt);
            Logger.i(TAG, "remember stable SCO alt iface=" + scoInterface.getId() + " alt=" + alt + " reason=" + reason);
        }
    }

    @Override
    public void writeHciPacket(byte[] hciPacket) {
        writer.submitHciPacket(hciPacket);
    }

    // ---------------- 打开 / 关闭 ----------------

    private boolean tryOpenRawUsbTransport(UsbDevice device, UsbDeviceConnection connection) {
        RawUsbSelection selection = RawUsbInterfaceSelector.selectRawUsbInterface(device);
        if (selection == null) {
            Logger.w(TAG, "raw USB endpoint selection failed for " + RawUsbLog.describeDevice(device));
            return false;
        }

        List<UsbInterface> claimedInterfaces = new ArrayList<>();
        Set<String> claimedIdentities = new LinkedHashSet<>();
        for (UsbInterface intf : selection.claimedInterfaces) {
            if (!claimedIdentities.add(RawUsbLog.interfaceIdentity(intf))) {
                continue;
            }
            if (!connection.claimInterface(intf, true)) {
                Logger.w(TAG, "claim interface failed iface=" + RawUsbLog.describeInterface(intf));
                for (UsbInterface claimed : claimedInterfaces) {
                    releaseInterfaceQuietly(connection, claimed);
                }
                return false;
            }
            claimedInterfaces.add(intf);
        }

        UsbInterface activeScoInterface = selection.scoInterface;
        UsbEndpoint activeScoIn = selection.scoInEndpoint;
        UsbEndpoint activeScoOut = selection.scoOutEndpoint;
        List<Integer> scoProbeOrder = prober.buildScoAltProbeOrder(device,
                selection.scoInterface == null ? null : selection.scoInterface.getId());

        if (activeScoInterface != null && !scoProbeOrder.isEmpty()) {
            int startupAlt = scoProbeOrder.get(0);
            if (startupAlt != activeScoInterface.getAlternateSetting()) {
                UsbInterface startupInterface = RawUsbInterfaceSelector.findInterfaceByIdAndAlt(device,
                        activeScoInterface.getId(), startupAlt);
                UsbEndpoint[] startupEndpoints = startupInterface == null
                        ? null : RawUsbInterfaceSelector.findIsoEndpoints(startupInterface);
                if (startupInterface != null && startupEndpoints != null) {
                    activeScoInterface = startupInterface;
                    activeScoIn = startupEndpoints[0];
                    activeScoOut = startupEndpoints[1];
                    Logger.i(TAG, "prefer SCO startup alt=" + startupAlt + " order=" + RawUsbLog.joinAlts(scoProbeOrder));
                }
            }
        }

        // 显式应用命令接口 alt（通常是 alt0），避免主机侧残留状态。
        try {
            if (connection.setInterface(selection.commandInterface)) {
                Logger.i(TAG, "set command alt iface=" + selection.commandInterface.getId()
                        + " alt=" + selection.commandInterface.getAlternateSetting());
            }
        } catch (Throwable error) {
            Logger.w(TAG, "set command interface alt failed", error);
        }

        if (activeScoInterface != null) {
            int scoInterfaceId = activeScoInterface.getId();
            UsbInterface scoAlt0 = RawUsbInterfaceSelector.findInterfaceByIdAndAlt(device, scoInterfaceId, 0);
            if (scoAlt0 != null && connection.setInterface(scoAlt0)) {
                scoAltHardwareApplied = false;
                Logger.i(TAG, "park SCO at base alt iface=" + scoAlt0.getId() + " alt=0 until SCO active");
            } else if (scoAlt0 == null) {
                int targetAlt = activeScoInterface.getAlternateSetting();
                if (targetAlt > 0) {
                    if (prober.applyScoAltSetting(connection, device, scoInterfaceId, targetAlt)) {
                        activeScoInterface = rawScoInterface;
                        activeScoIn = rawScoInEndpoint;
                        activeScoOut = rawScoOutEndpoint;
                        scoAltHardwareApplied = true;
                    } else {
                        Logger.w(TAG, "failed to set SCO alt iface=" + scoInterfaceId + " alt=" + targetAlt);
                        Integer fallbackAlt = null;
                        for (Integer alt : scoProbeOrder) {
                            if (alt != targetAlt && prober.applyScoAltSetting(connection, device, scoInterfaceId, alt)) {
                                fallbackAlt = alt;
                                break;
                            }
                        }
                        if (fallbackAlt != null) {
                            activeScoInterface = rawScoInterface;
                            activeScoIn = rawScoInEndpoint;
                            activeScoOut = rawScoOutEndpoint;
                            scoAltHardwareApplied = true;
                            Logger.w(TAG, "startup SCO alt fallback " + targetAlt + "->" + fallbackAlt);
                        } else {
                            activeScoInterface = null;
                            activeScoIn = null;
                            activeScoOut = null;
                            scoAltHardwareApplied = false;
                        }
                    }
                } else {
                    scoAltHardwareApplied = false;
                }
            } else {
                scoAltHardwareApplied = false;
            }
        } else {
            scoAltHardwareApplied = false;
        }

        rawCommandInterface = selection.commandInterface;
        rawClaimedInterfaces = claimedInterfaces;
        rawInEndpoint = selection.aclInEndpoint;
        rawOutEndpoint = selection.aclOutEndpoint;
        rawEventEndpoint = selection.eventEndpoint;
        rawScoInterface = activeScoInterface;
        rawScoInEndpoint = activeScoIn;
        rawScoOutEndpoint = activeScoOut;
        rawScoProbeOrder = scoProbeOrder;
        rawProtocol = selection.protocol;
        transportMode = TransportMode.RAW_USB;
        publishScoPayloadCapacityHint();

        if (!scoProbeOrder.isEmpty()) {
            Logger.i(TAG, "SCO alt probe order=" + RawUsbLog.joinAlts(scoProbeOrder) + " current="
                    + (activeScoInterface == null ? -1 : activeScoInterface.getAlternateSetting()));
        }
        logScoEndpointBinding("opened raw USB transport");
        Logger.i(TAG, "opened raw USB transport cmdIf=" + selection.commandInterface.getId()
                + " aclIn=" + selection.aclInEndpoint.getAddress()
                + " aclOut=" + selection.aclOutEndpoint.getAddress()
                + " event=" + RawUsbLog.addressOf(selection.eventEndpoint)
                + " scoIn=" + RawUsbLog.addressOf(activeScoIn) + " scoOut=" + RawUsbLog.addressOf(activeScoOut)
                + " scoAlt=" + (activeScoInterface == null ? -1 : activeScoInterface.getAlternateSetting())
                + " proto=" + selection.protocol);
        return true;
    }

    void notifyTransportBroken(String reason) {
        final long brokenGeneration = sessionGeneration.get();
        errorNotifyExecutor.execute(() -> {
            boolean notified;
            synchronized (stateLock) {
                if (transportMode != TransportMode.RAW_USB || sessionGeneration.get() != brokenGeneration) {
                    return;
                }
                Logger.w(TAG, "usb transport broken reason=" + reason);
                teardownLocked(reason);
                notified = true;
            }
            if (notified) {
                TransportErrorListener listener = transportErrorListener;
                if (listener != null) {
                    listener.onTransportBroken(reason);
                }
            }
        });
    }

    private void teardownLocked(String reason) {
        boolean wasOpen = transportMode == TransportMode.RAW_USB;
        sessionGeneration.incrementAndGet();
        reader.stopReadLoop();

        isoSlots.closeIsoSlots();

        UsbDeviceConnection connection = currentConnection;
        if (connection != null) {
            for (UsbInterface intf : rawClaimedInterfaces) {
                releaseInterfaceQuietly(connection, intf);
            }
        }

        transportMode = TransportMode.NONE;
        rawCommandInterface = null;
        rawClaimedInterfaces = Collections.emptyList();
        rawInEndpoint = null;
        rawOutEndpoint = null;
        rawEventEndpoint = null;
        rawScoInterface = null;
        rawScoInEndpoint = null;
        rawScoOutEndpoint = null;
        rawScoProbeOrder = Collections.emptyList();
        rawProtocol = RawUsbProtocol.H4_BULK;
        reader.clearPending();
        currentScoHandle = 0;
        currentScoPayloadBytes = 0;
        writer.resetScoWriteState();
        useNativeScoTransport = false;
        scoAltHardwareApplied = false;
        currentConnection = null;
        currentDevice = null;

        isoSlots.resetIssueCounts();

        if (wasOpen) {
            ScoTransportListener listener = scoTransportListener;
            if (listener != null) {
                listener.onScoTransportStopped(reason);
            }
        }
    }

    private static void releaseInterfaceQuietly(UsbDeviceConnection connection, UsbInterface intf) {
        try {
            connection.releaseInterface(intf);
        } catch (Throwable error) {
            Logger.w(TAG, "release interface failed: " + RawUsbLog.describeInterface(intf), error);
        }
    }

    // ---------------- SCO 传输配置发布 ----------------

    /**
     * 按当前 SCO OUT 端点 maxPacketSize 推算单包 PCM 载荷上限（字节）。
     * 对 alt2 (mps=17)，3 个 1ms 等时微帧恰好承载 3+48=51 字节（48 字节 CVSD PCM），
     * 避免在首个 RX 到达前以默认 60 字节（需 4 帧非对称拆分）冲击只支持 48 字节帧的适配器。
     */
    static int computeScoPayloadHint(int outMaxPacketSize) {
        if (outMaxPacketSize <= 0) {
            return 0;
        }
        int rawPayloadBytes;
        if (outMaxPacketSize >= SCO_DEFAULT_HCI_PACKET_BYTES) {
            rawPayloadBytes = outMaxPacketSize - SCO_HCI_HEADER_BYTES;
        } else if (outMaxPacketSize == 17) {
            return 48;
        } else if (outMaxPacketSize >= 9) {
            int targetHciBytes = 48 + SCO_HCI_HEADER_BYTES;
            int frames = (targetHciBytes + outMaxPacketSize - 1) / outMaxPacketSize;
            frames = Math.max(2, Math.min(frames, 6));
            rawPayloadBytes = Math.min(60, frames * outMaxPacketSize - SCO_HCI_HEADER_BYTES);
        } else {
            return 0;
        }
        int evenPayloadBytes = rawPayloadBytes % 2 == 0 ? rawPayloadBytes : rawPayloadBytes - 1;
        return (evenPayloadBytes >= 30 && evenPayloadBytes <= 180) ? evenPayloadBytes : 0;
    }

    void publishScoPayloadCapacityHint() {
        UsbEndpoint endpoint = rawScoOutEndpoint;
        int payloadBytes = 0;
        if (transportMode == TransportMode.RAW_USB && rawProtocol == RawUsbProtocol.USB_HCI && endpoint != null) {
            payloadBytes = computeScoPayloadHint(endpoint.getMaxPacketSize());
        }
        currentScoPayloadBytes = payloadBytes;
    }

    /** 检测到 SCO 建链但长期无任何下行 RX 帧时异步刷新或轮换 SCO alt 接口。 */
    public void recoverScoAltOnZeroRxAsync(int attemptIndex) {
        errorNotifyExecutor.execute(() -> {
            synchronized (stateLock) {
                if (attemptIndex <= 0) {
                    prober.reapplyCurrentScoAltLocked("zero_sco_rx_reapply");
                } else {
                    prober.probeNextScoAltLocked("zero_sco_rx_switch_alt");
                }
            }
        });
    }

    /** 在 {@code stateLock} 下安全轮换下一个 SCO alt，避免与关闭/重建并发竞态。 */
    @androidx.annotation.Nullable
    Integer recoverNextScoAlt(String reason) {
        synchronized (stateLock) {
            return prober.probeNextScoAltLocked(reason);
        }
    }

    /** 切换 USB SCO alt 前先停掉原生 SCO 线程并释放旧 ISO URB，避免内核 usbfs EBUSY/卡死。 */
    void stopNativeScoBeforeAltChangeLocked(String reason) {
        boolean shouldNotify = useNativeScoTransport;
        useNativeScoTransport = false;
        if (shouldNotify) {
            ScoTransportListener listener = scoTransportListener;
            if (listener != null) {
                listener.onScoTransportStopped(reason);
            }
        }
    }

    /** 按通话/SCO 激活态切换 USB SCO alt（空闲时保持 alt=0 省带宽，通话/SCO 时再切到工作 alt）。 */
    public void setScoInterfaceActive(boolean active) {
        synchronized (stateLock) {
            if (transportMode != TransportMode.RAW_USB || rawProtocol != RawUsbProtocol.USB_HCI) {
                return;
            }
            UsbDevice device = currentDevice;
            UsbDeviceConnection connection = currentConnection;
            UsbInterface scoInterface = rawScoInterface;
            if (device == null || connection == null || scoInterface == null) {
                return;
            }
            int scoInterfaceId = scoInterface.getId();
            if (active) {
                int targetAlt = scoInterface.getAlternateSetting();
                if (targetAlt <= 0 && !rawScoProbeOrder.isEmpty()) {
                    targetAlt = rawScoProbeOrder.get(0);
                }
                if (targetAlt <= 0) {
                    return;
                }
                if (!scoAltHardwareApplied) {
                    if (!prober.applyScoAltSetting(connection, device, scoInterfaceId, targetAlt)) {
                        for (Integer alt : rawScoProbeOrder) {
                            if (alt != targetAlt && prober.applyScoAltSetting(connection, device, scoInterfaceId, alt)) {
                                break;
                            }
                        }
                    }
                } else {
                    publishScoTransportConfig();
                }
                return;
            }
            if (!scoAltHardwareApplied) {
                return;
            }
            stopNativeScoBeforeAltChangeLocked("park_sco_alt0");
            isoSlots.closeIsoSlots();
            UsbInterface scoAlt0 = RawUsbInterfaceSelector.findInterfaceByIdAndAlt(device, scoInterfaceId, 0);
            if (scoAlt0 != null && connection.setInterface(scoAlt0)) {
                scoAltHardwareApplied = false;
                Logger.i(TAG, "parked SCO at alt=0 iface=" + scoInterfaceId);
            }
        }
    }

    /**
     * 把当前 SCO 等时端点配置回调给监听者。
     *
     * <p>若当前硬件仍停在 alt=0（空闲省带宽状态），先不上报直到 {@link #setScoInterfaceActive(boolean)}
     * 切换至工作 alt。
     */
    public void publishScoTransportConfig() {
        ScoTransportListener listener = scoTransportListener;
        if (listener == null || transportMode != TransportMode.RAW_USB || rawProtocol != RawUsbProtocol.USB_HCI) {
            return;
        }
        if (!scoAltHardwareApplied) {
            return;
        }
        UsbDeviceConnection connection = currentConnection;
        UsbInterface scoInterface = rawScoInterface;
        UsbEndpoint scoIn = rawScoInEndpoint;
        UsbEndpoint scoOut = rawScoOutEndpoint;
        if (connection == null || scoInterface == null || scoIn == null || scoOut == null) {
            return;
        }
        int fd = connection.getFileDescriptor();
        if (fd < 0) {
            return;
        }
        listener.onScoTransportReady(fd, scoInterface.getId(), scoInterface.getAlternateSetting(),
                scoIn.getAddress(), scoOut.getAddress(), scoIn.getMaxPacketSize(), scoOut.getMaxPacketSize());
    }

    // ---------------- 日志与描述 ----------------

    void logScoEndpointBinding(String reason) {
        UsbEndpoint scoIn = rawScoInEndpoint;
        UsbEndpoint scoOut = rawScoOutEndpoint;
        UsbInterface scoInterface = rawScoInterface;
        int scoAlt = scoInterface == null ? -1 : scoInterface.getAlternateSetting();
        if (scoIn != null) {
            Logger.i(TAG, reason + " using " + RawUsbLog.describeEndpoint(scoIn) + " for SCO Data In alt=" + scoAlt);
        }
        if (scoOut != null) {
            Logger.i(TAG, reason + " using " + RawUsbLog.describeEndpoint(scoOut) + " for SCO Data Out alt=" + scoAlt);
        }
    }
}
