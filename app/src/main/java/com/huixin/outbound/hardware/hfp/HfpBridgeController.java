package com.huixin.outbound.hardware.hfp;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.service.call.CallController;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * HFP 控制面：目标手机 MAC 绑定/解绑、广播名、允许发现、AT 指令与链路状态。
 *
 * <p>本类持有原生协议栈实例，并把原生事件翻译为可观察状态；USB 读写循环由
 * {@link RawUsbTransport} 驱动并回调本类。
 */
public class HfpBridgeController {

    private static final String TAG = "HfpBridge";

    /** 协议栈初始化期间推迟搜索的重试策略。 */
    private static final long DISCOVERY_RETRY_DELAY_MS = 1500L;
    private static final int DISCOVERY_MAX_RETRY = 8;

    private static final String FIRMWARE_ASSET = "firmware/realtek/rtl8761bu_fw";
    private static final String CONFIG_ASSET = "firmware/realtek/rtl8761bu_config";
    /**
     * 原生栈固定使用的传统 PIN 占位值：配对走 SSP（安全简单配对），收到传统 PIN 请求会直接拒绝，
     * 因此界面上不再需要用户输入 PIN。
     */
    private static final String LEGACY_PIN = "0000";

    private static volatile HfpBridgeController instance;

    /** 同步有序状态监听：后台线程即时回调，不会因 LiveData.postValue() 覆盖而丢事件。 */
    public interface StatusListener {
        void onStatusEvent(@NonNull State state);
    }

