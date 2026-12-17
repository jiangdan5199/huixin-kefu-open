package com.huixin.outbound.ui.settings;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;

import com.google.android.material.slider.Slider;
import com.huixin.outbound.R;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.ui.common.ActionSheetPickerDialog;
import com.huixin.outbound.ui.common.TtsVoicePicker;
import com.huixin.outbound.ui.common.WindowInsetsHelper;
import com.huixin.outbound.ui.main.MainNavigator;
import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 「AI 模型与语音引擎」子页：模型只读摘要 + 音色/采样率/温度/max_tokens 配置。
 */
final class SettingsAiPage implements SettingsSubPageFragment.Page {

    private static final float TEMPERATURE_STEP = 0.05f;
    private static final float TEMPERATURE_FALLBACK = 0.72f;

    private final SettingsSubPageFragment host;
    private final List<Runnable> commits = new ArrayList<>();

    private View bannerView;
    private TextView asrValue;
    private TextView llmValue;
    private TextView ttsValue;
    private TextView sampleRateView;
    private TextView temperatureValue;
    private TextView keyMeta;
    private TextView keyValue;
    private TextView statusTitle;
    private TextView statusDesc;
    private TextView statusChip;
    private TextView voiceView;
    private EditText maxTokensInput;
    private EditText greetWindowInput;
    private Slider temperatureSlider;
    private TextView speedTestView;
    private TextView speedResultView;

    SettingsAiPage(SettingsSubPageFragment host) {
        this.host = host;
    }

