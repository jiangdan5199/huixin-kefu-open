package com.huixin.outbound.ui.settings;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.R;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.hardware.hfp.BluetoothStateHelper;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.PermissionHelper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 「Android 7+ 权限与防频呼」子页：外呼节奏参数 + 运行时权限体检清单。
 */
final class SettingsAndroidPage implements SettingsSubPageFragment.Page {

    private static final String TAG = "SettingsAndroid";
    private static final int KIND_PERMISSION = 0;
    private static final int KIND_BATTERY = 1;
    private static final int KIND_OVERLAY = 2;
    private static final int KIND_BLUETOOTH = 3;

    private final SettingsSubPageFragment host;
    private final Set<String> requested = new HashSet<>();
    private final List<Runnable> commits = new ArrayList<>();

    private EditText dailyLimit;
    private EditText cooldownMin;
    private EditText cooldownMax;
    private EditText ringTimeout;
    private EditText maxRetry;
    private TextView summaryView;
    private PermissionAdapter adapter;

    SettingsAndroidPage(SettingsSubPageFragment host) {
        this.host = host;
    }

    @Override
    public View createView(LayoutInflater inflater, ViewGroup parent) {
        View root = inflater.inflate(R.layout.set_sub_android, parent, false);
        Context context = host.requireContext();
        SecurePrefsManager prefs = SecurePrefsManager.get(context);
        requested.addAll(prefs.getRequestedPermissions());

        dailyLimit = root.findViewById(R.id.setDailyLimit);
        cooldownMin = root.findViewById(R.id.setCooldownMin);
        cooldownMax = root.findViewById(R.id.setCooldownMax);
        ringTimeout = root.findViewById(R.id.setRingTimeout);
        maxRetry = root.findViewById(R.id.setMaxRetry);

        dailyLimit.setText(String.valueOf(prefs.getDailyCallLimit()));
        cooldownMin.setText(String.valueOf(prefs.getCooldownMinSec()));
        cooldownMax.setText(String.valueOf(prefs.getCooldownMaxSec()));
        ringTimeout.setText(String.valueOf(prefs.getRingTimeoutSec()));
        maxRetry.setText(String.valueOf(prefs.getMaxRetry()));

        commits.add(NumberPrefField.bind(dailyLimit, 1, 2000, prefs::getDailyCallLimit,
                prefs::setDailyCallLimit));
        commits.add(NumberPrefField.bind(cooldownMin, 1, 600, prefs::getCooldownMinSec, min -> {
            prefs.setCooldownMinSec(min);
            if (prefs.getCooldownMaxSec() < min) {
                prefs.setCooldownMaxSec(min);
                cooldownMax.setText(String.valueOf(min));
            }
        }));
        commits.add(NumberPrefField.bind(cooldownMax, 1, 600, prefs::getCooldownMaxSec, max -> {
            int clampedMin = Math.min(prefs.getCooldownMinSec(), max);
            if (clampedMin != prefs.getCooldownMinSec()) {
                prefs.setCooldownMinSec(clampedMin);
                cooldownMin.setText(String.valueOf(clampedMin));
            }
            prefs.setCooldownMaxSec(max);
        }));
        commits.add(NumberPrefField.bind(ringTimeout, 5, 120, prefs::getRingTimeoutSec,
                prefs::setRingTimeoutSec));
        commits.add(NumberPrefField.bind(maxRetry, 0, 5, prefs::getMaxRetry, prefs::setMaxRetry));

        summaryView = root.findViewById(R.id.setAndroidSummary);
        RecyclerView list = root.findViewById(R.id.setAndroidPermList);
        list.setLayoutManager(new LinearLayoutManager(context));
        adapter = new PermissionAdapter(this::onAction);
        list.setAdapter(adapter);
        root.findViewById(R.id.setAndroidRecheck).setOnClickListener(v -> runCheckup());

        if (root instanceof ViewGroup) {
            com.huixin.outbound.ui.common.WindowInsetsHelper.applyScrollBottomInset((ViewGroup) root);
        } else {
            com.huixin.outbound.ui.common.WindowInsetsHelper.applyBottomInset(root);
        }
        refresh();
        return root;
    }

