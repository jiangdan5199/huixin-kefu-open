package com.huixin.outbound.ui.agents;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Typeface;
import android.media.MediaPlayer;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.databinding.AgentSheetAuditionBinding;
import com.huixin.outbound.service.ai.BailianConfig;
import com.huixin.outbound.service.ai.NaturalSpeechController;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.util.FormatUtil;
import com.huixin.outbound.util.Logger;

import java.io.IOException;

/**
 * 音色试听弹窗：仅当 assets 中确实存在该音色的试听音频时才播放，否则明确提示「试听不可用」。
 */
public final class AgentAuditionSheet {

    private static final String TAG = "AgentAudition";
    private static final String PREVIEW_DIR = "audio/preview";

    private AgentAuditionSheet() {
    }

    public static void show(Context context, AgentEntity agent) {
        if (context == null || agent == null) {
            return;
        }
        BottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        AgentSheetAuditionBinding binding = AgentSheetAuditionBinding.inflate(LayoutInflater.from(context));
        dialog.setContentView(binding.getRoot());

        String displayName = (agent.shortName == null || agent.shortName.trim().isEmpty())
                ? agent.name : agent.shortName.trim();
        binding.auditionTitle.setText(FormatUtil.orDash(displayName) + " · 音色试听");
        binding.auditionSubtitle.setText(FormatUtil.orDash(agent.name));
        binding.auditionVoice.setText("播报音色：" + FormatUtil.orDash(agent.voiceId));
        binding.auditionDialect.setText("语种 / 方言：" + FormatUtil.orDash(agent.dialect));
        binding.auditionBgAudio.setText("背景环境音：" + FormatUtil.orDash(agent.bgAudio)
                + "（音量 " + agent.bgVolume + "%）");
        binding.auditionInterrupt.setText("打断灵敏度：" + FormatUtil.orDash(agent.interruptLevel));

        String assetPath = findPreviewAsset(context, agent.voiceId);
        if (assetPath != null) {
            binding.auditionNote.setTextColor(context.getColor(R.color.ink_secondary));
            binding.auditionNote.setText("内置试听样本：" + assetPath);
            PreviewPlayer preview = new PreviewPlayer(context, assetPath, () -> {
                if (dialog.isShowing()) {
                    binding.auditionPlay.setText("播放试听");
                }
            });
            binding.auditionPlay.setOnClickListener(v ->
                    binding.auditionPlay.setText(preview.toggle() ? "停止试听" : "播放试听"));
            dialog.setOnDismissListener(d -> preview.stop());
        } else {
            BailianConfig bailian = BailianConfig.from(SecurePrefsManager.get(context));
            if (bailian.isConfigured()) {
                binding.auditionCompareBar.setVisibility(View.VISIBLE);
                binding.auditionNote.setTextColor(context.getColor(R.color.ink_secondary));
                binding.auditionNote.setText("百炼合成（" + bailian.getTtsModel() + " · "
                        + bailian.getTtsSampleRate() + "Hz）· "
                        + NaturalSpeechController.AuditionPreset.DEFAULT_V2.desc);
                binding.auditionPlay.setText("在线试听");
                OnlineTtsAuditionPlayer onlinePlayer = new OnlineTtsAuditionPlayer(
                        context, agent, bailian, (isPlaying, status) -> {
                    if (!dialog.isShowing()) {
                        return;
                    }
                    binding.auditionPlay.setText(isPlaying ? "停止试听" : "在线试听");
                    if (status != null && !status.isEmpty()) {
                        binding.auditionNote.setText(status);
                    }
                });
                final NaturalSpeechController.AuditionPreset[] selectedPreset = {
                        NaturalSpeechController.AuditionPreset.DEFAULT_V2
                };
                final boolean[] fiveScene = {false};
                TextView[] tabs = new TextView[]{
                        binding.auditionPresetDefault,
                        binding.auditionPresetWarm,
                        binding.auditionPresetClear,
                        binding.auditionPresetRaw
                };
                NaturalSpeechController.AuditionPreset[] presets = new NaturalSpeechController.AuditionPreset[]{
                        NaturalSpeechController.AuditionPreset.DEFAULT_V2,
                        NaturalSpeechController.AuditionPreset.WARM_STEADY,
                        NaturalSpeechController.AuditionPreset.CLEAR_RELAXED,
                        NaturalSpeechController.AuditionPreset.RAW_BASELINE
                };
                Runnable syncCompareUi = () -> {
                    for (int i = 0; i < tabs.length; i++) {
                        boolean active = presets[i] == selectedPreset[0];
                        tabs[i].setBackgroundResource(active ? R.drawable.bg_segmented_active : 0);
                        tabs[i].setTextColor(context.getColor(active ? R.color.ink_primary : R.color.ink_secondary));
                        tabs[i].setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
                    }
                    binding.auditionScriptToggle.setText(fiveScene[0]
                            ? "样本：五场景连测（开场/答疑/权益/婉拒/道别）"
                            : "样本：开场单句（点此切换五场景连测）");
                    onlinePlayer.setAuditionMode(selectedPreset[0], fiveScene[0]);
                };
                for (int i = 0; i < tabs.length; i++) {
                    final int idx = i;
                    tabs[i].setOnClickListener(v -> {
                        selectedPreset[0] = presets[idx];
                        onlinePlayer.stop();
                        syncCompareUi.run();
                        binding.auditionNote.setText("已切换「" + presets[idx].label + "」· " + presets[idx].desc);
                    });
                }
                binding.auditionScriptToggle.setOnClickListener(v -> {
                    fiveScene[0] = !fiveScene[0];
                    onlinePlayer.stop();
                    syncCompareUi.run();
                });
                syncCompareUi.run();
                binding.auditionPlay.setOnClickListener(v -> onlinePlayer.toggle());
                dialog.setOnDismissListener(d -> onlinePlayer.stop());
            } else {
                binding.auditionNote.setText("试听不可用：未内置该音色样本且尚未配置百炼 API Key，请先配置百炼密钥后再试听");
                binding.auditionPlay.setText("试听不可用");
                binding.auditionPlay.setEnabled(false);
                binding.auditionPlay.setBackgroundResource(R.drawable.bg_btn_primary_disabled);
            }
        }
        binding.auditionClose.setOnClickListener(v -> dialog.dismiss());
        dialog.show();
    }

