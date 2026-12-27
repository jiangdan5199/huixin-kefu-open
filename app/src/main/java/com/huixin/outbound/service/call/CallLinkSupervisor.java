package com.huixin.outbound.service.call;

import android.content.Context;

import com.huixin.outbound.hardware.hfp.HfpBridgeController;
import com.huixin.outbound.hardware.hfp.HfpNativeEvent;
import com.huixin.outbound.hardware.hfp.NativeHfpStackBridge;
import com.huixin.outbound.hardware.hfp.RawUsbTransport;
import com.huixin.outbound.hardware.hfp.UsbBtDongleManager;
import com.huixin.outbound.util.Logger;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 链路恢复监督与 SCO 传输门控（bootstrap / init-timeout / pairing 抑制 / SCO gate）。
 *
 * <p>职责：
 * 1) 每 4 秒在后台线程评估一次 USB 与 HFP 链路，带「通话保护」「配对保护」「链路仍在推进」「退避间隔」保护；
 * 2) 门控 {@code UsbScoIsoTransport}：在 {@code HFP_SLC} 建链前保持关闭，避免固件下载/配对期间提前发起 ISO URB；
 * 3) HFP SLC 建链后安排一次性 {@code AT+VGM=9} 增益下调，缓解手机侧 CVSD 编码过载；
 * 4) 识别远端挂断导致的 {@code SCO disconnected reason=19} 窗口，避免触发无效重连。
 */
final class CallLinkSupervisor {

    private static final String TAG = "CallLinkSupervisor";
    private static final long CHECK_INTERVAL_MS = 4000L;
    private static final long ACTIVE_SCO_CHECK_INTERVAL_MS = 1500L;
    private static final long SCO_ZERO_RX_GRACE_MS = 2500L;
    private static final long USB_BOOTSTRAP_INTERVAL_MS = 8000L;
    private static final long HFP_INIT_TIMEOUT_MS = 18_000L;
    private static final long STACK_INIT_GRACE_MS = 25_000L;
    private static final long STAGE_STALL_MS = 45_000L;
    private static final long RECOVERY_MIN_INTERVAL_MS = 18_000L;
    private static final long RECOVERY_MAX_INTERVAL_MS = 120_000L;
    private static final long SCO_RECOVERY_MIN_INTERVAL_MS = 6000L;
    private static final long SCO_REASON19_SUPPRESS_MS = 15_000L;
    private static final int AG_MIC_GAIN_LEVEL = 9;

    private static final class PendingScoConfig {
        final int fileDescriptor;
        final int interfaceNumber;
        final int alternateSetting;
        final int inEndpointAddress;
        final int outEndpointAddress;
        final int inMaxPacketSize;
        final int outMaxPacketSize;

        PendingScoConfig(int fileDescriptor, int interfaceNumber, int alternateSetting,
                         int inEndpointAddress, int outEndpointAddress,
                         int inMaxPacketSize, int outMaxPacketSize) {
            this.fileDescriptor = fileDescriptor;
            this.interfaceNumber = interfaceNumber;
            this.alternateSetting = alternateSetting;
            this.inEndpointAddress = inEndpointAddress;
            this.outEndpointAddress = outEndpointAddress;
            this.inMaxPacketSize = inMaxPacketSize;
            this.outMaxPacketSize = outMaxPacketSize;
        }
    }

    private final Context appContext;
    private final HfpBridgeController hfpController;
    private final RawUsbTransport usbTransport;
    private final Object scoGateLock = new Object();

    private long lastCheckAtMs;
    private long lastRecoveryAtMs;
    private long lastScoRecoveryAtMs;
    private int zeroRxRecoveryAttempts;
    private long lastUsbBootstrapAtMs;
    private long usbConnectedAtMs;
    private int recoveryAttempts;

    private volatile boolean scoTransportGateOpen;
    private volatile boolean micGainReducedForAcl;
    private volatile long lastScoReason19AtMs;
    private PendingScoConfig pendingScoConfig;

    CallLinkSupervisor(Context appContext, HfpBridgeController hfpController, RawUsbTransport usbTransport) {
        this.appContext = appContext;
        this.hfpController = hfpController;
        this.usbTransport = usbTransport;
    }

    void onScoTransportReady(int fileDescriptor, int interfaceNumber, int alternateSetting,
                              int inEndpointAddress, int outEndpointAddress,
                              int inMaxPacketSize, int outMaxPacketSize) {
        NativeHfpStackBridge bridge = hfpController.bridge();
        if (bridge != null) {
            bridge.setScoTransportPayloadLimit(usbTransport.getScoPayloadCapacityHint());
        }
        synchronized (scoGateLock) {
            pendingScoConfig = new PendingScoConfig(fileDescriptor, interfaceNumber, alternateSetting,
                    inEndpointAddress, outEndpointAddress, inMaxPacketSize, outMaxPacketSize);
            if (!scoTransportGateOpen) {
                Logger.i(TAG, "defer native SCO transport until HFP SLC ready");
                return;
            }
        }
        flushPendingScoTransport();
    }

