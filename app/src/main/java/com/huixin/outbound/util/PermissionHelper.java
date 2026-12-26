package com.huixin.outbound.util;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

import androidx.core.content.ContextCompat;

import com.huixin.outbound.hardware.hfp.BluetoothStateHelper;

import java.util.ArrayList;
import java.util.List;

/**
 * 权限体检：按 SDK 版本返回需要动态申请的运行时权限，并提供悬浮窗与电池优化白名单引导。
 *
 * <p>录音文件统一写入应用私有外部目录，头像与知识库文档统一走 SAF，
 * 因此不申请任何公共存储权限。
 */
public final class PermissionHelper {

    private PermissionHelper() {
    }

    /**
     * 当前系统版本必须动态申请的权限。
     */
    public static String[] requiredPermissions() {
        List<String> permissions = new ArrayList<>();
        permissions.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT);
            permissions.add(Manifest.permission.BLUETOOTH_SCAN);
            permissions.add(Manifest.permission.BLUETOOTH_ADVERTISE);
        } else {
            // Android 7.0–11：蓝牙扫描依赖精确定位权限
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        return permissions.toArray(new String[0]);
    }

    /**
     * 可选权限：缺失只影响对应降级能力，不阻断 AI 外呼链路。
     *
     * <p>目前只有「拨打电话」：用于 HFP 未连接时的系统直拨一键拨出；未授予时回落到系统拨号盘。
     */
    public static String[] optionalPermissions() {
        return new String[]{Manifest.permission.CALL_PHONE};
    }

    /** 是否已授予「拨打电话」（系统直拨一键拨出）。 */
    public static boolean hasCallPhone(Context context) {
        return context != null && ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE)
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * 是否已授予全部必需权限。
     */
    public static boolean hasAll(Context context) {
        if (context == null) {
            return false;
        }
        for (String permission : requiredPermissions()) {
            if (ContextCompat.checkSelfPermission(context, permission)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    /**
     * 未授予的权限列表。
     */
    public static List<String> missing(Context context) {
        List<String> result = new ArrayList<>();
        if (context == null) {
            return result;
        }
        for (String permission : requiredPermissions()) {
            if (ContextCompat.checkSelfPermission(context, permission)
                    != PackageManager.PERMISSION_GRANTED) {
                result.add(permission);
            }
        }
        return result;
    }

    /**
     * 是否已授予悬浮窗权限。
     */
    public static boolean canDrawOverlays(Context context) {
        return context != null && Settings.canDrawOverlays(context);
    }

    /**
     * 打开电池优化白名单列表页。
     */
    public static void openBatteryOptimizationSettings(Context context) {
        if (context == null) {
            return;
        }
        Intent intent = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException error) {
            openAppSettings(context);
        }
    }

    /**
     * 当前应用是否已在电池优化白名单中。
     */
    public static boolean isIgnoringBatteryOptimizations(Context context) {
        if (context == null) {
            return false;
        }
        PowerManager manager = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (manager == null) {
            return false;
        }
        return manager.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    /**
     * 统计「权限与环境体检」已就绪数与总项数（含蓝牙开启检查），供设置页与二级页共享。
     */
    public static int[] checkupCounts(Context context) {
        String[] required = requiredPermissions();
        int granted = 0;
        if (context != null) {
            for (String permission : required) {
                if (ContextCompat.checkSelfPermission(context, permission)
                        == PackageManager.PERMISSION_GRANTED) {
                    granted++;
                }
            }
            if (isIgnoringBatteryOptimizations(context)) {
                granted++;
            }
            if (canDrawOverlays(context)) {
                granted++;
            }
            if (BluetoothStateHelper.isBluetoothEnabled(context)) {
                granted++;
            }
        }
        return new int[]{granted, required.length + 3};
    }

    /**
     * 打开本应用的系统详情页。
     */
    public static void openAppSettings(Context context) {
        if (context == null) {
            return;
        }
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + context.getPackageName()));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }
}
