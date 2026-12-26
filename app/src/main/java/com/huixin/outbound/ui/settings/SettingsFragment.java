package com.huixin.outbound.ui.settings;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.bumptech.glide.Glide;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.DemoDataSeeder;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.databinding.SetFragmentSettingsBinding;
import com.huixin.outbound.hardware.hfp.HfpBridgeController;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.common.ConfirmDialog;
import com.huixin.outbound.ui.main.MainNavigator;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.PermissionHelper;
import com.huixin.outbound.util.PhoneUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 系统配置首页：分组列出 AI、硬件、权限与关于四组入口。
 */
public class SettingsFragment extends BaseFragment {

    private SetFragmentSettingsBinding binding;

    @Override
    public boolean showsBottomNav() {
        return false;
    }

    @Override
    public boolean showsHeaderActions() {
        return false;
    }

    @Override
    public String pageTitle() {
        return "系统配置";
    }

    @Override
    public String pageSubtitle() {
        return "Android 7.0+ 适配";
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = SetFragmentSettingsBinding.inflate(inflater, container, false);
        if (binding.getRoot() instanceof ViewGroup) {
            com.huixin.outbound.ui.common.WindowInsetsHelper.applyScrollBottomInset((ViewGroup) binding.getRoot());
        }
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Context context = requireContext();

        binding.setRowBailian.setOnClickListener(v -> openBailian());
        binding.setRowAi.setOnClickListener(v -> openSubPage(MainNavigator.SUB_SETTINGS_AI));
        binding.setRowHfp.setOnClickListener(v -> openHfp());
        binding.setRowQa.setOnClickListener(v -> openSubPage(MainNavigator.SUB_SETTINGS_QA));
        binding.setRowAndroid.setOnClickListener(v -> openSubPage(MainNavigator.SUB_SETTINGS_ANDROID));
        binding.setRowProfile.setOnClickListener(v -> openSubPage(MainNavigator.SUB_SETTINGS_PROFILE));
        binding.setRowClear.setOnClickListener(v -> confirmClear());
        binding.setRowExport.setOnClickListener(v -> exportData());
        binding.setRowDemo.setOnClickListener(v -> onDemoRowClick());

        HfpBridgeController.get(context).observeState()
                .observe(getViewLifecycleOwner(), this::updateHfpChip);
        BailianConfigDialog.addSavedListener(bailianSavedListener);
        refreshValues();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshValues();
    }

    @Override
    public void onDestroyView() {
        BailianConfigDialog.removeSavedListener(bailianSavedListener);
        binding = null;
        super.onDestroyView();
    }

    // ---------------- 跳转 ----------------

    private void openBailian() {
        MainNavigator navigator = nav();
        if (navigator != null) {
            navigator.openBailianKeyDialog();
        }
    }

    private void openHfp() {
        MainNavigator navigator = nav();
        if (navigator != null) {
            navigator.openHfpPairingDialog();
        }
    }

    private void openSubPage(String type) {
        MainNavigator navigator = nav();
        if (navigator != null) {
            navigator.openSettingsSubPage(type);
        }
    }

    private void confirmClear() {
        ConfirmDialog.show(requireContext(), "清除本地配置",
                "将清空百炼密钥、蓝牙绑定、外呼节奏与全部偏好设置，且无法恢复。",
                "清除", true, () -> {
                    Context context = requireContext();
                    SecurePrefsManager prefs = SecurePrefsManager.get(context);
                    prefs.clearAll();
                    PhoneUtil.setMaskEnabled(prefs.isPhoneMaskEnabled());
                    HfpBridgeController controller = HfpBridgeController.get(context);
                    controller.unbindPeer((success, message) ->
                            controller.applyLocalName(prefs.getLocalName(), (ok, msg) -> {
                                if (!isAdded() || binding == null) {
                                    return;
                                }
                                toast("已清除本地配置");
                                refreshValues();
                            }));
                });
    }