    void onScoTransportStopped(String reason) {
        synchronized (scoGateLock) {
            if ("closed".equals(reason) || "reopen".equals(reason)
                    || "device_disconnected".equals(reason)
                    || (reason != null && reason.startsWith("read_"))) {
                pendingScoConfig = null;
                scoTransportGateOpen = false;
                micGainReducedForAcl = false;
            }
        }
        usbTransport.setUseNativeScoTransport(false);
        hfpController.stopScoTransport(reason);
    }

    void onUsbDetachedOrBroken() {
        synchronized (scoGateLock) {
            scoTransportGateOpen = false;
            micGainReducedForAcl = false;
            pendingScoConfig = null;
            lastScoReason19AtMs = 0L;
            usbConnectedAtMs = 0L;
        }
    }

    void onHfpStatusEvent(HfpBridgeController.State state, ScheduledExecutorService executor) {
        if (state == null) {
            return;
        }
        String message = state.message == null ? "" : state.message;
        if (message.contains("SCO disconnected") && message.contains("reason=19")) {
            lastScoReason19AtMs = System.currentTimeMillis();
        }
        if (state.hfpConnected) {
            recoveryAttempts = 0;
            boolean shouldActivateScoAlt = state.stage == HfpNativeEvent.Stage.SCO_ACTIVE
                    || message.contains("SCO audio link active")
                    || message.contains("incoming_ringing")
                    || message.contains("outgoing_dialing")
                    || message.contains("outgoing_alerting")
                    || message.contains("call state active");
            boolean shouldParkScoAlt = message.contains("call state idle");
            boolean shouldFlush = false;
            boolean shouldReduceMicGain = false;
            synchronized (scoGateLock) {
                if (!scoTransportGateOpen) {
                    scoTransportGateOpen = true;
                    shouldFlush = pendingScoConfig != null;
                }
                if (!micGainReducedForAcl) {
                    micGainReducedForAcl = true;
                    shouldReduceMicGain = true;
                }
            }
            if (executor != null) {
                if (shouldActivateScoAlt) {
                    executor.execute(() -> usbTransport.setScoInterfaceActive(true));
                } else if (shouldParkScoAlt && !hfpController.isScoLinkOpen()) {
                    executor.execute(() -> usbTransport.setScoInterfaceActive(false));
                }
            }
            if (shouldFlush) {
                flushPendingScoTransport();
            }
            if (shouldReduceMicGain && executor != null) {
                executor.schedule(() -> {
                    if (hfpController.isHfpReady()) {
                        String err = hfpController.sendAtCommandChecked("AT+VGM=" + AG_MIC_GAIN_LEVEL + "\r");
                        if (err == null) {
                            Logger.i(TAG, "reduced AG mic gain via AT+VGM=" + AG_MIC_GAIN_LEVEL);
                        } else {
                            Logger.w(TAG, "skip AT+VGM=" + AG_MIC_GAIN_LEVEL + ": " + err);
                        }
                    }
                }, 300L, TimeUnit.MILLISECONDS);
            }
            return;
        }
        if (message.contains("native SCO transport failed")) {
            usbTransport.setUseNativeScoTransport(false);
        }
        if (message.contains("ACL disconnected")
                || (state.stage == HfpNativeEvent.Stage.ERROR && !state.hfpConnected)) {
            boolean wasOpen;
            synchronized (scoGateLock) {
                wasOpen = scoTransportGateOpen;
                scoTransportGateOpen = false;
                micGainReducedForAcl = false;
            }
            if (wasOpen) {
                usbTransport.setUseNativeScoTransport(false);
                hfpController.stopScoTransport("acl_lost");
            }
            if (executor != null) {
                executor.execute(() -> usbTransport.setScoInterfaceActive(false));
            }
        }
    }

    private void flushPendingScoTransport() {
        PendingScoConfig config;
        synchronized (scoGateLock) {
            if (!scoTransportGateOpen || pendingScoConfig == null) {
                return;
            }
            config = pendingScoConfig;
        }
        usbTransport.setUseNativeScoTransport(true);
        NativeHfpStackBridge bridge = hfpController.bridge();
        if (bridge != null) {
            bridge.setScoTransportPayloadLimit(usbTransport.getScoPayloadCapacityHint());
        }
        hfpController.updateScoTransport(config.fileDescriptor, config.interfaceNumber,
                config.alternateSetting, config.inEndpointAddress, config.outEndpointAddress,
                config.inMaxPacketSize, config.outMaxPacketSize);
    }

