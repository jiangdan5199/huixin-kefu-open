package com.huixin.outbound.ui.common;

import android.content.Context;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import com.huixin.outbound.R;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.service.ai.TtsVoiceCatalog;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 播报音色统一选择器：系统 AI 设置与智能体语音设置共用一套人设音色库。
 */
public final class TtsVoicePicker {

    private static final String OPTION_CUSTOM = "__custom__";

    private TtsVoicePicker() {
    }

    public static void show(Context context, boolean allowCustom, String currentValue,
                            Consumer<String> onPicked) {
        if (context == null || onPicked == null) {
            return;
        }
        String ttsModel = SecurePrefsManager.get(context).getTtsModel();
        boolean cosy = TtsVoiceCatalog.isCosyVoiceModel(ttsModel);
        String subtitle = cosy
                ? "与智能体共享人设音色，CosyVoice 模型直连对应男女声线"
                : "与智能体共享音色；情感由大模型按人设实时表达，当前 Qwen 模型统一走已验证声线";

        List<ActionSheetPickerDialog.Option> options = new ArrayList<>();
        for (TtsVoiceCatalog.Entry entry : TtsVoiceCatalog.presets()) {
            options.add(new ActionSheetPickerDialog.Option(
                    entry.label,
                    entry.label,
                    TtsVoiceCatalog.describeOptionForModel(entry, ttsModel),
                    entry.recommended));
        }
        if (allowCustom) {
            options.add(new ActionSheetPickerDialog.Option(
                    TtsVoiceCatalog.DEFAULT_QWEN_VOICE,
                    "longanhuan_v3.1（Qwen-Audio 默认）",
                    "阿里云百炼 Qwen-Audio 3.1 原生已验证音色 ID",
                    false));
            options.add(new ActionSheetPickerDialog.Option(
                    OPTION_CUSTOM,
                    "自定义音色 ID…",
                    "填写声音复刻或百炼控制台已验证的音色 ID",
                    false));
        }

        ActionSheetPickerDialog.show(context, "选择播报音色", subtitle,
                options, currentValue, option -> {
                    if (OPTION_CUSTOM.equals(option.value)) {
                        showCustomVoiceDialog(context, currentValue, onPicked);
                    } else {
                        onPicked.accept(option.value);
                    }
                });
    }

    private static void showCustomVoiceDialog(Context context, String currentValue,
                                              Consumer<String> onPicked) {
        int padH = dp(context, 20);
        int padV = dp(context, 8);
        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(padH, padV, padH, 0);

        EditText input = new EditText(context);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setSingleLine(true);
        input.setHint("例如：longanhuan_v3.1 或专属复刻音色 ID");
        if (currentValue != null && TtsVoiceCatalog.findPreset(currentValue) == null) {
            input.setText(currentValue);
        }
        container.addView(input);

        AlertDialog dialog = new AlertDialog.Builder(context, R.style.Theme_HuixinOutbound_Dialog)
                .setTitle("自定义音色 ID")
                .setMessage("请填写当前百炼 TTS 模型可用的音色 ID（建议先用接口测速确认可用）")
                .setView(container)
                .setNegativeButton(R.string.common_cancel, null)
                .setPositiveButton("确定", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = input.getText() == null ? "" : input.getText().toString().trim();
            if (value.isEmpty()) {
                Toast.makeText(context, "请输入音色 ID", Toast.LENGTH_SHORT).show();
                return;
            }
            dialog.dismiss();
            onPicked.accept(value);
        }));
        dialog.show();
    }

    private static int dp(Context context, int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}