    private static String findPreviewAsset(Context context, String voiceId) {
        String key = sanitize(voiceId);
        if (key.isEmpty()) {
            return null;
        }
        try {
            String[] files = context.getAssets().list(PREVIEW_DIR);
            if (files == null) {
                return null;
            }
            for (String file : files) {
                if (file == null) {
                    continue;
                }
                String name = file;
                int dot = name.lastIndexOf('.');
                if (dot > 0) {
                    name = name.substring(0, dot);
                }
                if (sanitize(name).equalsIgnoreCase(key)) {
                    return PREVIEW_DIR + "/" + file;
                }
            }
        } catch (IOException error) {
            Logger.w(TAG, "读取试听音频目录失败", error);
        }
        return null;
    }

    private static String sanitize(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            if (Character.isLetterOrDigit(c)) {
                builder.append(Character.toLowerCase(c));
            }
        }
        return builder.toString();
    }

    /** assets 试听音频播放器。 */
    private static final class PreviewPlayer {

        private final Context context;
        private final String assetPath;
        private final Runnable onStoppedCallback;
        private MediaPlayer player;

        PreviewPlayer(Context context, String assetPath, Runnable onStoppedCallback) {
            this.context = context.getApplicationContext();
            this.assetPath = assetPath;
            this.onStoppedCallback = onStoppedCallback;
        }

        /** @return true 表示已开始播放 */
        boolean toggle() {
            if (player != null) {
                stop();
                return false;
            }
            return start();
        }

        private boolean start() {
            MediaPlayer created = new MediaPlayer();
            try {
                AssetFileDescriptor descriptor = context.getAssets().openFd(assetPath);
                try {
                    created.setDataSource(descriptor.getFileDescriptor(),
                            descriptor.getStartOffset(), descriptor.getLength());
                } finally {
                    descriptor.close();
                }
                created.setOnCompletionListener(mp -> {
                    stop();
                    if (onStoppedCallback != null) {
                        onStoppedCallback.run();
                    }
                });
                created.prepare();
                created.start();
                player = created;
                return true;
            } catch (IOException | RuntimeException error) {
                Logger.w(TAG, "试听音频播放失败: " + assetPath, error);
                created.release();
                player = null;
                return false;
            }
        }

        void stop() {
            MediaPlayer current = player;
            player = null;
            if (current == null) {
                return;
            }
            try {
                current.stop();
            } catch (IllegalStateException error) {
                Logger.w(TAG, "试听音频停止失败", error);
            }
            current.release();
        }
    }
}
