package com.huixin.outbound.ui.settings;

import android.content.Context;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.text.method.HideReturnsTransformationMethod;
import android.text.method.PasswordTransformationMethod;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.service.ai.BailianConfig;
import com.huixin.outbound.service.ai.BailianConnectivityTester;
import com.huixin.outbound.service.ai.BailianKeyVerifier;
import com.huixin.outbound.ui.common.ActionSheetPickerDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 阿里云百炼配置弹窗：API Key（加密存储与显隐切换）、WorkspaceId、地域、三段模型与连通实测。
 */
public final class BailianConfigDialog {

    private static final String TAG = "BailianConfig";

    private static final String[] REGIONS = {"cn-beijing", "ap-southeast-1"};
    static final String[] ASR_MODELS = {
            "fun-asr-flash-8k-realtime",
            "qwen-audio-3.1-asr-flash-streaming",
            "fun-asr-realtime"
    };
    static final String[] LLM_MODELS = {
            "deepseek-v4.1-flash-1017",
            "deepseek-v4.1-flash",
            "qwen-plus-latest",
            "qwen-plus"
    };
    static final String[] TTS_MODELS = {
            "qwen-audio-3.1-tts-flash",
            "qwen-audio-3.1-tts-plus",
            "cosyvoice-v3-flash"
    };

    private static final List<Runnable> SAVED_LISTENERS = new CopyOnWriteArrayList<>();

    public static void addSavedListener(Runnable listener) {
        if (listener != null && !SAVED_LISTENERS.contains(listener)) {
            SAVED_LISTENERS.add(listener);
        }
    }

    public static void removeSavedListener(Runnable listener) {
        SAVED_LISTENERS.remove(listener);
    }

    private BailianConfigDialog() {
    }