    /** 写入或清除演示数据：演示数据全部带「演示」标识，可随时精确回滚。 */
    private void onDemoRowClick() {
        Context context = requireContext();
        if (DemoDataSeeder.hasDemoData(context)) {
            ConfirmDialog.show(context, "清除演示数据",
                    "将删除全部带「演示」标识的客户、任务、通话记录、知识库文档与回拨提醒，真实数据不受影响。",
                    "清除", true, () -> DemoDataSeeder.clear(context,
                            new RepositoryCallback<DemoDataSeeder.Summary>() {
                                @Override
                                public void onSuccess(DemoDataSeeder.Summary result) {
                                    if (!isAdded() || binding == null) {
                                        return;
                                    }
                                    toast("已清除演示数据");
                                    refreshValues();
                                }

                                @Override
                                public void onError(Throwable error) {
                                    toastError(error);
                                }
                            }));
            return;
        }
        ConfirmDialog.show(context, "写入演示数据",
                "将写入一批虚拟号码客户、演示任务、通话记录、知识库文档与回拨提醒，用于界面与链路自检；"
                        + "演示任务不会自动拨打，可随时一键清除。",
                "写入", false, () -> DemoDataSeeder.write(context,
                        new RepositoryCallback<DemoDataSeeder.Summary>() {
                            @Override
                            public void onSuccess(DemoDataSeeder.Summary result) {
                                if (!isAdded() || binding == null) {
                                    return;
                                }
                                toast("演示数据已写入，共 " + result.total() + " 条");
                                refreshValues();
                            }

                            @Override
                            public void onError(Throwable error) {
                                toastError(error);
                            }
                        }));
    }

    /** 导出客户名单与通话记录为 JSON 备份文件。 */
    private void exportData() {
        toast("正在导出完整备份…");
        SettingsExportHelper.export(requireContext(), new SettingsExportHelper.OnExportedListener() {
            @Override
            public void onExported(int customerCount, int recordCount, String path) {
                if (!isAdded()) {
                    return;
                }
                toast("已生成备份：" + customerCount + " 位客户、" + recordCount + " 条通话及明细");
                if (binding != null) {
                    binding.setExportValue.setText("最近备份：" + customerCount + " 位客户 · "
                            + recordCount + " 条通话 · " + path);
                }
                ConfirmDialog.show(requireContext(), "数据备份已生成",
                        "已保存完整 JSON 备份（含客户、通话转写明细、回拨与任务）：\n" + path
                                + "\n\n是否立即通过系统分享发送或另存为？",
                        "分享/保存", false, () -> {
                            if (!SettingsExportHelper.shareBackupFile(requireContext(), path)) {
                                toast("未能调起分享，文件已保存在：" + path);
                            }
                        });
            }

            @Override
            public void onFailed(Throwable error) {
                toastError(error);
            }
        });
    }

    // ---------------- 状态刷新 ----------------

    private final Runnable bailianSavedListener = this::refreshValues;

    private void refreshValues() {
        if (binding == null || !isAdded()) {
            return;
        }
        Context context = requireContext();
        SecurePrefsManager prefs = SecurePrefsManager.get(context);

        String apiKey = prefs.getBailianApiKey();
        binding.setBailianValue.setText(apiKey.isEmpty()
                ? "未配置" : "密钥 " + Logger.maskSecret(apiKey) + " · " + prefs.getBailianRegion());
        binding.setAiValue.setText(prefs.getLlmModel() + " · 纯云端 API");

        String mac = prefs.getBoundMac();
        binding.setHfpValue.setText(mac.isEmpty()
                ? "未绑定 · 广播名「" + prefs.getLocalName() + "」"
                : "MAC " + mac + " · 广播名「" + prefs.getLocalName() + "」");
        updateHfpChip(HfpBridgeController.get(context).currentState());

        int[] checkup = PermissionHelper.checkupCounts(context);
        boolean btEnabled = com.huixin.outbound.hardware.hfp.BluetoothStateHelper.isBluetoothEnabled(context);
        String prefix = btEnabled ? "本机蓝牙已开启" : "本机蓝牙未开启";
        binding.setAndroidValue.setText(prefix + " · " + checkup[0] + "/" + checkup[1] + " 项就绪");
        binding.setQaValue.setText(qaSummary(prefs));

        String name = prefs.getProfileName();
        String role = prefs.getProfileRole();
        binding.setProfileValue.setText(name.isEmpty()
                ? "未设置姓名" : name + (role.isEmpty() ? "" : " · " + role));
        bindProfileAvatar(context, prefs.getProfileAvatar());

        binding.setVersionValue.setText(versionText(context));
        binding.setDemoValue.setText(demoSummary(context));
    }

    /** 演示数据状态摘要：未写入时给出引导，已写入时展示条目数。 */
    private static String demoSummary(Context context) {
        if (!DemoDataSeeder.hasDemoData(context)) {
            return "未写入 · 点击一键写入界面自检数据";
        }
        DemoDataSeeder.Summary summary = DemoDataSeeder.storedSummary(context);
        return "已写入 " + summary.customers + " 客户 · " + summary.tasks + " 任务 · "
                + summary.records + " 通话 · " + summary.docs + " 文档\n点击可一键清除";
    }

