package com.huixin.outbound.ui.main;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.hardware.hfp.BluetoothDiscoverableActivity;
import com.huixin.outbound.hardware.hfp.UsbBtDongleManager;
import com.huixin.outbound.util.PermissionHelper;

/**
 * 新机 3 步引导：① 权限体检 ② USB 蓝牙配对 ③ 百炼 Key 配置。
 */
public final class OnboardingDialog {

    private static final int STEP_COUNT = 3;

    private OnboardingDialog() {
    }

    public static void show(Context context) {
        if (context == null) {
            return;
        }
        BottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        View content = LayoutInflater.from(context).inflate(R.layout.dialog_onboarding, null, false);
        dialog.setContentView(content);
        dialog.setCancelable(false);

        TextView stepIndicator = content.findViewById(R.id.onboardingStep);
        TextView title = content.findViewById(R.id.onboardingTitle);
        TextView description = content.findViewById(R.id.onboardingDesc);
        TextView primary = content.findViewById(R.id.onboardingPrimary);
        TextView skip = content.findViewById(R.id.onboardingSkip);

        final int[] step = {0};
        Runnable render = new Runnable() {
            @Override
            public void run() {
                stepIndicator.setText((step[0] + 1) + " / " + STEP_COUNT);
                switch (step[0]) {
                    case 0:
                        title.setText("第 1 步：权限体检");
                        description.setText("授予蓝牙、麦克风与通知权限，确保外呼链路可在后台稳定运行。Android 12 及以上需单独授予蓝牙权限。");
                        primary.setText(PermissionHelper.hasAll(context) ? "权限已就绪，下一步" : "去授权");
                        break;
                    case 1:
                        title.setText("第 2 步：连接 USB 蓝牙适配器");
                        description.setText("插入 USB 蓝牙适配器（OTG），系统会自动加载 Realtek 固件；随后在「硬件连接与蓝牙配对」中绑定目标手机，适配器会主动连上它。");
                        // 这里只代表适配器可用（USB 已打开），手机链路是否连上要看 HFP 状态，不能写「已连接」
                        primary.setText(UsbBtDongleManager.getInstance(context).getState()
                                == UsbBtDongleManager.STATE_CONNECTED ? "适配器已就绪，下一步" : "我已插入适配器");
                        break;
                    default:
                        title.setText("第 3 步：配置阿里云百炼");
                        description.setText("填写百炼 API Key（业务空间 WorkspaceId 选填，不填走公共域名，推荐华北2·北京），用于实时语音识别、对话大模型与语音合成。");
                        primary.setText("去配置");
                        break;
                }
            }
        };
        render.run();

        primary.setOnClickListener(v -> {
            if (step[0] == 0) {
                if (!PermissionHelper.hasAll(context)) {
                    if (context instanceof MainActivity) {
                        ((MainActivity) context).requestPermissionsAgain();
                    } else if (context instanceof Activity) {
                        PermissionHelper.openAppSettings(context);
                    }
                }
                step[0] = 1;
                render.run();
            } else if (step[0] == 1) {
                Intent intent = new Intent(context, BluetoothDiscoverableActivity.class);
                if (!(context instanceof Activity)) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                }
                try {
                    context.startActivity(intent);
                } catch (Exception ignored) {
                    // 设备无蓝牙适配器时跳过
                }
                step[0] = 2;
                render.run();
            } else {
                SecurePrefsManager.get(context).setOnboardingDone(true);
                dialog.dismiss();
                if (context instanceof MainNavigator) {
                    ((MainNavigator) context).openBailianKeyDialog();
                }
            }
        });

        skip.setOnClickListener(v -> {
            SecurePrefsManager.get(context).setOnboardingDone(true);
            dialog.dismiss();
        });

        dialog.show();
    }
}
