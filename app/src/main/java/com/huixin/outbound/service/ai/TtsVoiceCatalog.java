package com.huixin.outbound.service.ai;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 统一语音音色目录、声线画像与模型适配解析器。
 *
 * <p>使「系统配置 → AI 音色」「智能体 → 播报音色」「Prompt 自称声线」保持四元一致，
 * 在 {@code qwen-audio-3.1-tts-flash} 与 {@code cosyvoice-v3-*} 下均按预设真实分化男女声线与年龄韵律。
 */
public final class TtsVoiceCatalog {

    public static final String DEFAULT_QWEN_VOICE = "longanhuan_v3.1";
    public static final String DEFAULT_COSY_VOICE = "longwan";

    private static final Set<String> COSY_ONLY_VOICES = new HashSet<>(Arrays.asList(
            "longwan", "longanyang", "longxiaochun", "longcheng", "longhua", "longshuo"
    ));

    /** 统一声线画像（绑定音色 ID、性别、年龄感、语速倾向，供 Prompt 与 UI 展示一致引用）。 */
    public static final class VoiceProfile {
        public final String label;
        public final String apiVoiceId;
        public final String genderLabel; // "男声" / "女声"
        public final String ageBand;     // 如 "青年（25岁左右）"
        public final String paceDesc;    // 如 "语速平稳"
        public final float baseRate;
        public final String timbreDesc;

        VoiceProfile(String label, String apiVoiceId, String genderLabel, String ageBand,
                     String paceDesc, float baseRate, String timbreDesc) {
            this.label = label;
            this.apiVoiceId = apiVoiceId;
            this.genderLabel = genderLabel;
            this.ageBand = ageBand;
            this.paceDesc = paceDesc;
            this.baseRate = baseRate;
            this.timbreDesc = timbreDesc;
        }

        public String uiBadge() {
            return genderLabel + " · " + ageBand + " · " + paceDesc;
        }

        public String formatPromptBlock() {
            return "# 你的声音（务必与自称语气一致）\n"
                    + genderLabel + "，" + ageBand + "，" + paceDesc
                    + "。客户听得见你的声音，自称、称呼分寸与说话质感必须贴合这个声线，绝不出现男名女声违和感。";
        }
    }

    /** 单条预设音色描述。 */
    public static final class Entry {
        public final String label;
        public final String qwenVoiceId;
        public final String cosyVoiceId;
        public final String genderLabel;
        public final String ageBand;
        public final String paceDesc;
        public final float baseRate;
        public final String personaTone;
        public final boolean recommended;

        Entry(String label, String qwenVoiceId, String cosyVoiceId,
              String genderLabel, String ageBand, String paceDesc, float baseRate,
              String personaTone, boolean recommended) {
            this.label = label;
            this.qwenVoiceId = qwenVoiceId;
            this.cosyVoiceId = cosyVoiceId;
            this.genderLabel = genderLabel;
            this.ageBand = ageBand;
            this.paceDesc = paceDesc;
            this.baseRate = baseRate;
            this.personaTone = personaTone;
            this.recommended = recommended;
        }
    }