    public static void show(Context context) {
        if (context == null) {
            return;
        }
        SecurePrefsManager prefs = SecurePrefsManager.get(context);
        HuixinBottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        dialog.expandOnShow();
        View content = LayoutInflater.from(context).inflate(R.layout.dialog_bailian_config, null, false);
        dialog.setContentView(content);

        View closeButton = content.findViewById(R.id.bailianClose);
        EditText apiKeyInput = content.findViewById(R.id.bailianApiKey);
        ImageView toggleKeyBtn = content.findViewById(R.id.bailianToggleKey);
        EditText workspaceInput = content.findViewById(R.id.bailianWorkspaceId);
        TextView regionValue = content.findViewById(R.id.bailianRegionValue);
        TextView asrValue = content.findViewById(R.id.bailianAsrValue);
        TextView llmValue = content.findViewById(R.id.bailianLlmValue);
        TextView ttsValue = content.findViewById(R.id.bailianTtsValue);
        TextView verifyButton = content.findViewById(R.id.bailianVerify);
        TextView saveButton = content.findViewById(R.id.bailianSave);
        TextView cancelButton = content.findViewById(R.id.bailianCancel);
        TextView hintView = content.findViewById(R.id.bailianHint);

        apiKeyInput.setText(prefs.getBailianApiKey());
        apiKeyInput.setTransformationMethod(PasswordTransformationMethod.getInstance());
        workspaceInput.setText(prefs.getBailianWorkspaceId());
        regionValue.setText(prefs.getBailianRegion());
        asrValue.setText(prefs.getAsrModel());
        llmValue.setText(prefs.getLlmModel());
        ttsValue.setText(prefs.getTtsModel());
        hintView.setText("当前密钥：" + (prefs.getBailianApiKey().isEmpty() ? "未配置"
                : Logger.maskSecret(prefs.getBailianApiKey())));

        final boolean[] keyVisible = {false};
        toggleKeyBtn.setOnClickListener(v -> {
            keyVisible[0] = !keyVisible[0];
            int cursor = apiKeyInput.getSelectionEnd();
            apiKeyInput.setTransformationMethod(keyVisible[0]
                    ? HideReturnsTransformationMethod.getInstance()
                    : PasswordTransformationMethod.getInstance());
            if (cursor >= 0) {
                apiKeyInput.setSelection(Math.min(cursor, apiKeyInput.getText().length()));
            }
            toggleKeyBtn.setImageResource(keyVisible[0] ? R.drawable.ic_eye : R.drawable.ic_eye_off);
            toggleKeyBtn.setImageTintList(ColorStateList.valueOf(context.getColor(
                    keyVisible[0] ? R.color.brand_primary : R.color.ink_muted)));
        });

        regionValue.setOnClickListener(v -> ActionSheetPickerDialog.show(context, "选择地域",
                "推荐全部部署在同一地域，避免跨区网络抖动",
                optionsOf(REGIONS, "cn-beijing"), regionValue.getText().toString(),
                option -> regionValue.setText(option.value)));

        asrValue.setOnClickListener(v -> ActionSheetPickerDialog.show(context, "实时语音识别模型",
                "8kHz 模型与蓝牙 HFP SCO 零重采样直连",
                optionsOf(ASR_MODELS, "fun-asr-flash-8k-realtime"), asrValue.getText().toString(),
                option -> asrValue.setText(option.value)));

        llmValue.setOnClickListener(v -> ActionSheetPickerDialog.show(context, "对话大模型",
                "流式 SSE 输出，按标点切句送入 TTS",
                optionsOf(LLM_MODELS, "deepseek-v4.1-flash-1017"), llmValue.getText().toString(),
                option -> llmValue.setText(option.value)));

        ttsValue.setOnClickListener(v -> ActionSheetPickerDialog.show(context, "实时语音合成模型",
                "支持 instruction 情感控制与行内情感标签",
                optionsOf(TTS_MODELS, "qwen-audio-3.1-tts-flash"), ttsValue.getText().toString(),
                option -> ttsValue.setText(option.value)));

        final boolean[] dismissed = {false};
        dialog.setOnDismissListener(d -> dismissed[0] = true);

        verifyButton.setOnClickListener(v -> {
            String apiKey = apiKeyInput.getText().toString().trim();
            String workspaceId = workspaceInput.getText().toString().trim();
            if (apiKey.isEmpty()) {
                hintView.setTextColor(context.getColor(R.color.semantic_danger));
                hintView.setText("请先输入 API Key 再验证");
                return;
            }
            String keyErr = BailianConfig.validateApiKey(apiKey);
            if (keyErr != null) {
                hintView.setTextColor(context.getColor(R.color.semantic_danger));
                hintView.setText(keyErr);
                apiKeyInput.setError(keyErr);
                return;
            }
            String wsErr = BailianConfig.validateWorkspaceId(workspaceId);
            if (wsErr != null) {
                hintView.setTextColor(context.getColor(R.color.semantic_danger));
                hintView.setText(wsErr);
                workspaceInput.setError(wsErr);
                return;
            }
            verifyButton.setEnabled(false);
            verifyButton.setText("验证中…");
            hintView.setTextColor(context.getColor(R.color.ink_secondary));
            hintView.setText("正在实测 LLM / ASR / TTS 三链路连通性…");

            BailianConfig draft = BailianConfig.createDraft(
                    apiKey,
                    workspaceId,
                    regionValue.getText().toString(),
                    asrValue.getText().toString(),
                    llmValue.getText().toString(),
                    ttsValue.getText().toString(),
                    prefs);
            new BailianConnectivityTester(draft).run(result -> {
                if (dismissed[0] || !dialog.isShowing()) {
                    return;
                }
                verifyButton.setEnabled(true);
                verifyButton.setText("验证连通");
                boolean ok = result != null && result.allOk();
                hintView.setTextColor(context.getColor(
                        ok ? R.color.semantic_green : R.color.semantic_danger));
                hintView.setText(result == null ? "验证无响应" : result.summary());
            });
        });

        closeButton.setOnClickListener(v -> dialog.dismiss());
        cancelButton.setOnClickListener(v -> dialog.dismiss());
        saveButton.setOnClickListener(v -> {
            String apiKey = apiKeyInput.getText().toString().trim();
            String workspaceId = workspaceInput.getText().toString().trim();
            String keyErr = BailianConfig.validateApiKey(apiKey);
            if (keyErr != null) {
                hintView.setTextColor(context.getColor(R.color.semantic_danger));
                hintView.setText(keyErr);
                apiKeyInput.setError(keyErr);
                apiKeyInput.requestFocus();
                return;
            }
            String wsErr = BailianConfig.validateWorkspaceId(workspaceId);
            if (wsErr != null) {
                hintView.setTextColor(context.getColor(R.color.semantic_danger));
                hintView.setText(wsErr);
                workspaceInput.setError(wsErr);
                workspaceInput.requestFocus();
                return;
            }
            prefs.setBailianApiKey(apiKey);
            prefs.setBailianWorkspaceId(workspaceId);
            prefs.setBailianRegion(regionValue.getText().toString());
            prefs.setAsrModel(asrValue.getText().toString());
            prefs.setLlmModel(llmValue.getText().toString());
            prefs.setTtsModel(ttsValue.getText().toString());
            BailianKeyVerifier.invalidate(context);
            Logger.i(TAG, "bailian config saved, key=" + Logger.maskSecret(apiKey)
                    + " workspace=" + (TextUtils.isEmpty(workspaceId) ? "empty" : "set"));
            for (Runnable listener : SAVED_LISTENERS) {
                listener.run();
            }
            dialog.dismiss();
        });

        dialog.show();
    }

    static List<ActionSheetPickerDialog.Option> optionsOf(String[] values, String recommended) {
        List<ActionSheetPickerDialog.Option> options = new ArrayList<>();
        for (String value : values) {
            options.add(new ActionSheetPickerDialog.Option(value, value, "", value.equals(recommended)));
        }
        return options;
    }
}