    @Override
    public View createView(LayoutInflater inflater, ViewGroup parent) {
        View root = inflater.inflate(R.layout.set_sub_ai, parent, false);
        if (root instanceof ViewGroup) {
            WindowInsetsHelper.applyScrollBottomInset((ViewGroup) root);
        } else {
            WindowInsetsHelper.applyBottomInset(root);
        }
        Context context = host.requireContext();
        SecurePrefsManager prefs = SecurePrefsManager.get(context);

        bannerView = root.findViewById(R.id.setAiBanner);
        asrValue = root.findViewById(R.id.setAiAsrValue);
        llmValue = root.findViewById(R.id.setAiLlmValue);
        ttsValue = root.findViewById(R.id.setAiTtsValue);
        sampleRateView = root.findViewById(R.id.setAiSampleRate);
        temperatureValue = root.findViewById(R.id.setAiTemperatureValue);
        keyMeta = root.findViewById(R.id.setAiKeyMeta);
        keyValue = root.findViewById(R.id.setAiKeyValue);
        statusTitle = root.findViewById(R.id.setAiStatusTitle);
        statusDesc = root.findViewById(R.id.setAiStatusDesc);
        statusChip = root.findViewById(R.id.setAiStatusChip);
        voiceView = root.findViewById(R.id.setAiVoice);
        maxTokensInput = root.findViewById(R.id.setAiMaxTokens);
        greetWindowInput = root.findViewById(R.id.setAiGreetWindowMs);
        temperatureSlider = root.findViewById(R.id.setAiTemperature);
        // 范围与步长在代码中设置：Material Slider 的 valueFrom/valueTo/stepSize 走 android 命名空间，
        // 仅 API 26+ 存在，直接写在 XML 里会在 Android 7.0 上失效。
        temperatureSlider.setValueFrom(0f);
        temperatureSlider.setValueTo(1f);
        temperatureSlider.setStepSize(TEMPERATURE_STEP);

        commits.add(NumberPrefField.bind(maxTokensInput, 16, 2000, prefs::getLlmMaxTokens,
                prefs::setLlmMaxTokens));
        commits.add(NumberPrefField.bind(greetWindowInput, 0, 1500, prefs::getAnswerGreetWindowMs,
                prefs::setAnswerGreetWindowMs));
        root.findViewById(R.id.setAiResetDefaults).setOnClickListener(v -> {
            prefs.applyRecommendedCallDefaults();
            refresh();
            android.widget.Toast.makeText(context, "已恢复推荐通话参数", android.widget.Toast.LENGTH_SHORT).show();
        });
        voiceView.setOnClickListener(v -> TtsVoicePicker.show(context, true,
                prefs.getTtsVoice(), value -> {
                    prefs.setTtsVoice(value);
                    voiceView.setText(value);
                }));

        sampleRateView.setOnClickListener(v -> showSampleRatePicker(context, prefs));
        root.findViewById(R.id.setAiAsrRow).setOnClickListener(v -> showModelPicker(context,
                "实时语音识别模型", "8kHz 模型与蓝牙 HFP SCO 零重采样直连",
                BailianConfigDialog.ASR_MODELS, "fun-asr-flash-8k-realtime",
                prefs.getAsrModel(), value -> {
                    prefs.setAsrModel(value);
                    com.huixin.outbound.service.ai.BailianKeyVerifier.invalidate(context);
                    asrValue.setText(value);
                }));
        root.findViewById(R.id.setAiLlmRow).setOnClickListener(v -> showModelPicker(context,
                "对话大模型", "流式 SSE 输出，按标点切句送入 TTS",
                BailianConfigDialog.LLM_MODELS, "deepseek-v4.1-flash-1017",
                prefs.getLlmModel(), value -> {
                    prefs.setLlmModel(value);
                    com.huixin.outbound.service.ai.BailianKeyVerifier.invalidate(context);
                    llmValue.setText(value);
                }));
        root.findViewById(R.id.setAiTtsRow).setOnClickListener(v -> showModelPicker(context,
                "实时语音合成模型", "支持 instruction 情感控制与行内情感标签",
                BailianConfigDialog.TTS_MODELS, "qwen-audio-3.1-tts-flash",
                prefs.getTtsModel(), value -> {
                    prefs.setTtsModel(value);
                    com.huixin.outbound.service.ai.BailianKeyVerifier.invalidate(context);
                    ttsValue.setText(value);
                }));
        temperatureSlider.addOnChangeListener((slider, value, fromUser) -> {
            temperatureValue.setText(String.format(Locale.CHINA, "%.2f", value));
            if (fromUser) {
                prefs.setLlmTemperature(value);
            }
        });
        root.findViewById(R.id.setAiEditKey).setOnClickListener(v -> {
            MainNavigator navigator = host.navigator();
            if (navigator != null) {
                navigator.openBailianKeyDialog();
            }
        });
        root.findViewById(R.id.setAiKeyRow).setOnClickListener(v -> {
            MainNavigator navigator = host.navigator();
            if (navigator != null) {
                navigator.openBailianKeyDialog();
            }
        });

        speedTestView = root.findViewById(R.id.setAiSpeedTest);
        speedResultView = root.findViewById(R.id.setAiSpeedResult);
        speedTestView.setOnClickListener(v -> runSpeedTest());

        final Runnable configSavedListener = this::refresh;
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
                BailianConfigDialog.addSavedListener(configSavedListener);
                refresh();
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                BailianConfigDialog.removeSavedListener(configSavedListener);
            }
        });

        refresh();
        return root;
    }

    /** 真实发起 ASR / LLM / TTS 请求并计时，结果直接展示服务端返回。 */
    private void runSpeedTest() {
        if (speedResultView == null || !host.isAdded()) {
            return;
        }
        Context context = host.requireContext();
        SecurePrefsManager prefs = SecurePrefsManager.get(context);
        if (prefs.getBailianApiKey().isEmpty()) {
            speedResultView.setVisibility(View.VISIBLE);
            speedResultView.setText("请先配置百炼 API Key");
            return;
        }
        speedTestView.setEnabled(false);
        speedResultView.setVisibility(View.VISIBLE);
        speedResultView.setText("测速中…");
        new com.huixin.outbound.service.ai.BailianConnectivityTester(
                com.huixin.outbound.service.ai.BailianConfig.from(prefs)).run(result -> {
            if (!host.isAdded()) {
                return;
            }
            speedTestView.setEnabled(true);
            speedResultView.setVisibility(View.VISIBLE);
            speedResultView.setText(result.summary());
            speedResultView.setTextColor(ContextCompat.getColor(context,
                    result.allOk() ? R.color.semantic_green : R.color.semantic_danger));
        });
    }

    @Override
    public void refresh() {
        if (voiceView == null || !host.isAdded()) {
            return;
        }
        SecurePrefsManager prefs = SecurePrefsManager.get(host.requireContext());
        bannerView.setVisibility(prefs.hasBailianConfig() ? View.GONE : View.VISIBLE);
        bindKeyAndStatus(host.requireContext(), prefs);
        asrValue.setText(prefs.getAsrModel());
        llmValue.setText(prefs.getLlmModel());
        ttsValue.setText(prefs.getTtsModel());
        sampleRateView.setText(prefs.getTtsSampleRate() + " Hz");
        voiceView.setText(prefs.getTtsVoice());
        if (!maxTokensInput.hasFocus()) {
            maxTokensInput.setText(String.valueOf(prefs.getLlmMaxTokens()));
            maxTokensInput.setError(null);
        }
        if (!greetWindowInput.hasFocus()) {
            greetWindowInput.setText(String.valueOf(prefs.getAnswerGreetWindowMs()));
            greetWindowInput.setError(null);
        }

        float stored = prefs.getLlmTemperature();
        if (Float.isNaN(stored)) {
            stored = TEMPERATURE_FALLBACK;
        }
        float snapped = Math.round(stored / TEMPERATURE_STEP) * TEMPERATURE_STEP;
        snapped = Math.max(0f, Math.min(1f, snapped));
        temperatureSlider.setValue(snapped);
        temperatureValue.setText(String.format(Locale.CHINA, "%.2f", snapped));
    }

    @Override
    public void flush() {
        for (Runnable commit : commits) {
            commit.run();
        }
    }

    /** 绑定百炼密钥行与服务连通状态（仅依据本机真实配置，不展示任何虚构指标）。 */
    private void bindKeyAndStatus(Context context, SecurePrefsManager prefs) {
        String apiKey = prefs.getBailianApiKey();
        String workspace = prefs.getBailianWorkspaceId();
        keyMeta.setText(prefs.getBailianRegion() + " · "
                + (workspace.isEmpty() ? "公共域名（WorkspaceId 选填）" : workspace));
        keyValue.setText(apiKey.isEmpty() ? "未配置" : Logger.maskSecret(apiKey));
        keyValue.setTextColor(ContextCompat.getColor(context,
                apiKey.isEmpty() ? R.color.semantic_danger : R.color.semantic_green));

        boolean ready = prefs.hasBailianConfig();
        statusTitle.setText(ready ? "云端全双工通道已就绪" : "云端通道未就绪");
        statusDesc.setText(ready
                ? "ASR / LLM / TTS 统一走百炼接口 · 采样率 " + prefs.getTtsSampleRate() + " Hz"
                : "请先填写百炼 API Key（业务空间 ID 选填）");
        statusChip.setText(ready ? "已配置" : "待配置");
        statusChip.setBackgroundResource(ready ? R.drawable.bg_chip_green : R.drawable.bg_chip_amber);
        statusChip.setTextColor(ContextCompat.getColor(context,
                ready ? R.color.semantic_green : R.color.semantic_amber));
    }

    private void showModelPicker(Context context, String title, String subtitle,
                                 String[] models, String recommended, String current,
                                 java.util.function.Consumer<String> onPicked) {
        ActionSheetPickerDialog.show(context, title, subtitle,
                BailianConfigDialog.optionsOf(models, recommended), current,
                option -> onPicked.accept(option.value));
    }

    private void showSampleRatePicker(Context context, SecurePrefsManager prefs) {
        List<ActionSheetPickerDialog.Option> options = new ArrayList<>();
        options.add(new ActionSheetPickerDialog.Option("8000", "8000 Hz",
                "与蓝牙 HFP SCO 8kHz 直连，零重采样", true));
        options.add(new ActionSheetPickerDialog.Option("16000", "16000 Hz",
                "音质更清晰，需重采样后送入通话链路", false));
        ActionSheetPickerDialog.show(context, "TTS 采样率",
                "与通话链路保持一致可显著降低播报延迟", options,
                String.valueOf(prefs.getTtsSampleRate()), option -> {
                    try {
                        int rate = Integer.parseInt(option.value);
                        prefs.setTtsSampleRate(rate);
                        sampleRateView.setText(rate + " Hz");
                    } catch (NumberFormatException error) {
                        host.showError(error);
                    }
                });
    }
}
