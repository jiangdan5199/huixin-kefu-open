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
                    "语速平稳自然",
                    1.00f,
                    "像熟人打电话一样随和自然的真人女声，语速平稳带呼吸停顿，完全不要播音腔或机械客服味。",
                    true),
            new Entry(
                    "沉稳男声·陈安",
                    "xunanchuan_v3.1",
                    "longanyang",
                    "男声",
                    "中青年（32岁左右）",
                    "语速沉稳实在",
                    0.96f,
                    "自然平和的真人男声顾问，语气真诚接地气、像朋友聊天一样实在，不端着不背稿。",
                    false),
            new Entry(
                    "亲切客服·周晴",
                    "longanlingxin_v3.1",
                    "longxiaochun",
                    "女声",
                    "青年（25岁左右）",
                    "语速温和亲切",
                    0.99f,
                    "自然邻家感的真人聊天口吻，语气放松亲切、带真实生活呼吸感，绝不拿腔拿调像客服机器人。",
                    false),
            new Entry(
                    "活力女声·小欣",
                    "yuxiaoyun_v3.1",
                    "longhua",
                    "女声",
                    "青年（23岁左右）",
                    "语速偏快利落",
                    1.05f,
                    "轻快接地气的真人聊天语气，口语停顿自然，像朋友在电话里聊日常。",
                    false),
            new Entry(
                    "播音女声·标准",
                    "longanfengyue_v3.1",
                    "longxiaochun",
                    "女声",
                    "青年（29岁左右）",
                    "发音清晰平稳",
                    1.00f,
                    "咬字清楚但语气松弛自然的电话沟通口吻，像真人日常交流一样平稳真实。",
                    false),
            new Entry(
                    "磁性男声·商务",
                    "anmingyuan_v3.1",
                    "longcheng",
                    "男声",
                    "成熟商务（35岁左右）",
                    "语速偏沉稳干脆",
                    0.95f,
                    "稳重接地气的商务熟人通话口吻，干脆实在、不念书面套话。",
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

    /** 基于智能体人设与方言生成通话级 TTS {@code instruction}。 */
    public static String buildPersonaInstruction(String voiceId, String dialect) {
        StringBuilder builder = new StringBuilder();
        String trimmedDialect = dialect == null ? "" : dialect.trim();
        if (!trimmedDialect.isEmpty() && !"普通话".equals(trimmedDialect)) {
            builder.append("请用自然亲切的").append(trimmedDialect).append("口吻像真人聊天一样沟通。");
        }
        Entry preset = findPreset(voiceId);
        if (preset != null) {
            builder.append(preset.personaTone);
        }
        return builder.toString().trim();
    }

    static float[] prosodyFor(String hangupReason, String stageName) {
        return prosodyFor(hangupReason, stageName, 0, 1.0f);
    }

    static float[] prosodyFor(String hangupReason, String stageName, int moodLevel, float baseRate) {
        float rate;
        float pitch;
        if ("CALLBACK".equals(hangupReason) || "REJECT".equals(hangupReason)) {
            rate = 0.90f;
            pitch = 0.95f;
        } else if ("MODEL_END".equals(hangupReason) || (stageName != null && stageName.contains("收口"))) {
            rate = 0.95f;
            pitch = 0.98f;
        } else if (moodLevel >= 2) {
            rate = 1.06f;
            pitch = 0.99f;
        } else if (stageName != null && (stageName.contains("算账") || stageName.contains("权益") || stageName.contains("政策"))) {
            rate = 0.97f;
            pitch = 1.01f;
        } else {
            rate = 1.04f;
            pitch = 1.02f;
        }
        float adjustedRate = Math.max(0.5f, Math.min(2.0f, rate * (baseRate > 0f ? baseRate : 1.0f)));
        return new float[]{adjustedRate, Math.max(0.5f, Math.min(2.0f, pitch))};
    }

    static String sceneCueFor(String hangupReason, String stageName) {
        return sceneCueFor(hangupReason, stageName, 0);
    }

    static String sceneCueFor(String hangupReason, String stageName, int moodLevel) {
        if ("CALLBACK".equals(hangupReason) || "REJECT".equals(hangupReason)) {
            return "声音放轻放缓，温和致歉干脆结束。";
        }
        if ("MODEL_END".equals(hangupReason)) {
            return "自然干脆地礼貌道别。";
        }
        if (moodLevel >= 2) {
            return "对方语气略急，说得更短平干脆不啰嗦。";
        }
        if (stageName != null && (stageName.contains("算账") || stageName.contains("权益") || stageName.contains("政策"))) {
            return "语气笃定实在，像熟人帮对方算清楚省钱账。";
        }
        if (stageName != null && stageName.contains("确认")) {
            return "语调自然微扬，像随口确认一声。";
        }
        return "";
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