    private final Context appContext;
    private final SecurePrefsManager prefs;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "hx-hfp-ctrl");
        thread.setDaemon(true);
        return thread;
    });
    private final Object stateLock = new Object();
    private final Object nativeLock = new Object();
    private final Object firmwareLock = new Object();
    private final List<StatusListener> statusListeners = new CopyOnWriteArrayList<>();
    private final MutableLiveData<State> stateLiveData = new MutableLiveData<>(State.idle());
    private final HfpLocalDeviceFilter deviceFilter;
    private final HfpDiscoveryStore discoveryStore;
    private final HfpPairingRetryHelper pairingRetryHelper;
    private final HfpLinkStateTracker linkStateTracker = new HfpLinkStateTracker();

    private volatile NativeHfpStackBridge nativeBridge;
    private volatile boolean firmwareLoaded;
    private volatile int lastStage = HfpNativeEvent.Stage.IDLE;
    private volatile long lastStageChangeAtMs;
    private volatile long scoActiveSinceMs;
    private final AtomicLong scoRxAudioFrames = new AtomicLong();
    private volatile boolean scoLinkOpen;
    private volatile boolean callLinkRegistered;
    /** USB 传输（原始端点 + 读循环）是否就绪；未就绪时不允许触发原生搜索。 */
    private volatile boolean usbTransportReady;
    /** 未绑定场景下是否希望在初始化完成后自动进入搜索。 */
    private volatile boolean discoveryDesired;
    /** 搜索是否真实启动（原生已下发 HCI Inquiry）。 */
    private volatile boolean discoveryRunning;
    private volatile ResultCallback pendingDiscoveryCallback;
    private int discoveryRetryCount;
    private ScheduledFuture<?> discoveryRetryFuture;

    private HfpBridgeController(Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = SecurePrefsManager.get(appContext);
        this.deviceFilter = new HfpLocalDeviceFilter(appContext);
        this.discoveryStore = new HfpDiscoveryStore(deviceFilter);
        this.pairingRetryHelper = new HfpPairingRetryHelper(
                stateLock, prefs, scheduler, new HfpPairingRetryHelper.Host() {
            @Override
            public boolean isUsbTransportReady() {
                return usbTransportReady;
            }

            @Override
            public boolean isDiscoveryRunning() {
                return discoveryRunning;
            }

            @Override
            public boolean isDiscoveryDesired() {
                return discoveryDesired;
            }

            @Override
            public ResultCallback pendingDiscoveryCallback() {
                return pendingDiscoveryCallback;
            }

            @Override
            public int lastStage() {
                return lastStage;
            }

            @Override
            public void applyPersistedPeerConfig() {
                HfpBridgeController.this.applyPersistedPeerConfig();
            }

            @Override
            public void startDiscovery(ResultCallback callback) {
                HfpBridgeController.this.startDiscovery(callback);
            }
        });
    }

    public static HfpBridgeController get(Context context) {
        if (instance == null) {
            synchronized (HfpBridgeController.class) {
                if (instance == null) {
                    instance = new HfpBridgeController(context);
                }
            }
        }
        return instance;
    }

    /** 链路状态快照。 */
    public static final class State {
        public final int stage;
        public final String message;
        public final String boundMac;
        public final boolean hfpConnected;

        State(int stage, String message, String boundMac, boolean hfpConnected) {
            this.stage = stage;
            this.message = message == null ? "" : message;
            this.boundMac = boundMac == null ? "" : boundMac;
            this.hfpConnected = hfpConnected;
        }

        static State idle() {
            return new State(HfpNativeEvent.Stage.IDLE, "", "", false);
        }

        public String stageName() {
            return HfpNativeEvent.Stage.name(stage);
        }

        /** 适配器已就绪（可读写 HCI），但可能还没连上手机。 */
        public boolean adapterReady() {
            return HfpNativeEvent.Stage.isAdapterReady(stage);
        }

        public boolean searching() {
            return HfpNativeEvent.Stage.isSearching(stage);
        }

        public boolean connecting() {
            return HfpNativeEvent.Stage.isLinkProgress(stage);
        }

        /**
         * 面向界面的链路一句话状态：任何位置都必须通过它取文案，
         * 避免各页面各自判断导致「插入即已连接」这类误报。
         */
        public String linkText() {
            return HfpLinkStateTracker.formatLinkText(stage, hfpConnected, boundMac);
        }
    }

    public void addStatusListener(StatusListener listener) {
        if (listener != null && !statusListeners.contains(listener)) {
            statusListeners.add(listener);
        }
    }

    public void removeStatusListener(StatusListener listener) {
        statusListeners.remove(listener);
    }

    public LiveData<State> observeState() {
        return stateLiveData;
    }

    public State currentState() {
        State state = stateLiveData.getValue();
        return state == null ? State.idle() : state;
    }

    public boolean isHfpReady() {
        return linkStateTracker.isHfpConnected();
    }

    public boolean isPeerPhoneBusy() {
        return linkStateTracker.isPeerPhoneBusy();
    }

    public String getBoundMac() {
        return prefs.getBoundMac();
    }

    /** 适配器广播名（目标手机在蓝牙列表里看到的名字）。 */
    public String getLocalName() {
        return prefs.getLocalName();
    }

    /** 懒创建原生引擎实例（确保 filesDir 先创建，使链接密钥持久化可用）。 */
    @Nullable
    public NativeHfpStackBridge bridge() {
        NativeHfpStackBridge local = nativeBridge;
        if (local == null) {
            synchronized (nativeLock) {
                if (nativeBridge == null) {
                    File filesDir = appContext.getFilesDir();
                    if (filesDir != null && !filesDir.exists() && !filesDir.mkdirs()) {
                        Logger.w(TAG, "create filesDir failed: " + filesDir.getAbsolutePath());
                    }
                    nativeBridge = new NativeHfpStackBridge();
                }
                local = nativeBridge;
            }
        }
        return local;
    }

    /** USB 传输就绪（由 RawUsbTransport 回调）。 */
    public void onUsbTransportReady(int fileDescriptor, int vendorId, int productId) {
        if (bridge() == null) {
            return;
        }
        // 必须先把固件落到原生栈，再让原生做 queueStackInit；否则 Realtek 补丁会被跳过。
        // IO 线程池是多线程的，异步预加载与传输就绪可能并发，这里同步兜底保证顺序。
        ensureFirmwareLoadedBlocking();
        synchronized (stateLock) {
            usbTransportReady = true;
            discoveryRunning = false;
            discoveryRetryCount = 0;
            discoveryDesired = prefs.getBoundMac().isEmpty();
            pairingRetryHelper.reset();
            linkStateTracker.reset();
            scoActiveSinceMs = 0L;
            scoRxAudioFrames.set(0L);
            scoLinkOpen = false;
            cancelDiscoveryRetry("usb_ready");
        }
        // 先落「设置里的广播名」再初始化：原生的初始化序列用缓存的 localName_ 下发
        // Write Local Name，顺序反了就会先广播默认名（HuixinKefu），目标手机上看到的
        // 名字与设置不一致。名称唯一来源是设置项，与搜索到的设备名无关。
        List<HfpNativeEvent> nameEvents;
        List<HfpNativeEvent> readyEvents;
        synchronized (nativeLock) {
            NativeHfpStackBridge lockedBridge = nativeBridge;
            if (lockedBridge == null) {
                return;
            }
            nameEvents = lockedBridge.setLocalName(prefs.getLocalName());
            readyEvents = lockedBridge.onUsbTransportReady(fileDescriptor, vendorId, productId);
        }
        dispatch(nameEvents);
        dispatch(readyEvents);
        autoConnectOrSearch();
    }

    /** USB 传输已关闭（适配器拔出 / 传输失败）：作废搜索状态并停止重试。 */
    public void onUsbTransportClosed(String reason) {
        synchronized (stateLock) {
            usbTransportReady = false;
            discoveryDesired = false;
            discoveryRunning = false;
            discoveryRetryCount = 0;
            pendingDiscoveryCallback = null;
            pairingRetryHelper.reset();
            linkStateTracker.reset();
            scoActiveSinceMs = 0L;
            scoRxAudioFrames.set(0L);
            scoLinkOpen = false;
            cancelDiscoveryRetry("transport_closed:" + reason);
        }
        synchronized (nativeLock) {
            NativeHfpStackBridge lockedBridge = nativeBridge;
            if (lockedBridge != null) {
                lockedBridge.onUsbTransportDisconnected();
            }
        }
        clearDiscovered();
        publishState(HfpNativeEvent.Stage.IDLE, "USB 适配器已断开（" + reason + "）");
    }

    /** 是否正在配对或处于刚发生配对交互的保护窗口内（用于抑制监督器误重连）。 */
    public boolean isPairingInteractionActive() {
        return pairingRetryHelper.isPairingInteractionActive();
    }

    public boolean isUsbTransportReady() {
        return usbTransportReady;
    }

    public boolean isDiscoveryRunning() {
        return discoveryRunning;
    }

    /**
     * 预加载 Realtek 固件（对齐参考实现：服务创建时即下发，早于 USB 传输就绪）。
     *
     * <p>若等到 USB 就绪后才加载，原生栈在 queueStackInit 时固件为空，会跳过 Realtek 补丁，
     * 导致适配器无法正常初始化。
     */
    public void preloadFirmware() {
        ensureFirmwareLoaded();
    }

    /** 载入 assets 中的 Realtek 固件与配置并下发到原生栈（异步预加载）。 */
    public void ensureFirmwareLoaded() {
        if (firmwareLoaded) {
            return;
        }
        AppExecutors.io().execute(this::ensureFirmwareLoadedBlocking);
    }

    /** 同步版本：在 USB 传输就绪前调用，确保原生初始化时固件已在栈内。 */
    private void ensureFirmwareLoadedBlocking() {
        synchronized (firmwareLock) {
            if (firmwareLoaded) {
                return;
            }
            byte[] firmware = readAsset(FIRMWARE_ASSET);
            byte[] config = readAsset(CONFIG_ASSET);
            if (firmware == null || firmware.length == 0) {
                Logger.e(TAG, "firmware asset missing: " + FIRMWARE_ASSET);
                return;
            }
            if (bridge() == null) {
                return;
            }
            Logger.i(TAG, "load realtek firmware bytes=" + firmware.length
                    + " config=" + (config == null ? 0 : config.length));
            List<HfpNativeEvent> events;
            synchronized (nativeLock) {
                NativeHfpStackBridge lockedBridge = nativeBridge;
                if (lockedBridge == null) {
                    return;
                }
                events = lockedBridge.setRealtekFirmware(firmware, config == null ? new byte[0] : config);
                firmwareLoaded = true;
            }
            dispatch(events);
        }
    }

    /** 绑定目标手机 MAC 并持久化，随后立即发起连接。 */
    public void bindPeer(String mac, ResultCallback callback) {
        String normalized = mac == null ? "" : mac.trim().toUpperCase(Locale.US);
        if (normalized.isEmpty()) {
            notify(callback, false, "请选择或输入目标手机 MAC 地址");
            return;
        }
        if (!HfpLocalDeviceFilter.isBindableMac(normalized)) {
            notify(callback, false, "MAC 格式不对：应为 AA:BB:CC:DD:EE:FF");
            return;
        }
        // 注意：绑定只写目标 MAC。适配器广播名（localName）唯一来源是设置项，
        // 绑定搜索到的设备时【绝不】把设备广播名写进来，否则目标手机上看到的
        // 名字会变成「某台手机的蓝牙名」，而不是设置里配置的名称。
        prefs.setBoundMac(normalized);
        applyPersistedPeerConfig();
        notify(callback, true, "已绑定 " + normalized + "，正在建立 HFP 链路…");
    }

    /** 保存并立即应用适配器广播名（名称只从设置来，不从搜索结果来）。 */
    public void applyLocalName(String name, ResultCallback callback) {
        String normalized = name == null ? "" : name.trim();
        if (normalized.isEmpty()) {
            notify(callback, false, "蓝牙名称不能为空");
            return;
        }
        prefs.setLocalName(normalized);
        if (bridge() == null) {
            notify(callback, false, "原生栈未就绪");
            return;
        }
        List<HfpNativeEvent> events;
        synchronized (nativeLock) {
            NativeHfpStackBridge lockedBridge = nativeBridge;
            if (lockedBridge == null) {
                notify(callback, false, "原生栈未就绪");
                return;
            }
            events = lockedBridge.setLocalName(normalized);
        }
        dispatch(events);
        publishState(currentState().stage, "蓝牙名称已更新为「" + normalized + "」");
        notify(callback, true, "已保存并重置广播名：「" + normalized + "」，目标手机重新搜索即可看到");
    }

    /** 绑定搜索列表中的设备（一步完成「绑定 + 连接」）。 */
    public void bindDiscovered(String mac, ResultCallback callback) {
        bindPeer(mac, callback);
    }

    public void unbindPeer(ResultCallback callback) {
        prefs.setBoundMac("");
        List<HfpNativeEvent> events = Collections.emptyList();
        synchronized (nativeLock) {
            NativeHfpStackBridge lockedBridge = nativeBridge;
            if (lockedBridge != null) {
                events = lockedBridge.clearPeerConfig();
            }
        }
        dispatch(events);
        cancelDiscoveryRetry("unbound");
        discoveryDesired = usbTransportReady;
        discoveryRunning = false;
        pairingRetryHelper.onUnbound();
        clearDiscovered();
        publishState(HfpNativeEvent.Stage.IDLE, "已解绑目标手机，等待新的配对指令");
        if (usbTransportReady) {
            startDiscovery(null);
        }
        notify(callback, true, "已解绑并重启附近搜索，可在列表中重选或直接从手机蓝牙连入");
    }

    /**
     * 适配器就绪后的自动流程：已绑定目标手机 → 直接连接；未绑定 → 自动搜索附近设备。
     *
     * <p>与原项目一致：插入适配器后不需要手动点「搜索」，链路自己跑起来。
     */
    public void autoConnectOrSearch() {
        NativeHfpStackBridge bridge = bridge();
        if (bridge == null) {
            return;
        }
        if (!prefs.getBoundMac().isEmpty()) {
            discoveryDesired = false;
            applyPersistedPeerConfig();
            return;
        }
        discoveryDesired = true;
        startDiscovery(null);
    }

    public void applyPersistedPeerConfig() {
        if (bridge() == null) {
            return;
        }
        String mac = prefs.getBoundMac();
        if (mac.isEmpty()) {
            return;
        }
        List<HfpNativeEvent> nameEvents;
        List<HfpNativeEvent> peerEvents;
        synchronized (nativeLock) {
            NativeHfpStackBridge lockedBridge = nativeBridge;
            if (lockedBridge == null) {
                return;
            }
            nameEvents = lockedBridge.setLocalName(prefs.getLocalName());
            peerEvents = lockedBridge.setPeerConfig(mac, LEGACY_PIN);
        }
        dispatch(nameEvents);
        dispatch(peerEvents);
    }

    /**
     * 开始搜索附近蓝牙设备（结果通过 {@link #observeDiscovered()} 实时回传）。
     *
     * <p>原生栈在协议栈初始化（含 Realtek 固件补丁）期间会拒绝下发 Inquiry，只回
     * 「defer inquiry」而不排队重试。参考实现的做法是检查返回事件并定时重试，
     * 这里按同样策略处理，最多 {@link #DISCOVERY_MAX_RETRY} 次，避免界面永久停在「搜索中」。
     */
    public void startDiscovery(ResultCallback callback) {
        NativeHfpStackBridge bridge = bridge();
        if (bridge == null) {
            notify(callback, false, "原生栈未就绪");
            return;
        }
        if (!usbTransportReady) {
            notify(callback, false, "USB 蓝牙适配器未就绪，请先插入适配器");
            return;
        }
        discoveryDesired = true;
        if (callback != null) {
            pendingDiscoveryCallback = callback;
        }
        cancelDiscoveryRetry("restart");
        if (!discoveryRunning) {
            clearDiscovered();
        }
        List<HfpNativeEvent> events;
        synchronized (nativeLock) {
            NativeHfpStackBridge lockedBridge = nativeBridge;
            if (lockedBridge == null) {
                notify(callback, false, "原生栈未就绪");
                return;
            }
            events = lockedBridge.startDiscovery();
        }
        dispatch(events);

        boolean deferred = false;
        boolean started = false;
        for (HfpNativeEvent event : events) {
            if (event == null || !event.isStatus() || event.message == null) {
                continue;
            }
            String message = event.message;
            if (message.contains("defer inquiry") || message.contains("before stack init")) {
                deferred = true;
            }
            if (event.stage == HfpNativeEvent.Stage.INQUIRY
                    && (message.contains("start HCI inquiry")
                    || message.contains("inquiry command accepted")
                    || message.contains("status=0x12"))) {
                started = true;
            }
        }

        if (started) {
            discoveryRunning = true;
            discoveryRetryCount = 0;
            pendingDiscoveryCallback = null;
            notify(callback, true, "正在搜索附近蓝牙设备…");
            return;
        }
        discoveryRunning = false;
        if (deferred) {
            notify(callback, false, "协议栈初始化中，初始化完成后自动开始搜索…");
            scheduleDiscoveryRetry(callback, "stack_init");
        } else {
            notify(callback, false, "搜索启动失败，正在重试");
            scheduleDiscoveryRetry(callback, "not_started");
        }
    }

    /** 协议栈还在初始化时在后台线程定时重试。 */
    private void scheduleDiscoveryRetry(ResultCallback callback, String trigger) {
        synchronized (stateLock) {
            if (discoveryRetryCount >= DISCOVERY_MAX_RETRY) {
                Logger.w(TAG, "discovery retry exhausted trigger=" + trigger + " attempts=" + discoveryRetryCount);
                notify(callback, false, "搜索未能启动，请重新插拔适配器后重试");
                return;
            }
            discoveryRetryCount++;
            final int attempt = discoveryRetryCount;
            Logger.i(TAG, "schedule discovery retry trigger=" + trigger + " attempt=" + attempt);
            cancelFuture(discoveryRetryFuture);
            discoveryRetryFuture = scheduler.schedule(() -> {
                synchronized (stateLock) {
                    discoveryRetryFuture = null;
                }
                if (!usbTransportReady || !discoveryDesired || discoveryRunning) {
                    return;
                }
                startDiscovery(callback);
            }, DISCOVERY_RETRY_DELAY_MS, TimeUnit.MILLISECONDS);
        }
    }

    private void cancelDiscoveryRetry(String reason) {
        synchronized (stateLock) {
            if (discoveryRetryFuture != null) {
                discoveryRetryFuture.cancel(false);
                discoveryRetryFuture = null;
                Logger.i(TAG, "cancel discovery retry reason=" + reason);
            }
        }
    }

    private static void cancelFuture(@Nullable ScheduledFuture<?> future) {
        if (future != null) {
            future.cancel(false);
        }
    }

    /** 清空搜索结果列表。 */
    public void clearDiscovered() {
        discoveryStore.clearDiscovered();
    }

    /** 搜索到的设备列表（实时）。 */
    public LiveData<List<DiscoveredDevice>> observeDiscovered() {
        return discoveryStore.observeDiscovered();
    }

    /** 发送 HFP AT 指令（拨号 ATD<phone>; / 挂断 AT+CHUP）。 */
    public void sendAtCommand(String command) {
        sendAtCommandChecked(command);
    }

    /**
     * 发送 HFP AT 指令并返回是否真正入队下发；若被原生栈丢弃或链路未就绪，返回具体失败原因。
     */
    @Nullable
    public String sendAtCommandChecked(String command) {
        if (!usbTransportReady) {
            return "USB 蓝牙适配器未就绪";
        }
        List<HfpNativeEvent> events;
        synchronized (nativeLock) {
            NativeHfpStackBridge lockedBridge = nativeBridge;
            if (lockedBridge == null) {
                return "USB 蓝牙适配器未就绪";
            }
            events = lockedBridge.sendAtCommand(command);
        }
        dispatch(events);
        return HfpLinkStateTracker.checkAtDispatchError(events);
    }

    /**
     * 把 Java 侧探测到的 SCO 等时端点交给原生栈接管。
     *
     * <p>必须经本类 dispatch：原生返回的事件里可能带状态迁移与待发 HCI，
     * 直接在调用方丢弃会让 SCO 建链状态机停在中间态。
     */
    public void updateScoTransport(int fileDescriptor, int interfaceNumber, int alternateSetting,
                                   int inEndpointAddress, int outEndpointAddress,
                                   int inMaxPacketSize, int outMaxPacketSize) {
        List<HfpNativeEvent> events;
        synchronized (nativeLock) {
            NativeHfpStackBridge lockedBridge = nativeBridge;
            if (lockedBridge == null) {
                return;
            }
            events = lockedBridge.updateNativeScoTransport(fileDescriptor, interfaceNumber, alternateSetting,
                    inEndpointAddress, outEndpointAddress, inMaxPacketSize, outMaxPacketSize);
        }
        dispatch(events);
    }

    /** 停止原生 SCO 传输并派发其结束事件。 */
    public void stopScoTransport(String reason) {
        List<HfpNativeEvent> events;
        synchronized (nativeLock) {
            NativeHfpStackBridge lockedBridge = nativeBridge;
            if (lockedBridge == null) {
                return;
            }
            events = lockedBridge.stopNativeScoTransport(reason);
        }
        dispatch(events);
    }

    public void feedIncoming(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return;
        }
        List<HfpNativeEvent> events;
        synchronized (nativeLock) {
            NativeHfpStackBridge lockedBridge = nativeBridge;
            if (lockedBridge == null) {
                return;
            }
            events = lockedBridge.feedIncoming(bytes, System.currentTimeMillis());
        }
        dispatch(events);
    }

    public void tick() {
        if (!usbTransportReady) {
            return;
        }
        List<HfpNativeEvent> events;
        synchronized (nativeLock) {
            NativeHfpStackBridge lockedBridge = nativeBridge;
            if (lockedBridge == null) {
                return;
            }
            events = lockedBridge.tick(System.currentTimeMillis());
        }
        dispatch(events);
    }

    public void forceControlLinkReconnect(String reason) {
        List<HfpNativeEvent> events;
        synchronized (nativeLock) {
            NativeHfpStackBridge lockedBridge = nativeBridge;
            if (lockedBridge == null) {
                return;
            }
            events = lockedBridge.forceControlLinkReconnect(reason);
        }
        dispatch(events);
    }

    public void forceScoReconnect(String reason) {
        List<HfpNativeEvent> events;
        synchronized (nativeLock) {
            NativeHfpStackBridge lockedBridge = nativeBridge;
            if (lockedBridge == null) {
                return;
            }
            events = lockedBridge.forceScoReconnect(reason);
        }
        dispatch(events);
    }

    public void injectScoAudio(byte[] pcmChunk) {
        if (pcmChunk == null || pcmChunk.length == 0) {
            return;
        }
        List<HfpNativeEvent> events;
        synchronized (nativeLock) {
            NativeHfpStackBridge lockedBridge = nativeBridge;
            if (lockedBridge == null) {
                return;
            }
            events = lockedBridge.injectScoAudio(pcmChunk);
        }
        dispatch(events);
    }

    public void close() {
        firmwareLoaded = false;
        synchronized (nativeLock) {
            NativeHfpStackBridge bridge = nativeBridge;
            nativeBridge = null;
            if (bridge != null) {
                bridge.onUsbTransportDisconnected();
                bridge.close();
            }
        }
        linkStateTracker.reset();
        publishState(HfpNativeEvent.Stage.IDLE, "链路已关闭");
    }

    /** 注册到通话控制门面，供拨号/挂断/耳语使用。 */
    public void registerCallLink() {
        if (callLinkRegistered) return;
        callLinkRegistered = true;
        CallController.get().attachHfpLink(new HfpCallLinkImpl(this));
    }

    public interface ScoAudioBridge {
        void onScoPacket(byte[] payload);
        void setMuted(boolean muted);
        void setHumanTakeover(boolean takeover);
    }

    public interface WhisperSink { void offer(String text); }
    public interface HciPacketSink { void writeHciPacket(byte[] hciPacket); }

    volatile ScoAudioBridge scoAudioBridge;
    volatile WhisperSink whisperSink;
    private volatile HciPacketSink hciPacketSink;

    public void setScoAudioBridge(ScoAudioBridge bridge) { this.scoAudioBridge = bridge; }
    public void setWhisperSink(WhisperSink sink) { this.whisperSink = sink; }
    public void setHciPacketSink(HciPacketSink sink) { this.hciPacketSink = sink; }

    private void dispatch(List<HfpNativeEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        // 先下发 HCI/SCO 出站帧与设备发现，再通知状态监听，保证如 AT+BRSF / ATD 先于状态联动落盘写到 USB
        for (HfpNativeEvent event : events) {
            if (event == null) {
                continue;
            }
            if (event.isOutboundHci()) {
                HciPacketSink sink = hciPacketSink;
                if (sink != null) {
                    sink.writeHciPacket(event.payload);
                }
            } else if (event.isScoAudio()) {
                long rxCount = scoRxAudioFrames.incrementAndGet();
                if (rxCount == 1L) {
                    Logger.i(TAG, "first SCO RX audio frame received bytes="
                            + (event.payload == null ? 0 : event.payload.length));
                }
                ScoAudioBridge bridge = scoAudioBridge;
                if (bridge != null) {
                    bridge.onScoPacket(event.payload);
                }
            } else if (event.isDeviceFound()) {
                discoveryStore.onDeviceFound(event);
            }
        }
        for (HfpNativeEvent event : events) {
            if (event != null && event.isStatus()) {
                publishState(event.stage, event.message);
            }
        }
    }

    /** 本机手机自身蓝牙地址；取不到时返回空串（不同 ROM 权限差异较大）。 */
    public String getLocalPhoneAddress() {
        return deviceFilter.getLocalPhoneAddress();
    }

    private void publishState(int stage, String message) {
        String safeMessage = message == null ? "" : message;
        String boundMac = prefs.getBoundMac();
        HfpLinkStateTracker.Snapshot snapshot = linkStateTracker.onNativeStatus(stage, safeMessage);
        int effectiveStage = snapshot.stage;
        boolean connected = snapshot.hfpConnected;
        State state = new State(effectiveStage, safeMessage, boundMac, connected);
        synchronized (stateLock) {
            if (effectiveStage != lastStage) {
                lastStageChangeAtMs = System.currentTimeMillis();
            }
            lastStage = effectiveStage;
            scoLinkOpen = HfpLinkStateTracker.nextScoLinkOpen(scoLinkOpen, effectiveStage, safeMessage);
            if (scoLinkOpen) {
                if (scoActiveSinceMs <= 0L) scoActiveSinceMs = System.currentTimeMillis();
            } else {
                scoActiveSinceMs = 0L;
                scoRxAudioFrames.set(0L);
            }
            if (safeMessage.contains("start HCI inquiry")) {
                discoveryRunning = true;
            } else if (safeMessage.contains("inquiry complete")
                    || safeMessage.contains("inquiry canceled")
                    || safeMessage.contains("target locked")
                    || safeMessage.contains("ACL disconnected")) {
                discoveryRunning = false;
            }
            // 目标手机主动连过来（用户在它的蓝牙列表里点了适配器）时，原生把它作为候选目标上报。
            // 这条路径不依赖 inquiry 扫描，是「扫不到设备」时拿到目标手机 MAC 的可靠入口。
            if (safeMessage.startsWith("incoming peer candidate ")) {
                discoveryStore.offerPeerAsCandidate(safeMessage.substring("incoming peer candidate ".length()));
            }
        }
        Logger.i(TAG, "stage=" + HfpNativeEvent.Stage.name(effectiveStage)
                + " connected=" + connected + " bound=" + boundMac + " " + safeMessage);
        if (Looper.myLooper() == Looper.getMainLooper()) {
            stateLiveData.setValue(state);
        } else {
            stateLiveData.postValue(state);
        }
        for (StatusListener listener : statusListeners) {
            try {
                listener.onStatusEvent(state);
            } catch (Throwable error) {
                Logger.w(TAG, "status listener failed", error);
            }
        }
        pairingRetryHelper.handleStatusSideEffects(effectiveStage, safeMessage, connected);
    }

    public int getLastStage() { return lastStage; }
    public boolean isScoLinkOpen() { return scoLinkOpen; }
    public long getScoActiveSinceMs() { return scoActiveSinceMs; }
    public long getScoRxAudioFrames() { return scoRxAudioFrames.get(); }
    public void resetScoRxProbeWindow() { scoActiveSinceMs = System.currentTimeMillis(); scoRxAudioFrames.set(0L); }

    /** 最近一次链路阶段变化的时间（用于恢复决策的「链路仍在推进」判断）。 */
    public long getLastStageChangeAtMs() {
        return lastStageChangeAtMs;
    }

    @Nullable
    private byte[] readAsset(String path) {
        AssetManager assets = appContext.getAssets();
        try (InputStream in = assets.open(path); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (IOException error) {
            Logger.e(TAG, "read asset failed: " + path, error);
            return null;
        }
    }

    public interface ResultCallback {
        void onResult(boolean success, String message);
    }

    private static void notify(ResultCallback callback, boolean success, String message) {
        if (callback != null) {
            AppExecutors.runOnMain(() -> callback.onResult(success, message));
        }
    }

    @NonNull
    @Override
    public String toString() {
        return "HfpBridgeController{stage=" + HfpNativeEvent.Stage.name(lastStage) + "}";
    }
}
