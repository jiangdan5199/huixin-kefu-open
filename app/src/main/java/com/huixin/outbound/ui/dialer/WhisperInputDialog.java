package com.huixin.outbound.ui.dialer;

import android.content.Context;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import com.huixin.outbound.R;
import com.huixin.outbound.databinding.DialDialogWhisperBinding;

import java.util.List;

/**
 * 人工耳语输入弹窗：文本仅注入 AI 上下文，客户不可见。
 *
 * <p>支持来自智能体配置的预设话术（每条一个芯片，点击直接填入输入框）。
 */
public final class WhisperInputDialog {

    public interface OnWhisperListener {
        void onWhisper(String text);
    }

    private WhisperInputDialog() {
    }

    public static void show(Context context, OnWhisperListener listener) {
        show(context, null, listener);
    }

    /** 展示耳语弹窗；presets 为智能体配置的预设话术（可为空）。 */
    public static void show(Context context, List<String> presets, OnWhisperListener listener) {
        if (context == null) {
            return;
        }
        DialDialogWhisperBinding binding = DialDialogWhisperBinding.inflate(LayoutInflater.from(context));
        AlertDialog dialog = new AlertDialog.Builder(context, R.style.Theme_HuixinOutbound_Dialog)
                .setView(binding.getRoot())
                .setCancelable(true)
                .create();

        if (presets != null && !presets.isEmpty()) {
            binding.whisperPresetScroll.setVisibility(View.VISIBLE);
            for (String preset : presets) {
                if (preset == null || preset.trim().isEmpty()) {
                    continue;
                }
                TextView chip = new TextView(context);
                chip.setText(preset.trim());
                chip.setTextSize(12f);
                chip.setTextColor(context.getColor(R.color.brand_primary));
                chip.setBackgroundResource(R.drawable.bg_chip_brand);
                chip.setPadding(dp(context, 10), dp(context, 6), dp(context, 10), dp(context, 6));
                chip.setOnClickListener(v -> binding.whisperInput.setText(preset.trim()));
                binding.whisperPresetRow.addView(chip);
                LinearLayoutParamsHelper.applyMarginEnd(chip, dp(context, 8));
            }
        } else {
            binding.whisperPresetScroll.setVisibility(View.GONE);
        }

        binding.whisperCancel.setOnClickListener(v -> dialog.dismiss());
        binding.whisperSend.setOnClickListener(v -> {
            String text = binding.whisperInput.getText() == null
                    ? "" : binding.whisperInput.getText().toString().trim();
            if (TextUtils.isEmpty(text)) {
                Toast.makeText(context, "请输入耳语内容", Toast.LENGTH_SHORT).show();
                return;
            }
            dialog.dismiss();
            if (listener != null) {
                listener.onWhisper(text);
            }
        });
        dialog.show();
    }

    private static int dp(Context context, int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 仅为芯片设置右侧间距，避免引入额外布局依赖。 */
    private static final class LinearLayoutParamsHelper {
        static void applyMarginEnd(View view, int marginEnd) {
            if (view.getLayoutParams() instanceof android.widget.LinearLayout.LayoutParams) {
                android.widget.LinearLayout.LayoutParams params =
                        (android.widget.LinearLayout.LayoutParams) view.getLayoutParams();
                params.setMarginEnd(marginEnd);
                view.setLayoutParams(params);
            }
        }
    }
}