    /**
     * 一键体检：重新核对全部权限项；缺失的运行时权限一次性申请，其余项给出明确指引。
     *
     * <p>无论结果如何都会给出可见反馈（Toast），避免「点了没反应」。
     */
    private void runCheckup() {
        if (!host.isAdded()) {
            return;
        }
        Context context = host.requireContext();
        host.showToast("正在体检…");
        refresh();

        List<String> missing = new ArrayList<>();
        for (String permission : PermissionHelper.requiredPermissions()) {
            if (ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED
                    && !requested.contains(permission)) {
                missing.add(permission);
            }
        }
        if (!missing.isEmpty()) {
            // 一次性申请全部缺失的运行时权限（已申请过被拒的需到系统设置里开）
            requested.addAll(missing);
            SecurePrefsManager.get(context).markPermissionsRequested(missing);
            host.requestPermissions(missing.toArray(new String[0]));
            return;
        }

        StringBuilder summary = new StringBuilder("体检完成：");
        int granted = 0;
        int total = 0;
        List<String> todo = new ArrayList<>();
        for (String permission : PermissionHelper.requiredPermissions()) {
            total++;
            if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
                granted++;
            } else {
                todo.add(labelOf(permission) + "（去设置）");
            }
        }
        total++;
        if (PermissionHelper.isIgnoringBatteryOptimizations(context)) {
            granted++;
        } else {
            todo.add("电池优化白名单（去设置）");
        }
        total++;
        if (PermissionHelper.canDrawOverlays(context)) {
            granted++;
        } else {
            todo.add("悬浮耳语窗权限（去设置）");
        }
        BluetoothStateHelper.Status btStatus = BluetoothStateHelper.getStatus(context);
        total++;
        if (btStatus == BluetoothStateHelper.Status.ENABLED_NOT_DISCOVERABLE
                || btStatus == BluetoothStateHelper.Status.READY_DISCOVERABLE) {
            granted++;
        } else if (btStatus == BluetoothStateHelper.Status.PERMISSION_MISSING) {
            todo.add("蓝牙权限（去设置）");
        } else if (btStatus == BluetoothStateHelper.Status.DISABLED) {
            todo.add("手机蓝牙未开启（去开启）");
        }
        summary.append(granted).append('/').append(total).append(" 项已就绪");
        if (!todo.isEmpty()) {
            summary.append("；待处理：").append(TextUtils.join("、", todo));
        }
        host.showToast(summary.toString());
    }

    @Override
    public void refresh() {
        if (adapter == null || summaryView == null || !host.isAdded()) {
            return;
        }
        Context context = host.requireContext();
        SecurePrefsManager prefs = SecurePrefsManager.get(context);
        syncNumberInputs(prefs);
        List<Row> rows = new ArrayList<>();
        for (String permission : PermissionHelper.requiredPermissions()) {
            boolean granted = ContextCompat.checkSelfPermission(context, permission)
                    == PackageManager.PERMISSION_GRANTED;
            boolean asked = requested.contains(permission);
            rows.add(new Row(labelOf(permission), descOf(permission), granted,
                    granted ? "已授权" : (asked ? "去设置" : "去授权"), KIND_PERMISSION, permission));
        }
        boolean battery = PermissionHelper.isIgnoringBatteryOptimizations(context);
        rows.add(new Row("电池优化白名单", "Android 7.0–15 锁屏保活不中断", battery,
                battery ? "已加入" : "去设置", KIND_BATTERY, null));
        boolean overlay = PermissionHelper.canDrawOverlays(context);
        rows.add(new Row("悬浮耳语窗权限", "通话界面实时显示耳语指令", overlay,
                overlay ? "已开启" : "去设置", KIND_OVERLAY, null));
        BluetoothStateHelper.Status btStatus = BluetoothStateHelper.getStatus(context);
        boolean btEnabled = btStatus == BluetoothStateHelper.Status.ENABLED_NOT_DISCOVERABLE
                || btStatus == BluetoothStateHelper.Status.READY_DISCOVERABLE;
        String btDesc;
        String btAction;
        if (btStatus == BluetoothStateHelper.Status.NO_ADAPTER) {
            btDesc = "当前设备无内置蓝牙模块（需使用另一台手机与适配器配对）";
            btAction = "无模块";
        } else if (btStatus == BluetoothStateHelper.Status.PERMISSION_MISSING) {
            btDesc = "需先授予蓝牙权限，才能检查本机蓝牙状态并完成配对";
            btAction = "去设置";
        } else {
            btDesc = "搜索与连接蓝牙适配器前，需先保持本机蓝牙开启";
            btAction = btEnabled ? "已开启" : "去开启";
        }
        rows.add(new Row("手机蓝牙开关", btDesc, btEnabled, btAction, KIND_BLUETOOTH, null));

        adapter.submit(rows);
        int grantedCount = 0;
        for (Row row : rows) {
            if (row.granted) {
                grantedCount++;
            }
        }
        summaryView.setText(grantedCount + " / " + rows.size() + " 项已就绪");
    }

    @Override
    public void flush() {
        for (Runnable commit : commits) {
            commit.run();
        }
    }

    private void onAction(Row row) {
        Context context = host.requireContext();
        switch (row.kind) {
            case KIND_PERMISSION:
                if (requested.contains(row.permission)) {
                    PermissionHelper.openAppSettings(context);
                } else {
                    requested.add(row.permission);
                    SecurePrefsManager.get(context).markPermissionsRequested(
                            java.util.Collections.singletonList(row.permission));
                    host.requestPermissions(new String[]{row.permission});
                }
                break;
            case KIND_BATTERY:
                SecurePrefsManager.get(context).setBatteryOptimizationPrompted(true);
                PermissionHelper.openBatteryOptimizationSettings(context);
                break;
            case KIND_OVERLAY:
                openOverlaySettings(context);
                break;
            case KIND_BLUETOOTH:
                if (BluetoothStateHelper.getStatus(context) == BluetoothStateHelper.Status.PERMISSION_MISSING) {
                    PermissionHelper.openAppSettings(context);
                } else {
                    BluetoothStateHelper.requestEnableOrOpenSettings(context);
                }
                break;
            default:
                Logger.w(TAG, "unknown permission row kind: " + row.kind);
                break;
        }
    }

    private void syncNumberInputs(SecurePrefsManager prefs) {
        syncField(dailyLimit, prefs.getDailyCallLimit());
        syncField(cooldownMin, prefs.getCooldownMinSec());
        syncField(cooldownMax, prefs.getCooldownMaxSec());
        syncField(ringTimeout, prefs.getRingTimeoutSec());
        syncField(maxRetry, prefs.getMaxRetry());
    }

    private static void syncField(EditText field, int value) {
        if (field != null && !field.hasFocus()) {
            String target = String.valueOf(value);
            if (!target.equals(field.getText().toString())) {
                field.setText(target);
            }
            field.setError(null);
        }
    }

    private static void openOverlaySettings(Context context) {
        Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + context.getPackageName()));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (Exception error) {
            Logger.w(TAG, "打开悬浮窗授权页失败，改用应用详情页", error);
            PermissionHelper.openAppSettings(context);
        }
    }

    private static String labelOf(String permission) {
        if (Manifest.permission.RECORD_AUDIO.equals(permission)) {
            return "麦克风录音";
        }
        if (Manifest.permission.BLUETOOTH_CONNECT.equals(permission)) {
            return "蓝牙 HFP 连接";
        }
        if (Manifest.permission.BLUETOOTH_SCAN.equals(permission)) {
            return "蓝牙设备扫描";
        }
        if (Manifest.permission.BLUETOOTH_ADVERTISE.equals(permission)) {
            return "蓝牙可被发现";
        }
        if (Manifest.permission.ACCESS_FINE_LOCATION.equals(permission)
                || Manifest.permission.ACCESS_COARSE_LOCATION.equals(permission)) {
            return "蓝牙扫描定位";
        }
        if (Manifest.permission.POST_NOTIFICATIONS.equals(permission)) {
            return "通知提醒";
        }
        if (Manifest.permission.READ_PHONE_STATE.equals(permission)) {
            return "读取手机状态";
        }
        if (Manifest.permission.CALL_PHONE.equals(permission)) {
            return "拨打电话";
        }
        if (Manifest.permission.READ_CONTACTS.equals(permission)) {
            return "读取通讯录";
        }
        return permission;
    }

    private static String descOf(String permission) {
        if (Manifest.permission.RECORD_AUDIO.equals(permission)) {
            return "采集通话双方语音并生成 AI 纪要";
        }
        if (Manifest.permission.BLUETOOTH_CONNECT.equals(permission)) {
            return "免接 SIP 线路，直连目标手机通话";
        }
        if (Manifest.permission.BLUETOOTH_SCAN.equals(permission)) {
            return "搜索并绑定 USB 蓝牙适配器与目标手机";
        }
        if (Manifest.permission.BLUETOOTH_ADVERTISE.equals(permission)) {
            return "让目标手机能够发现并配对本机";
        }
        if (Manifest.permission.ACCESS_FINE_LOCATION.equals(permission)
                || Manifest.permission.ACCESS_COARSE_LOCATION.equals(permission)) {
            return "Android 7.0–11 蓝牙扫描依赖定位权限";
        }
        if (Manifest.permission.POST_NOTIFICATIONS.equals(permission)) {
            return "展示外呼任务与预约回拨提醒";
        }
        return "运行时权限";
    }

    /** 权限清单行。 */
    private static final class Row {
        private final String title;
        private final String desc;
        private final boolean granted;
        private final String actionText;
        private final int kind;
        private final String permission;

        private Row(String title, String desc, boolean granted, String actionText, int kind, String permission) {
            this.title = title;
            this.desc = desc;
            this.granted = granted;
            this.actionText = actionText;
            this.kind = kind;
            this.permission = permission;
        }
    }

    private interface OnActionListener {
        void onAction(Row row);
    }

    private static final class PermissionAdapter extends RecyclerView.Adapter<PermissionAdapter.Holder> {

        private final List<Row> rows = new ArrayList<>();
        private final OnActionListener listener;

        private PermissionAdapter(OnActionListener listener) {
            this.listener = listener;
        }

        private void submit(List<Row> data) {
            rows.clear();
            rows.addAll(data);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.set_item_permission, parent, false);
            return new Holder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            Row row = rows.get(position);
            holder.title.setText(row.title);
            holder.desc.setText(row.desc);
            holder.action.setText(row.actionText);
            holder.action.setBackgroundResource(row.granted
                    ? R.drawable.bg_chip_green : R.drawable.bg_chip_amber);
            holder.action.setTextColor(ContextCompat.getColor(holder.itemView.getContext(),
                    row.granted ? R.color.semantic_green : R.color.semantic_amber));
            holder.action.setEnabled(!row.granted);
            holder.action.setOnClickListener(row.granted ? null : v -> listener.onAction(row));
            holder.divider.setVisibility(position == rows.size() - 1 ? View.GONE : View.VISIBLE);
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        static final class Holder extends RecyclerView.ViewHolder {
            final TextView title;
            final TextView desc;
            final TextView action;
            final View divider;

            Holder(@NonNull View itemView) {
                super(itemView);
                title = itemView.findViewById(R.id.setPermTitle);
                desc = itemView.findViewById(R.id.setPermDesc);
                action = itemView.findViewById(R.id.setPermAction);
                divider = itemView.findViewById(R.id.setPermDivider);
            }
        }
    }
}
