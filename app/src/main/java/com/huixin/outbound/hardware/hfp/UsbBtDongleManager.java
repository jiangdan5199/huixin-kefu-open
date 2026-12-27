package com.huixin.outbound.hardware.hfp;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.IntentCompat;

import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * USB 蓝牙适配器管理：OTG 热拔插监听、权限申请、Realtek 适配器识别与连接持有。
 *
 * <p>职责边界：本类只负责「拿到并持有 USB 连接」；HCI/ACL/SCO 端点读写与固件下发由
 * {@link RawUsbTransport} 负责，HFP 协议状态由 {@link HfpBridgeController} 负责。
 */
public class UsbBtDongleManager {

    private static final String TAG = "UsbDongle";

    public static final String ACTION_USB_ATTACHED = "com.huixin.outbound.action.USB_ATTACHED";
    private static final String ACTION_USB_PERMISSION = "com.huixin.outbound.action.USB_PERMISSION";

    /** Realtek 蓝牙适配器厂商 ID。 */
    public static final int REALTEK_VENDOR_ID = 0x0BDA;
    /** CSR 蓝牙适配器厂商/产品 ID。 */
    public static final int CSR_VENDOR_ID = 0x0A12;
    public static final int CSR_PRODUCT_ID = 0x0001;
    private static final long PERMISSION_IN_FLIGHT_TIMEOUT_MS = 30_000L;

    private static volatile UsbBtDongleManager instance;

