package com.huixin.outbound.hardware.hfp;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.huixin.outbound.util.Logger;

/**
 * 本机蓝牙状态检查与跳转引导：统一检测蓝牙开关、Android 12+ 蓝牙权限与可见模式，
 * 并封装跳转系统开启页 / 蓝牙设置页的兜底逻辑。
 */
public final class BluetoothStateHelper {

    private static final String TAG = "HX-BtState";
    public static final int DEFAULT_DISCOVERABLE_SECONDS = 120;

    /** 本机蓝牙可用性状态。 */
    public enum Status {
        NO_ADAPTER,
        PERMISSION_MISSING,
        DISABLED,
        ENABLED_NOT_DISCOVERABLE,
        READY_DISCOVERABLE
    }

    private BluetoothStateHelper() {
    }

    public static boolean hasBluetoothConnectPermission(@Nullable Context context) {
        if (context == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true;
        }
        return ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasBluetoothScanPermission(@Nullable Context context) {
        if (context == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true;
        }
        return ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasBluetoothAdvertisePermission(@Nullable Context context) {
        if (context == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true;
        }
        return ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasPairingPermissions(@Nullable Context context) {
        return hasBluetoothConnectPermission(context) && hasBluetoothScanPermission(context);
    }

    @SuppressLint("MissingPermission")
    @NonNull
    public static Status getStatus(@Nullable Context context) {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            return Status.NO_ADAPTER;
        }
        if (!hasBluetoothConnectPermission(context)) {
            return Status.PERMISSION_MISSING;
        }
        boolean enabled;
        int scanMode = BluetoothAdapter.SCAN_MODE_NONE;
        try {
            enabled = adapter.isEnabled();
            if (enabled) {
                scanMode = adapter.getScanMode();
            }
        } catch (SecurityException error) {
            Logger.w(TAG, "read bluetooth state rejected: " + error.getMessage());
            return Status.PERMISSION_MISSING;
        } catch (Throwable error) {
            Logger.w(TAG, "read bluetooth state failed", error);
            enabled = false;
        }
        return classify(true, true, enabled, scanMode);
    }

    /**
     * 纯状态归类逻辑：便于单元测试覆盖各异常与边界条件。
     */
    @NonNull
    public static Status classify(boolean hasAdapter, boolean hasConnectPermission,
                                  boolean enabled, int scanMode) {
        if (!hasAdapter) {
            return Status.NO_ADAPTER;
        }
        if (!hasConnectPermission) {
            return Status.PERMISSION_MISSING;
        }
        if (!enabled) {
            return Status.DISABLED;
        }
        if (scanMode == BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE) {
            return Status.READY_DISCOVERABLE;
        }
        return Status.ENABLED_NOT_DISCOVERABLE;
    }

    public static boolean isBluetoothEnabled(@Nullable Context context) {
        Status status = getStatus(context);
        return status == Status.ENABLED_NOT_DISCOVERABLE || status == Status.READY_DISCOVERABLE;
    }

    public static boolean isDiscoverable(@Nullable Context context) {
        return getStatus(context) == Status.READY_DISCOVERABLE;
    }

    /**
     * 优先拉起系统「请求开启蓝牙」弹窗，不支持或无权限时兜底跳转到系统蓝牙设置页。
     */
    @SuppressLint("MissingPermission")
    public static boolean requestEnableOrOpenSettings(@Nullable Context context) {
        if (context == null) {
            return false;
        }
        if (hasBluetoothConnectPermission(context)) {
            Intent enableIntent = new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE);
            if (!(context instanceof Activity)) {
                enableIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            try {
                context.startActivity(enableIntent);
                return true;
            } catch (ActivityNotFoundException | SecurityException error) {
                Logger.w(TAG, "ACTION_REQUEST_ENABLE unavailable, fallback to BT settings", error);
            }
        }
        return openBluetoothSettings(context);
    }

    /**
     * 优先请求开启系统可被发现窗口；部分厂商 ROM 会拦截该弹窗，失败时直接打开系统蓝牙设置页。
     */
    @SuppressLint("MissingPermission")
    public static boolean requestDiscoverableOrOpenSettings(@Nullable Context context, int durationSeconds) {
        if (context == null) {
            return false;
        }
        int clampedSeconds = Math.max(1, Math.min(300, durationSeconds));
        if (hasBluetoothConnectPermission(context) && hasBluetoothAdvertisePermission(context)) {
            Intent discoverable = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
            discoverable.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, clampedSeconds);
            if (!(context instanceof Activity)) {
                discoverable.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            try {
                context.startActivity(discoverable);
                return true;
            } catch (ActivityNotFoundException | SecurityException error) {
                Logger.w(TAG, "ACTION_REQUEST_DISCOVERABLE unavailable, fallback to BT settings", error);
            }
        }
        return openBluetoothSettings(context);
    }

    /**
     * 打开系统蓝牙设置页面。
     */
    public static boolean openBluetoothSettings(@Nullable Context context) {
        if (context == null) {
            return false;
        }
        Intent settings = new Intent(Settings.ACTION_BLUETOOTH_SETTINGS);
        if (!(context instanceof Activity)) {
            settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        try {
            context.startActivity(settings);
            return true;
        } catch (ActivityNotFoundException | SecurityException error) {
            Logger.w(TAG, "open ACTION_BLUETOOTH_SETTINGS failed", error);
            return false;
        }
    }

    /**
     * 订阅系统蓝牙开关与可见模式变化；返回已注册的 Receiver（用于关闭时反注册），失败返回 null。
     */
    @Nullable
    public static BroadcastReceiver registerStateReceiver(@Nullable Context context,
                                                          @Nullable Runnable onStateChanged) {
        if (context == null || onStateChanged == null) {
            return null;
        }
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                onStateChanged.run();
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        filter.addAction(BluetoothAdapter.ACTION_SCAN_MODE_CHANGED);
        try {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED);
            return receiver;
        } catch (Throwable error) {
            Logger.w(TAG, "register bluetooth state receiver failed", error);
            return null;
        }
    }

    public static void unregisterStateReceiver(@Nullable Context context,
                                               @Nullable BroadcastReceiver receiver) {
        if (context == null || receiver == null) {
            return;
        }
        try {
            context.unregisterReceiver(receiver);
        } catch (IllegalArgumentException ignored) {
            // 已经反注册时忽略
        }
    }
}