    /**
     * 评估一次链路状态（必须在后台线程调用）。
     */
    void supervise(boolean callActive, long connectedAtMs) {
        long now = System.currentTimeMillis();
        boolean scoLinkOpen = hfpController.isScoLinkOpen();
        long intervalMs = (callActive && scoLinkOpen)
                ? ACTIVE_SCO_CHECK_INTERVAL_MS : CHECK_INTERVAL_MS;
        if (now - lastCheckAtMs < intervalMs) {
            return;
        }
        lastCheckAtMs = now;

        UsbBtDongleManager dongle = UsbBtDongleManager.getInstance(appContext);
        // 先校正真实拔插状态：部分 ROM 不派发 USB_DEVICE_DETACHED，缓存会停在 CONNECTED
        dongle.refreshState();
        if (dongle.getState() != UsbBtDongleManager.STATE_CONNECTED) {
            usbConnectedAtMs = 0L;
            if (now - lastUsbBootstrapAtMs > USB_BOOTSTRAP_INTERVAL_MS) {
                lastUsbBootstrapAtMs = now;
                dongle.start();
            }
            return;
        }
        if (usbConnectedAtMs <= 0L) {
            usbConnectedAtMs = now;
        }

        HfpBridgeController.State state = hfpController.currentState();
        if (!state.hfpConnected) {
            // 未绑定目标手机时，链路本来就该停在「等待手机连上来」的被动态；
            // 原生在这期间会自己重启 Inquiry，这里再叠加软重连只会刷日志、打断搜索。
            if (state.boundMac == null || state.boundMac.isEmpty()) {
                recoveryAttempts = 0;
                return;
            }
            if (hfpController.isPairingInteractionActive()) {
                return;
            }
            long elapsed = now - usbConnectedAtMs;
            if (state.stage == HfpNativeEvent.Stage.STACK_INIT && elapsed < STACK_INIT_GRACE_MS) {
                return;
            }
            long progressAge = hfpController.getLastStageChangeAtMs() <= 0L
                    ? Long.MAX_VALUE : now - hfpController.getLastStageChangeAtMs();
            long interval = Math.min(RECOVERY_MAX_INTERVAL_MS,
                    RECOVERY_MIN_INTERVAL_MS * (recoveryAttempts + 1L));
            if (elapsed > HFP_INIT_TIMEOUT_MS && !callActive
                    && progressAge > STAGE_STALL_MS
                    && now - lastRecoveryAtMs > interval) {
                lastRecoveryAtMs = now;
                recoveryAttempts++;
                Logger.w(TAG, "hfp link stalled stage=" + state.stageName()
                        + " elapsed=" + elapsed + "ms attempt=" + recoveryAttempts
                        + " interval=" + interval + "ms, soft reconnect");
                if (state.stage >= HfpNativeEvent.Stage.ACL_CONNECTED
                        && state.stage < HfpNativeEvent.Stage.HFP_SLC) {
                    hfpController.forceControlLinkReconnect("hfp_slc_stalled");
                } else {
                    hfpController.applyPersistedPeerConfig();
                }
            }
            return;
        }
        recoveryAttempts = 0;

        if (callActive && connectedAtMs > 0L
                && !scoLinkOpen
                && now - connectedAtMs > 1500L
                && now - lastScoReason19AtMs > SCO_REASON19_SUPPRESS_MS
                && now - lastScoRecoveryAtMs > SCO_RECOVERY_MIN_INTERVAL_MS) {
            lastScoRecoveryAtMs = now;
            zeroRxRecoveryAttempts = 0;
            Logger.w(TAG, "sco dropped during call, force sco reconnect");
            hfpController.forceScoReconnect("sco_dropped");
            return;
        }
        if (callActive && scoLinkOpen && state.stage != HfpNativeEvent.Stage.ERROR) {
            long rxFrames = hfpController.getScoRxAudioFrames();
            long scoSince = hfpController.getScoActiveSinceMs();
            if (rxFrames > 0L || scoSince <= 0L) {
                zeroRxRecoveryAttempts = 0;
                return;
            }
            long silentScoMs = now - scoSince;
            if (silentScoMs >= SCO_ZERO_RX_GRACE_MS && now - lastScoRecoveryAtMs >= SCO_RECOVERY_MIN_INTERVAL_MS) {
                lastScoRecoveryAtMs = now;
                int attempt = zeroRxRecoveryAttempts++;
                hfpController.resetScoRxProbeWindow();
                if (attempt <= 1) {
                    Logger.w(TAG, "SCO active " + silentScoMs + "ms with 0 RX frames, recover USB SCO alt attempt=" + attempt);
                    usbTransport.recoverScoAltOnZeroRxAsync(attempt);
                } else if (attempt == 2) {
                    Logger.w(TAG, "SCO still 0 RX after USB alt recovery, forceScoReconnect");
                    hfpController.forceScoReconnect("zero_sco_rx");
                } else {
                    Logger.w(TAG, "SCO 0 RX persisted beyond attempt=" + attempt + ", cycle reconnect & reset probe");
                    zeroRxRecoveryAttempts = 0;
                    hfpController.forceScoReconnect("zero_sco_rx_persistent");
                }
            }
        } else {
            zeroRxRecoveryAttempts = 0;
        }
    }
}