    private final Context appContext;
    private final UsbManager usbManager;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Object lock = new Object();
    private final ExecutorService usbExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "hx-usb-dongle");
        thread.setPriority(Thread.NORM_PRIORITY);
        return thread;
    });
    private final Set<String> deniedDeviceKeys = ConcurrentHashMap.newKeySet();
    private final Set<String> promptedAttachKeys = ConcurrentHashMap.newKeySet();

    private volatile int state = STATE_IDLE;
    private volatile UsbDevice currentDevice;
    private volatile UsbDeviceConnection currentConnection;
    private volatile UsbDevice lastReportedDevice;
    private volatile boolean receiverRegistered;
    private volatile long permissionRequestAtMs;
    private volatile String permissionRequestDeviceKey = "";
    private volatile String lastPermissionDeviceKey = "";
    private volatile String openingDeviceKey = "";

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) {
                return;
            }
            String action = intent.getAction();
            UsbDevice device = IntentCompat.getParcelableExtra(
                    intent, UsbManager.EXTRA_DEVICE, UsbDevice.class);
            switch (action) {
                case ACTION_USB_PERMISSION:
                    handlePermissionResult(intent, device);
                    break;
                case UsbManager.ACTION_USB_DEVICE_ATTACHED:
                case ACTION_USB_ATTACHED:
                    if (device != null) {
                        deniedDeviceKeys.remove(deviceKey(device));
                        onDeviceAttached(device);
                    } else {
                        refreshState();
                    }
                    break;
                case UsbManager.ACTION_USB_DEVICE_DETACHED:
                    if (device != null) {
                        String key = deviceKey(device);
                        deniedDeviceKeys.remove(key);
                        promptedAttachKeys.remove(key);
                        if (key.equals(permissionRequestDeviceKey)) {
                            permissionRequestDeviceKey = "";
                        }
                    } else {
                        promptedAttachKeys.clear();
                        permissionRequestDeviceKey = "";
                    }
                    onDeviceDetached(device);
                    break;
                default:
                    break;
            }
        }
    };

    private void handlePermissionResult(Intent intent, @Nullable UsbDevice extraDevice) {
        boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
        UsbDevice device = extraDevice;
        if (device == null) {
            List<UsbDevice> candidates = listCandidateDevices();
            for (UsbDevice candidate : candidates) {
                if (deviceKey(candidate).equals(lastPermissionDeviceKey)) {
                    device = candidate;
                    break;
                }
            }
            if (device == null && candidates.size() == 1) {
                device = candidates.get(0);
            }
        }
        if (device == null || !isBluetoothDevice(device)) {
            Logger.w(TAG, "usb permission broadcast missing valid bt device granted=" + granted);
            refreshState();
            return;
        }
        String key = deviceKey(device);
        if (key.equals(permissionRequestDeviceKey)) {
            permissionRequestDeviceKey = "";
        }
        if (granted || (usbManager != null && usbManager.hasPermission(device))) {
            deniedDeviceKeys.remove(key);
            promptedAttachKeys.remove(key);
            Logger.i(TAG, "usb permission granted: " + describe(device));
            openDevice(device);
        } else {
            deniedDeviceKeys.add(key);
            Logger.w(TAG, "usb permission denied: " + describe(device));
            updateState(STATE_PERMISSION_DENIED, device);
        }
    }

    private UsbBtDongleManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.usbManager = (UsbManager) appContext.getSystemService(Context.USB_SERVICE);
    }

    public static UsbBtDongleManager getInstance(Context context) {
        if (instance == null) {
            synchronized (UsbBtDongleManager.class) {
                if (instance == null) {
                    instance = new UsbBtDongleManager(context);
                }
            }
        }
        return instance;
    }

    public interface Listener {
        void onUsbStateChanged(int state, @Nullable UsbDevice device);

        void onUsbConnectionReady(@NonNull UsbDevice device, @NonNull UsbDeviceConnection connection);
    }

    public static final int STATE_IDLE = 0;
    public static final int STATE_DEVICE_FOUND = 1;
    public static final int STATE_PERMISSION_REQUIRED = 2;
    public static final int STATE_PERMISSION_DENIED = 3;
    public static final int STATE_CONNECTED = 4;
    public static final int STATE_DETACHED = 5;

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public int getState() {
        return state;
    }

    @Nullable
    public UsbDevice getCurrentDevice() {
        return currentDevice;
    }

    @Nullable
    public UsbDeviceConnection getCurrentConnection() {
        return currentConnection;
    }

    public boolean isRealtekAdapter(@Nullable UsbDevice device) {
        return device != null && device.getVendorId() == REALTEK_VENDOR_ID;
    }

    /** 枚举当前已接入的蓝牙适配器（按蓝牙类设备过滤并按匹配度排序）。 */
    public List<UsbDevice> listCandidateDevices() {
        List<UsbDevice> result = new ArrayList<>();
        if (usbManager == null) {
            return result;
        }
        Map<String, UsbDevice> devices = usbManager.getDeviceList();
        for (UsbDevice device : devices.values()) {
            if (isBluetoothClassDevice(device)) {
                result.add(device);
            }
        }
        result.sort((left, right) -> Integer.compare(
                scoreBluetoothCandidate(right), scoreBluetoothCandidate(left)));
        return result;
    }

    /** 是否为可驱动的蓝牙 USB 适配器。 */
    public boolean isBluetoothDevice(@Nullable UsbDevice device) {
        return device != null && isBluetoothClassDevice(device);
    }

    /** 应用启动时调用：注册权限广播并以真实枚举结果校正状态。 */
    public void start() {
        registerReceiverIfNeeded();
        refreshState();
    }

    public void stop() {
        closeConnection();
        unregisterReceiverIfNeeded();
        updateState(STATE_IDLE, null);
    }

    public void requestPermission(UsbDevice device, @Nullable Activity activity) {
        requestPermissionInternal(device, activity, false);
    }

    /** 由系统 USB_DEVICE_ATTACHED 活动入口触发的权限申请：遵守去重与在途保护，避免叠加双弹窗。 */
    public void requestPermissionFromAttach(UsbDevice device, @Nullable Activity activity) {
        requestPermissionInternal(device, activity, false);
    }

    /** UI 点击触发：为当前首选蓝牙适配器重新申请 USB 权限或直接打开连接。 */
    public boolean requestPermissionForBestCandidate(@Nullable Activity activity) {
        List<UsbDevice> candidates = listCandidateDevices();
        if (candidates.isEmpty()) {
            refreshState();
            return false;
        }
        UsbDevice device = candidates.get(0);
        if (usbManager != null && usbManager.hasPermission(device)) {
            openDevice(device);
            return true;
        }
        requestPermissionInternal(device, activity, true);
        return true;
    }

    private void requestPermissionInternal(UsbDevice device, @Nullable Activity activity, boolean userInitiated) {
        if (usbManager == null || device == null || !isBluetoothClassDevice(device)) {
            if (activity != null) {
                activity.finish();
            }
            return;
        }
        registerReceiverIfNeeded();
        String key = deviceKey(device);
        if ((state == STATE_CONNECTED && currentDevice != null && sameDevice(currentDevice, device)
                && currentConnection != null && currentConnection.getFileDescriptor() >= 0)
                || usbManager.hasPermission(device)) {
            deniedDeviceKeys.remove(key);
            promptedAttachKeys.remove(key);
            if (key.equals(permissionRequestDeviceKey)) {
                permissionRequestDeviceKey = "";
            }
            openDevice(device);
            if (activity != null) {
                activity.finish();
            }
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (userInitiated) {
            deniedDeviceKeys.remove(key);
            promptedAttachKeys.remove(key);
        } else {
            if (deniedDeviceKeys.contains(key)) {
                updateState(STATE_PERMISSION_DENIED, device);
                if (activity != null) {
                    activity.finish();
                }
                return;
            }
            if (promptedAttachKeys.contains(key)
                    || (key.equals(permissionRequestDeviceKey)
                    && now - permissionRequestAtMs < PERMISSION_IN_FLIGHT_TIMEOUT_MS)) {
                updateState(STATE_PERMISSION_REQUIRED, device);
                if (activity != null) {
                    activity.finish();
                }
                return;
            }
        }
        promptedAttachKeys.add(key);
        lastPermissionDeviceKey = key;
        permissionRequestDeviceKey = key;
        permissionRequestAtMs = now;

        Intent permissionIntent = new Intent(ACTION_USB_PERMISSION)
                .setPackage(appContext.getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        PendingIntent intent = PendingIntent.getBroadcast(
                appContext, 0, permissionIntent, flags);
        usbManager.requestPermission(device, intent);
        updateState(STATE_PERMISSION_REQUIRED, device);
        if (activity != null) {
            activity.finish();
        }
    }

    public void onDeviceAttached(@Nullable UsbDevice device) {
        if (device == null) {
            return;
        }
        if (!isBluetoothClassDevice(device)) {
            Logger.i(TAG, "ignore non-bluetooth usb device: " + describe(device));
            return;
        }
        Logger.i(TAG, "usb attached: " + describe(device));
        String key = deviceKey(device);
        deniedDeviceKeys.remove(key);
        if (usbManager != null && usbManager.hasPermission(device)) {
            promptedAttachKeys.remove(key);
            if (key.equals(permissionRequestDeviceKey)) {
                permissionRequestDeviceKey = "";
            }
            updateState(STATE_DEVICE_FOUND, device);
            openDevice(device);
            return;
        }
        // 热插拔时由 Manifest 的 UsbPermissionActivity 统一承接系统授权（支持勾选「一律打开」），
        // 广播侧不再抢先或延迟重复调用 requestPermission，避免同一插拔动作连续弹出两个授权框。
        updateState(STATE_PERMISSION_REQUIRED, device);
    }

    /**
     * 以 {@link UsbManager} 的真实枚举结果校正缓存状态。
     *
     * <p>必须在链路监督与配对弹窗中主动调用：部分 ROM（实测 ColorOS）在适配器拔出时
     * 不向清单注册的接收者派发 {@code USB_DEVICE_DETACHED}，缓存状态会永久停留在
     * {@link #STATE_CONNECTED}，界面因此误报「已连接」。
     */
    public void refreshState() {
        if (usbManager == null) {
            return;
        }
        List<UsbDevice> devices = listCandidateDevices();
        if (devices.isEmpty()) {
            promptedAttachKeys.clear();
            deniedDeviceKeys.clear();
            permissionRequestDeviceKey = "";
            if (state == STATE_CONNECTED || state == STATE_DEVICE_FOUND
                    || state == STATE_PERMISSION_REQUIRED || state == STATE_PERMISSION_DENIED) {
                Logger.w(TAG, "refresh: adapter absent, correct stale state=" + state);
                closeConnection();
                updateState(STATE_DETACHED, null);
            }
            return;
        }
        UsbDevice device = devices.get(0);
        String key = deviceKey(device);
        if (state == STATE_CONNECTED && currentConnection != null && currentDevice != null
                && sameDevice(currentDevice, device)
                && currentConnection.getFileDescriptor() >= 0) {
            return;
        }
        if (usbManager.hasPermission(device)) {
            promptedAttachKeys.remove(key);
            if (key.equals(permissionRequestDeviceKey)) {
                permissionRequestDeviceKey = "";
            }
            Logger.i(TAG, "refresh: open adapter " + describe(device));
            openDevice(device);
        } else if (deniedDeviceKeys.contains(key)) {
            updateState(STATE_PERMISSION_DENIED, device);
        } else {
            // 监督轮询仅同步状态，不在后台自动弹窗骚扰用户；需授权时由 UsbPermissionActivity 或界面点击触发
            updateState(STATE_PERMISSION_REQUIRED, device);
        }
    }

    private static boolean sameDevice(@NonNull UsbDevice left, @NonNull UsbDevice right) {
        String leftName = left.getDeviceName();
        String rightName = right.getDeviceName();
        if (leftName != null && leftName.equals(rightName)) {
            return true;
        }
        return left.getDeviceId() == right.getDeviceId()
                && left.getVendorId() == right.getVendorId()
                && left.getProductId() == right.getProductId();
    }

    public void onDeviceDetached(@Nullable UsbDevice device) {
        synchronized (lock) {
            if (device == null) {
                if (currentDevice != null && usbManager != null && usbManager.getDeviceList() != null) {
                    String curKey = deviceKey(currentDevice);
                    for (UsbDevice attached : usbManager.getDeviceList().values()) {
                        if (attached != null && curKey.equals(deviceKey(attached))) {
                            Logger.i(TAG, "ignore null-extra usb detach while current dongle still attached");
                            return;
                        }
                    }
                }
            } else {
                UsbDevice current = currentDevice;
                if (current != null && !sameDevice(current, device)) {
                    return;
                }
            }
            Logger.w(TAG, "usb detached, close connection");
            closeConnectionLocked();
            openingDeviceKey = "";
            updateStateLocked(STATE_DETACHED, device);
        }
    }

    /** 当底层 RAW USB 打开失败或发生不可恢复 IO 异常时复位连接状态，允许监督器重连。 */
    public void markTransportFailed(@Nullable UsbDevice expectedDevice, String reason) {
        synchronized (lock) {
            if (expectedDevice != null && currentDevice != null && !sameDevice(currentDevice, expectedDevice)) {
                return;
            }
            Logger.w(TAG, "mark transport failed reason=" + reason + " device=" + describe(currentDevice));
            closeConnection();
            openingDeviceKey = "";
            updateState(STATE_DETACHED, expectedDevice);
        }
    }

    private void openDevice(UsbDevice device) {
        final String key = deviceKey(device);
        synchronized (lock) {
            if (state == STATE_CONNECTED && currentConnection != null && currentDevice != null
                    && sameDevice(currentDevice, device)
                    && currentConnection.getFileDescriptor() >= 0) {
                return;
            }
            if (key.equals(openingDeviceKey)) {
                return;
            }
            openingDeviceKey = key;
        }
        usbExecutor.execute(() -> {
            UsbDeviceConnection connection;
            synchronized (lock) {
                try {
                    if (state == STATE_CONNECTED && currentConnection != null && currentDevice != null
                            && sameDevice(currentDevice, device)
                            && currentConnection.getFileDescriptor() >= 0) {
                        return;
                    }
                    closeConnectionLocked();
                    if (usbManager == null) {
                        return;
                    }
                    connection = usbManager.openDevice(device);
                    if (connection == null || connection.getFileDescriptor() < 0) {
                        if (connection != null) {
                            connection.close();
                        }
                        Logger.e(TAG, "openDevice returned null/invalid fd: " + describe(device));
                        updateStateLocked(STATE_PERMISSION_DENIED, device);
                        return;
                    }
                    currentDevice = device;
                    currentConnection = connection;
                    Logger.i(TAG, "usb connection ready: " + describe(device));
                    updateStateLocked(STATE_CONNECTED, device);
                } finally {
                    openingDeviceKey = "";
                }
            }
            if (currentConnection == connection) {
                for (Listener listener : listeners) {
                    listener.onUsbConnectionReady(device, connection);
                }
            }
        });
    }

    private void closeConnection() {
        synchronized (lock) {
            closeConnectionLocked();
        }
    }

    private void closeConnectionLocked() {
        UsbDeviceConnection connection = currentConnection;
        currentConnection = null;
        currentDevice = null;
        if (connection != null) {
            try {
                connection.close();
            } catch (Exception error) {
                Logger.w(TAG, "close connection failed", error);
            }
        }
    }

    private void updateState(int newState, @Nullable UsbDevice device) {
        synchronized (lock) {
            updateStateLocked(newState, device);
        }
    }

    private void updateStateLocked(int newState, @Nullable UsbDevice device) {
        UsbDevice last = lastReportedDevice;
        if (state == newState) {
            boolean same = device == null ? last == null : (last != null && sameDevice(last, device));
            if (same) {
                // 状态与设备均未变化：不重复通知，避免监督循环产生事件刷屏
                return;
            }
        }
        state = newState;
        lastReportedDevice = device;
        for (Listener listener : listeners) {
            listener.onUsbStateChanged(newState, device);
        }
    }

    private void registerReceiverIfNeeded() {
        if (receiverRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        filter.addAction(ACTION_USB_ATTACHED);
        ContextCompat.registerReceiver(appContext, usbReceiver, filter, ContextCompat.RECEIVER_EXPORTED);
        receiverRegistered = true;
    }

    private void unregisterReceiverIfNeeded() {
        if (!receiverRegistered) {
            return;
        }
        try {
            appContext.unregisterReceiver(usbReceiver);
        } catch (IllegalArgumentException ignored) {
            // 已注销
        }
        receiverRegistered = false;
    }

    private static String deviceKey(@NonNull UsbDevice device) {
        String name = device.getDeviceName();
        return name != null ? name : (device.getVendorId() + ":" + device.getProductId() + ":" + device.getDeviceId());
    }

    /** 判断是否为蓝牙类 USB 设备（无线控制器 0xE0、CSR8510 或 Realtek 蓝牙适配器）。 */
    private boolean isBluetoothClassDevice(UsbDevice device) {
        if (device.getDeviceClass() == UsbConstants.USB_CLASS_WIRELESS_CONTROLLER) {
            return true;
        }
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            if (device.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_WIRELESS_CONTROLLER) {
                return true;
            }
        }
        if (device.getVendorId() == CSR_VENDOR_ID && device.getProductId() == CSR_PRODUCT_ID) {
            return true;
        }
        if (device.getVendorId() == REALTEK_VENDOR_ID) {
            return hasPotentialRealtekBluetoothInterfaces(device);
        }
        return false;
    }

    private static boolean hasPotentialRealtekBluetoothInterfaces(UsbDevice device) {
        if (device.getInterfaceCount() == 0) {
            return true;
        }
        boolean hasControlOrVendorInterface = false;
        boolean hasDataEndpoints = false;
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            int cls = intf.getInterfaceClass();
            if (cls == UsbConstants.USB_CLASS_WIRELESS_CONTROLLER || cls == UsbConstants.USB_CLASS_VENDOR_SPEC) {
                hasControlOrVendorInterface = true;
            }
            for (int ep = 0; ep < intf.getEndpointCount(); ep++) {
                UsbEndpoint endpoint = intf.getEndpoint(ep);
                int type = endpoint.getType();
                if (type == UsbConstants.USB_ENDPOINT_XFER_BULK || type == UsbConstants.USB_ENDPOINT_XFER_INT) {
                    hasDataEndpoints = true;
                }
            }
        }
        return hasControlOrVendorInterface && hasDataEndpoints;
    }

    private int scoreBluetoothCandidate(UsbDevice device) {
        int score = 0;
        if (device.getDeviceClass() == UsbConstants.USB_CLASS_WIRELESS_CONTROLLER) {
            score += 100;
            if (device.getDeviceSubclass() == 0x01 && device.getDeviceProtocol() == 0x01) {
                score += 40;
            }
        }
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            if (intf.getInterfaceClass() == UsbConstants.USB_CLASS_WIRELESS_CONTROLLER) {
                score += 80;
                if (intf.getInterfaceSubclass() == 0x01 && intf.getInterfaceProtocol() == 0x01) {
                    score += 40;
                }
                break;
            }
        }
        if (device.getVendorId() == REALTEK_VENDOR_ID
                || (device.getVendorId() == CSR_VENDOR_ID && device.getProductId() == CSR_PRODUCT_ID)) {
            score += 60;
        }
        RawUsbSelection selection = RawUsbInterfaceSelector.selectRawUsbInterface(device);
        if (selection != null) {
            score += 20;
            if (selection.protocol == RawUsbProtocol.USB_HCI) {
                score += 20;
            }
            if (selection.scoInterface != null) {
                score += 15;
            }
        }
        if (usbManager != null && usbManager.hasPermission(device)) {
            score += 25;
        }
        return score;
    }

    public static String describe(UsbDevice device) {
        if (device == null) {
            return "null";
        }
        return String.format("vid=%04x pid=%04x name=%s ifaces=%d",
                device.getVendorId(), device.getProductId(), device.getDeviceName(), device.getInterfaceCount());
    }
}
