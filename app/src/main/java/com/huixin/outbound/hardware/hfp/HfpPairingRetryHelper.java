package com.huixin.outbound.hardware.hfp;

import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.util.Logger;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * HFP 配对交互保护窗口与瞬态忙/陈旧密钥软重试调度器。
 */
final class HfpPairingRetryHelper {

    private static final String TAG = "HfpBridge";
    private static final int MAX_SOFT_RETRY_ATTEMPTS = 4;
    private static final long SOFT_RETRY_BASE_DELAY_MS = 1200L;
    private static final long PAIRING_INTERACTION_SUPPRESS_MS = 30_000L;

    interface Host {
        boolean isUsbTransportReady();

        boolean isDiscoveryRunning();

        boolean isDiscoveryDesired();

        HfpBridgeController.ResultCallback pendingDiscoveryCallback();

        int lastStage();

        void applyPersistedPeerConfig();

        void startDiscovery(HfpBridgeController.ResultCallback callback);
    }

    private final Object stateLock;
    private final SecurePrefsManager prefs;
    private final ScheduledExecutorService scheduler;
    private final Host host;

    private volatile boolean bondingInProgress;
    private volatile long lastPairingInteractionAtMs;
    private int softRetryAttempts;
    private ScheduledFuture<?> softRetryFuture;
    private ScheduledFuture<?> initReplayFuture;

    HfpPairingRetryHelper(Object stateLock, SecurePrefsManager prefs,
                          ScheduledExecutorService scheduler, Host host) {
        this.stateLock = stateLock;
        this.prefs = prefs;
        this.scheduler = scheduler;
        this.host = host;
    }

    void reset() {
        softRetryAttempts = 0;
        bondingInProgress = false;
        lastPairingInteractionAtMs = 0L;
        cancelPending();
    }

    void cancelPending() {
        cancelFuture(softRetryFuture);
        softRetryFuture = null;
        cancelFuture(initReplayFuture);
        initReplayFuture = null;
    }

    void onUnbound() {
        bondingInProgress = false;
        softRetryAttempts = 0;
        cancelPending();
    }

    boolean isPairingInteractionActive() {
        long age = lastPairingInteractionAtMs <= 0L
                ? Long.MAX_VALUE : System.currentTimeMillis() - lastPairingInteractionAtMs;
        if (bondingInProgress && age > PAIRING_INTERACTION_SUPPRESS_MS) {
            bondingInProgress = false;
            Logger.w(TAG, "clear stale bonding flag ageMs=" + age);
        }
        return bondingInProgress || age < PAIRING_INTERACTION_SUPPRESS_MS;
    }

    void handleStatusSideEffects(int stage, String message, boolean connected) {
        long now = System.currentTimeMillis();
        if (isPairingSignal(message)) {
            lastPairingInteractionAtMs = now;
            if (stage == HfpNativeEvent.Stage.PAIRING) {
                bondingInProgress = true;
            }
        }
        if (isPairingTerminalSignal(message)) {
            bondingInProgress = false;
        }
        if (connected || stage == HfpNativeEvent.Stage.ACL_CONNECTED) {
            softRetryAttempts = 0;
            cancelPending();
        }
        if (message.contains("transient busy(0x0C)") || message.contains("stale bond context cleared")) {
            scheduleSoftPairingRetry(message);
            return;
        }
        if (connected) {
            return;
        }
        boolean initComplete = message.contains("HFP init command sequence complete")
                || message.contains("discoverable/passive mode enabled")
                || message.contains("init ack timeout");
        if (!initComplete) {
            return;
        }
        String mac = prefs.getBoundMac();
        if (mac.isEmpty()) {
            if (host.isDiscoveryDesired() && !host.isDiscoveryRunning()) {
                final HfpBridgeController.ResultCallback cb = host.pendingDiscoveryCallback();
                scheduler.execute(() -> {
                    if (host.isUsbTransportReady() && prefs.getBoundMac().isEmpty()
                            && host.isDiscoveryDesired() && !host.isDiscoveryRunning()) {
                        host.startDiscovery(cb);
                    }
                });
            }
            return;
        }
        if (message.contains("init ack timeout")) {
            scheduler.execute(() -> {
                if (host.isUsbTransportReady() && !prefs.getBoundMac().isEmpty()
                        && host.lastStage() < HfpNativeEvent.Stage.ACL_CONNECTED) {
                    host.applyPersistedPeerConfig();
                }
            });
            return;
        }
        // 原生 finishInitSequence 会在 connectRequestPending_ 为真时主动发起 Create Connection；
        // 仅在 1.8s 后仍停留在 USB_READY（说明绑定配置尚未入栈）时兜底补发一次，避免重复下发。
        synchronized (stateLock) {
            cancelFuture(initReplayFuture);
            initReplayFuture = scheduler.schedule(() -> {
                synchronized (stateLock) {
                    initReplayFuture = null;
                }
                if (host.isUsbTransportReady() && !prefs.getBoundMac().isEmpty()
                        && host.lastStage() == HfpNativeEvent.Stage.USB_READY) {
                    Logger.i(TAG, "init complete still USB_READY, replay bound peer");
                    host.applyPersistedPeerConfig();
                }
            }, 1800L, TimeUnit.MILLISECONDS);
        }
    }

    private void scheduleSoftPairingRetry(String trigger) {
        synchronized (stateLock) {
            if (!host.isUsbTransportReady() || prefs.getBoundMac().isEmpty()
                    || softRetryAttempts >= MAX_SOFT_RETRY_ATTEMPTS) {
                return;
            }
            softRetryAttempts++;
            final int attempt = softRetryAttempts;
            long delayMs = SOFT_RETRY_BASE_DELAY_MS * Math.min(attempt, 4);
            cancelFuture(softRetryFuture);
            softRetryFuture = scheduler.schedule(() -> {
                synchronized (stateLock) {
                    softRetryFuture = null;
                }
                if (!host.isUsbTransportReady() || prefs.getBoundMac().isEmpty()
                        || host.lastStage() >= HfpNativeEvent.Stage.ACL_CONNECTED) {
                    return;
                }
                Logger.i(TAG, "soft pairing retry attempt=" + attempt + " trigger=" + trigger);
                host.applyPersistedPeerConfig();
            }, delayMs, TimeUnit.MILLISECONDS);
        }
    }

    private static boolean isPairingSignal(String message) {
        return message.contains("incoming ACL connection request")
                || message.contains("user confirmation request")
                || message.contains("io capability request")
                || message.contains("link key request")
                || message.contains("create connection command accepted")
                || message.contains("authentication requested command accepted")
                || message.contains("set connection encryption command accepted")
                || message.contains("request ACL encryption before RFCOMM connect")
                || message.contains("cached link key found");
    }

    private static boolean isPairingTerminalSignal(String message) {
        return message.contains("authentication complete")
                || message.contains("simple pairing complete")
                || message.contains("HFP service level connection established")
                || message.contains("ACL disconnected")
                || message.contains("authentication failed")
                || message.contains("simple pairing failed")
                || message.contains("auth failed");
    }

    private static void cancelFuture(ScheduledFuture<?> future) {
        if (future != null) {
            future.cancel(false);
        }
    }
}