    private static final List<Entry> PRESETS = Collections.unmodifiableList(Arrays.asList(
            new Entry(
                    "温柔女声·林悦",
                    "longanhuan_v3.1",
                    "longwan",
                    "女声",
                    "青年（26岁左右）",
                    "温暖松弛自然",
                    0.99f,
                    "声音温暖饱满，语调平稳放松，像日常电话聊聊。",
                    true),
            new Entry(
                    "沉稳男声·陈安",
                    "xunanchuan_v3.1",
                    "longanyang",
                    "男声",
                    "中青年（32岁左右）",
                    "低稳实在自然",
                    0.96f,
                    "温暖平稳男声顾问，中低音饱满，像日常聊生意。",
                    false),
            new Entry(
                    "亲切客服·周晴",
                    "longanlingxin_v3.1",
                    "longxiaochun",
                    "女声",
                    "轻熟顾问（27岁左右）",
                    "温暖圆润平稳",
                    0.98f,
                    "声音温暖圆润有呼吸感，松弛日常口吻，不播音腔。",
                    false),
            new Entry(
                    "活力女声·小欣",
                    "yuxiaoyun_v3.1",
                    "longhua",
                    "女声",
                    "青年（24岁左右）",
                    "自然利落不急",
                    1.00f,
                    "自然轻快不尖细，吐字放松，像熟人电话沟通。",
                    false),
            new Entry(
                    "播音女声·标准",
                    "longanfengyue_v3.1",
                    "longxiaochun",
                    "女声",
                    "轻熟（29岁左右）",
                    "清晰柔和实在",
                    0.98f,
                    "温润清晰女声，发音放松有呼吸感，不生硬朗读。",
                    false),
            new Entry(
                    "磁性男声·商务",
                    "anmingyuan_v3.1",
                    "longcheng",
                    "男声",
                    "成熟商务（35岁左右）",
                    "厚实平稳干脆",
                    0.95f,
                    "中低音厚实平稳，话风实在克制，像资深顾问。",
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

    /** 将设置页或智能体中配置的音色解析为当前 TTS 模型可用的真实百炼音色 ID。 */
    public static String resolveApiVoice(String configuredVoice, String ttsModel) {
        String voice = configuredVoice == null ? "" : configuredVoice.trim();
        boolean cosy = isCosyVoiceModel(ttsModel);
        Entry preset = findPreset(voice);
        if (preset != null) {
            return cosy ? preset.cosyVoiceId : preset.qwenVoiceId;
        }
        if (voice.isEmpty() || containsNonAscii(voice)) {
            return cosy ? DEFAULT_COSY_VOICE : DEFAULT_QWEN_VOICE;
        }
        if (cosy) {
            return voice.endsWith("_v3.1") ? DEFAULT_COSY_VOICE : voice;
        }
        return COSY_ONLY_VOICES.contains(voice) ? DEFAULT_QWEN_VOICE : voice;
    }

    /** 解析完整声线画像，供 Prompt 人设自称与界面联动展示。 */
    public static VoiceProfile resolveVoiceProfile(String configuredVoice, String ttsModel) {
        String resolvedId = resolveApiVoice(configuredVoice, ttsModel);
        Entry preset = findPreset(configuredVoice);
        if (preset != null) {
            return new VoiceProfile(preset.label, resolvedId, preset.genderLabel,
                    preset.ageBand, preset.paceDesc, preset.baseRate, preset.personaTone);
        }
        boolean maleCustom = "xunanchuan_v3.1".equals(resolvedId) || "anmingyuan_v3.1".equals(resolvedId)
                || "longanyang".equals(resolvedId) || "longcheng".equals(resolvedId) || "longshuo".equals(resolvedId);
        return new VoiceProfile(
                configuredVoice == null ? resolvedId : configuredVoice,
                resolvedId,
                maleCustom ? "男声" : "女声",
                maleCustom ? "中青年（32岁左右）" : "青年（27岁左右）",
                "语速平稳",
                1.00f,
                "");
    }

    /** 为选项弹窗生成副标题说明当前模型的实际音色映射。 */
    public static String describeOptionForModel(Entry entry, String ttsModel) {
        String voiceId = isCosyVoiceModel(ttsModel) ? entry.cosyVoiceId : entry.qwenVoiceId;
        return entry.genderLabel + " · " + entry.ageBand + " · 声线 " + voiceId;
    }

    /** 基于智能体人设与方言生成通话级简短 TTS 声音基准指令（留足空间给场景微调以控制在百炼百单位上限内）。 */
    public static String buildPersonaInstruction(String voiceId, String dialect) {
        StringBuilder builder = new StringBuilder();
        String trimmedDialect = dialect == null ? "" : dialect.trim();
        if (!trimmedDialect.isEmpty() && !"普通话".equals(trimmedDialect)) {
            builder.append("自然").append(trimmedDialect).append("口吻聊天。");
        }
        Entry preset = findPreset(voiceId);
        if (preset != null) {
            builder.append(preset.personaTone);
        }
        return BailianTtsClient.trimToUnitBudget(builder.toString().trim(), 70);
    }

    static float[] prosodyFor(String hangupReason, String stageName) {
        return prosodyFor(hangupReason, stageName, 0, 1.0f);
    }

    static float[] prosodyFor(String hangupReason, String stageName, int moodLevel, float baseRate) {
        NaturalSpeechController.ProsodyPlan plan =
                NaturalSpeechController.planBasic(hangupReason, stageName, moodLevel, baseRate);
        return new float[]{plan.rate, plan.pitch};
    }

    static String sceneCueFor(String hangupReason, String stageName) {
        return sceneCueFor(hangupReason, stageName, 0);
    }

    static String sceneCueFor(String hangupReason, String stageName, int moodLevel) {
        return NaturalSpeechController.planBasic(hangupReason, stageName, moodLevel, 1.0f).sceneCue;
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
