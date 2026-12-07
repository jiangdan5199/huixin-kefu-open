package com.huixin.outbound.service.ai;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 统一语音音色目录与模型适配解析器。
 *
 * <p>使「系统配置 → AI 音色」与「智能体 → 播报音色」共享同一套人设声线，并在真正调用百炼
 * TTS {@code run-task} 时，按当前选择的 TTS 模型映射为实测兼容的底层音色 ID 与人设韵律指令。
 */
public final class TtsVoiceCatalog {

    public static final String DEFAULT_QWEN_VOICE = "longanhuan_v3.1";
    public static final String DEFAULT_COSY_VOICE = "longwan";

    private static final Set<String> COSY_ONLY_VOICES = new HashSet<>(Arrays.asList(
            "longwan", "longanyang", "longxiaochun", "longcheng", "longhua", "longshuo"
    ));

    /** 单条预设音色描述。 */
    public static final class Entry {
        public final String label;
        public final String qwenVoiceId;
        public final String cosyVoiceId;
        public final String personaTone;
        public final boolean recommended;

        Entry(String label, String qwenVoiceId, String cosyVoiceId,
              String personaTone, boolean recommended) {
            this.label = label;
            this.qwenVoiceId = qwenVoiceId;
            this.cosyVoiceId = cosyVoiceId;
            this.personaTone = personaTone;
            this.recommended = recommended;
        }
    }

    private static final List<Entry> PRESETS = Collections.unmodifiableList(Arrays.asList(
            new Entry(
                    "温柔女声·林悦",
                    DEFAULT_QWEN_VOICE,
                    "longwan",
                    "温柔亲切的电话女声顾问，语气温和自然、略带微笑感，像真人对话一样轻松。",
                    true),
            new Entry(
                    "沉稳男声·陈安",
                    DEFAULT_QWEN_VOICE,
                    "longanyang",
                    "沉稳专业的男声顾问，语速稳健真诚、条理清晰。",
                    false),
            new Entry(
                    "亲切客服·周晴",
                    DEFAULT_QWEN_VOICE,
                    "longxiaochun",
                    "亲切耐心的客服专员语气，柔和礼貌、共情力强。",
                    false),
            new Entry(
                    "活力女声·小欣",
                    DEFAULT_QWEN_VOICE,
                    "longwan",
                    "轻快有活力的电话沟通语气，简洁明快不生硬。",
                    false),
            new Entry(
                    "播音女声·标准",
                    DEFAULT_QWEN_VOICE,
                    "longxiaochun",
                    "吐字清晰标准的电话客服女声，语气平和大方。",
                    false),
            new Entry(
                    "磁性男声·商务",
                    DEFAULT_QWEN_VOICE,
                    "longcheng",
                    "成熟稳重的商务男声顾问，简明干练、分寸得体。",
                    false)
    ));

    private TtsVoiceCatalog() {
    }

    public static List<Entry> presets() {
        return PRESETS;
    }

    public static boolean isCosyVoiceModel(String ttsModel) {
        return ttsModel != null && ttsModel.toLowerCase(Locale.ROOT).contains("cosyvoice");
    }

    /** 查找匹配的预设音色；自定义音色 ID 返回 null。 */
    public static Entry findPreset(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        for (Entry entry : PRESETS) {
            if (entry.label.equals(trimmed)) {
                return entry;
            }
        }
        return null;
    }

    /** 将设置页或智能体中配置的音色解析为当前 TTS 模型实测可用的百炼音色 ID。 */
    public static String resolveApiVoice(String configuredVoice, String ttsModel) {
        String voice = configuredVoice == null ? "" : configuredVoice.trim();
        boolean cosy = isCosyVoiceModel(ttsModel);
        Entry preset = findPreset(voice);
        if (preset != null) {
            return cosy ? preset.cosyVoiceId : preset.qwenVoiceId;
        }
        if (voice.isEmpty()) {
            return cosy ? DEFAULT_COSY_VOICE : DEFAULT_QWEN_VOICE;
        }
        if (containsNonAscii(voice)) {
            return cosy ? DEFAULT_COSY_VOICE : DEFAULT_QWEN_VOICE;
        }
        if (cosy) {
            return voice.endsWith("_v3.1") ? DEFAULT_COSY_VOICE : voice;
        }
        return COSY_ONLY_VOICES.contains(voice) ? DEFAULT_QWEN_VOICE : voice;
    }

    /** 为选项弹窗生成副标题说明当前模型的实际路由策略。 */
    public static String describeOptionForModel(Entry entry, String ttsModel) {
        if (isCosyVoiceModel(ttsModel)) {
            return "CosyVoice 映射声线：" + entry.cosyVoiceId;
        }
        return "人设声线 · 当前模型走已验证音色 " + entry.qwenVoiceId + " 并随人设调整语气";
    }

    /** 基于智能体人设与方言生成通话级 TTS {@code instruction}（由人设动态驱动，无需手动填写）。 */
    public static String buildPersonaInstruction(String voiceId, String dialect) {
        StringBuilder builder = new StringBuilder();
        String trimmedDialect = dialect == null ? "" : dialect.trim();
        if (!trimmedDialect.isEmpty() && !"普通话".equals(trimmedDialect)) {
            builder.append("请用自然亲切的").append(trimmedDialect).append("口吻与对方电话沟通。");
        }
        Entry preset = findPreset(voiceId);
        if (preset != null) {
            builder.append(preset.personaTone);
        }
        return builder.toString().trim();
    }

    private static boolean containsNonAscii(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) > 0x7F) {
                return true;
            }
        }
        return false;
    }
}
