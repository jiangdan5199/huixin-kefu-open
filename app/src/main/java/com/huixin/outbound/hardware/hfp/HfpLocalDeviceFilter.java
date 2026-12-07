package com.huixin.outbound.hardware.hfp;

import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.provider.Settings;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 本机手机蓝牙身份解析与可绑定 MAC 校验：用于从适配器扫描与主动回连候选中剔除本机自身。
 */
final class HfpLocalDeviceFilter {

    private static final Pattern MAC_PATTERN = Pattern.compile("^([0-9A-F]{2}:){5}[0-9A-F]{2}$");

    private final Context appContext;
    private volatile String localPhoneAddress = "";
    private volatile String localPhoneName = "";

    HfpLocalDeviceFilter(Context appContext) {
        this.appContext = appContext.getApplicationContext();
    }

    String getLocalPhoneAddress() {
        String cached = localPhoneAddress;
        if (!cached.isEmpty()) {
            return cached;
        }
        String resolved = resolveLocalPhoneAddress();
        localPhoneAddress = resolved;
        return resolved;
    }

    boolean isLocalPhoneAddress(String mac) {
        if (mac == null || mac.isEmpty()) {
            return false;
        }
        String local = getLocalPhoneAddress();
        return !local.isEmpty() && local.equalsIgnoreCase(mac);
    }

    boolean isLocalPhoneName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        String localName = localPhoneName;
        if (localName.isEmpty()) {
            try {
                BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                if (adapter != null) {
                    String adapterName = adapter.getName();
                    localName = adapterName == null ? "" : adapterName.trim();
                    localPhoneName = localName;
                }
            } catch (Exception ignored) {
                // 部分 Android 12+ 设备无权限读取蓝牙名
            }
        }
        return !localName.isEmpty() && localName.equalsIgnoreCase(name.trim());
    }

    /** 合法且可绑定的 MAC：排除全 0、全 F、Android 占位地址 02:00:00:00:00:00。 */
    static boolean isBindableMac(String mac) {
        if (mac == null) {
            return false;
        }
        String value = mac.trim().toUpperCase(Locale.US);
        if (!MAC_PATTERN.matcher(value).matches()) {
            return false;
        }
        return !"00:00:00:00:00:00".equals(value)
                && !"FF:FF:FF:FF:FF:FF".equals(value)
                && !"02:00:00:00:00:00".equals(value);
    }

    private String resolveLocalPhoneAddress() {
        try {
            String fromSecure = Settings.Secure.getString(
                    appContext.getContentResolver(), "bluetooth_address");
            if (isBindableMac(fromSecure)) {
                return fromSecure.trim().toUpperCase(Locale.US);
            }
        } catch (Exception ignored) {
            // 部分 ROM 不允许读取
        }
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null) {
                String address = adapter.getAddress();
                if (isBindableMac(address)) {
                    return address.trim().toUpperCase(Locale.US);
                }
            }
        } catch (Exception ignored) {
            // Android 6+ 多数返回 02:00:00:00:00:00
        }
        return "";
    }
}