    /** 质检与隐私摘要：全部取自真实偏好，未开启的项不展示。 */
    private static String qaSummary(SecurePrefsManager prefs) {
        List<String> parts = new ArrayList<>();
        if (prefs.isAutoSaveRecordingEnabled()) {
            parts.add("自动录音");
        }
        if (prefs.isAutoGenerateSummaryEnabled()) {
            parts.add("AI 纪要");
        }
        if (prefs.isSensitiveWordAlertEnabled()) {
            parts.add("敏感词预警");
        }
        if (prefs.isPhoneMaskEnabled()) {
            parts.add("号码脱敏");
        }
        return parts.isEmpty() ? "全部质检与隐私项已关闭" : String.join(" · ", parts);
    }

    /** 展示已保存的个人头像；未设置时回退为默认图标。 */
    private void bindProfileAvatar(Context context, String avatar) {
        if (avatar == null || avatar.trim().isEmpty()) {
            showFallbackAvatar(context);
            return;
        }
        if (avatar.startsWith("content:") || avatar.startsWith("file:") || avatar.startsWith("http")) {
            binding.setProfileAvatar.setBackground(null);
            binding.setProfileAvatar.setPadding(0, 0, 0, 0);
            binding.setProfileAvatar.setImageTintList(null);
            Glide.with(this).load(avatar).placeholder(R.drawable.ic_user)
                    .error(R.drawable.ic_user).circleCrop().into(binding.setProfileAvatar);
            return;
        }
        int resId = context.getResources().getIdentifier(avatar, "drawable", context.getPackageName());
        if (resId != 0) {
            binding.setProfileAvatar.setBackground(null);
            binding.setProfileAvatar.setPadding(0, 0, 0, 0);
            binding.setProfileAvatar.setImageTintList(null);
            Glide.with(this).load(resId).placeholder(R.drawable.ic_user)
                    .error(R.drawable.ic_user).circleCrop().into(binding.setProfileAvatar);
        } else {
            showFallbackAvatar(context);
        }
    }

    private void showFallbackAvatar(Context context) {
        int pad = Math.round(10 * context.getResources().getDisplayMetrics().density);
        binding.setProfileAvatar.setBackgroundResource(R.drawable.bg_squircle_orange);
        binding.setProfileAvatar.setPadding(pad, pad, pad, pad);
        binding.setProfileAvatar.setImageResource(R.drawable.ic_user);
        binding.setProfileAvatar.setImageTintList(
                ColorStateList.valueOf(ContextCompat.getColor(context, R.color.ink_on_brand)));
    }

    private void updateHfpChip(@Nullable HfpBridgeController.State state) {
        if (binding == null || !isAdded()) {
            return;
        }
        boolean connected = state != null && state.hfpConnected;
        boolean adapterReady = state != null && state.adapterReady();
        // 广播名与绑定状态一起展示：名称来自设置，改名后这里同步刷新，用户能直接看到生效值。
        SecurePrefsManager prefs = SecurePrefsManager.get(requireContext());
        String mac = prefs.getBoundMac();
        binding.setHfpValue.setText(mac.isEmpty()
                ? "未绑定 · 广播名「" + prefs.getLocalName() + "」"
                : "MAC " + mac + " · 广播名「" + prefs.getLocalName() + "」");
        // 「已连接」只在 HFP 服务链路（SLC）建立后出现；适配器插上但未连手机时显示「适配器就绪」
        int usbState = com.huixin.outbound.hardware.hfp.UsbBtDongleManager
                .getInstance(requireContext()).getState();
        boolean usbWaitAuth = usbState == com.huixin.outbound.hardware.hfp.UsbBtDongleManager.STATE_PERMISSION_REQUIRED
                || usbState == com.huixin.outbound.hardware.hfp.UsbBtDongleManager.STATE_PERMISSION_DENIED;
        String chipText = connected ? "已连接"
                : (adapterReady ? "适配器就绪" : (usbWaitAuth ? "USB 待授权" : "未连接"));
        int chipBg = connected ? R.drawable.bg_chip_green
                : ((adapterReady || usbWaitAuth) ? R.drawable.bg_chip_amber : R.drawable.bg_chip_neutral);
        int chipColorRes = connected ? R.color.semantic_green
                : ((adapterReady || usbWaitAuth) ? R.color.semantic_amber : R.color.ink_secondary);
        binding.setHfpChip.setText(chipText);
        binding.setHfpChip.setBackgroundResource(chipBg);
        binding.setHfpChip.setTextColor(ContextCompat.getColor(requireContext(), chipColorRes));
    }

    @SuppressWarnings("deprecation")
    private static String versionText(Context context) {
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? info.getLongVersionCode() : info.versionCode;
            return "v" + info.versionName + " (" + code + ")";
        } catch (PackageManager.NameNotFoundException error) {
            Logger.w("Settings", "读取版本信息失败", error);
            return "未知版本";
        }
    }
}
