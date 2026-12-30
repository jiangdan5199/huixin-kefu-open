package com.huixin.outbound.service.ai;

/**
 * 通话级自然语流与动态韵律控制器（对应「声音质感 V2」第四章架构拆分）：
 * <p>把「长期音色画像（{@link TtsVoiceCatalog.VoiceProfile}）」、
 * 「当前对话状态（{@link SpeechMode}）」与「温和有界的 rate/pitch 韵律决策」解耦。
 * <p>设计铁律：
 * <ul>
 *   <li>常态保持自然电话语速（约 1.01–1.05）并随轮次做轻微音高浮动（±0.02），摆脱播音直线感；</li>
 *   <li>客户不耐烦时不加速抢答（稳住约 1.00，靠简短措辞提效，而不是飙快语速）；</li>
 *   <li>每句附加的场景指令严格保持在 15 字以内，配合 {@link BailianTtsClient} 确保不超百炼 100 单位上限。</li>
 * </ul>
 */
public final class NaturalSpeechController {

    /** 本轮对话所处的交流状态模式。 */
    public enum SpeechMode {
        OPENING_GREET,
        NORMAL,
        QUESTION_EXPLAIN,
        HESITANT_EASE,
        PROACTIVE_WARM,
        IMPATIENT_CONCISE,
        VALUE_CLARIFY,
        REFUSAL_SOFT,
        FAREWELL_CLEAN
    }

    /** 端内 A/B/C/D 音色对比试听方案。 */
    public enum AuditionPreset {
        DEFAULT_V2("默认质感", "按当前通话模型与 0.97/0.98 暖稳基准", -1f, -1f, "日常温暖松弛通话质感。"),
        WARM_STEADY("沉稳偏慢", "rate 0.96 · pitch 0.97（侧重厚度与松弛）", 0.96f, 0.97f, "声音沉稳圆润，略放缓像面对面交流。"),
        CLEAR_RELAXED("清晰柔和", "rate 0.98 · pitch 0.98（清晰不生硬）", 0.98f, 0.98f, "吐字自然清晰，平稳温和不播音腔。"),
        RAW_BASELINE("原声对照", "rate 1.00 · pitch 1.00（关闭韵律微调）", 1.00f, 1.00f, "");

        public final String label;
        public final String desc;
        public final float rateOverride;
        public final float pitchOverride;
        public final String sceneCue;

        AuditionPreset(String label, String desc, float rateOverride, float pitchOverride, String sceneCue) {
            this.label = label;
            this.desc = desc;
            this.rateOverride = rateOverride;
            this.pitchOverride = pitchOverride;
            this.sceneCue = sceneCue;
        }
    }

    /** 本轮实际送入 TTS 的韵律输出包。 */
    public static final class ProsodyPlan {
        public final SpeechMode mode;
        public final float rate;
        public final float pitch;
        public final String sceneCue;

        ProsodyPlan(SpeechMode mode, float rate, float pitch, String sceneCue) {
            this.mode = mode;
            this.rate = rate;
            this.pitch = pitch;
            this.sceneCue = sceneCue;
        }
    }

    /** 审计建议的五句全链路对比试听剧本：开场、答疑、权益、婉拒、道别。 */
    static final String[] FIVE_SCENE_TEST_LINES = new String[]{
            "喂，您好，我这边是慧欣的周晴。",
            "这个具体是按门店规模来配的，普通单店的话成本并不高。",
            "老客这边刚好有个八折和免费上门巡检，发您对照看一眼？",
            "没事，暂时不用也不着急，我就不占用您时间了。",
            "好的，那先不打扰您忙，回头有需要随时找我们。"
    };

    private NaturalSpeechController() {
    }

    /** 为通话第一句开场白计算自然电话声线策略。 */
    static ProsodyPlan planForOpening(TtsVoiceCatalog.VoiceProfile voiceProfile) {
        float base = voiceProfile == null || voiceProfile.baseRate <= 0f ? 1.0f : voiceProfile.baseRate;
        float rate = clampRate(1.02f * base);
        return new ProsodyPlan(SpeechMode.OPENING_GREET, rate, 0.99f, "拿手机随便打招呼，别播音腔。");
    }

    /** 综合挂断状态、阶段、客户情绪与对话大脑动作，生成温和有界的本轮韵律方案。 */
    static ProsodyPlan planForTurn(String hangupReason,
                                   String stageName,
                                   CustomerCallProfile profile,
                                   AdaptiveConversationBrain brain,
                                   TtsVoiceCatalog.VoiceProfile voiceProfile) {
        return planForTurn(hangupReason, stageName, profile, brain, voiceProfile, 0);
    }

    /** 同上，支持传入轮次号叠加轻量音高微浮（±0.02），避免整通电话落在同一条直线音高。 */
    static ProsodyPlan planForTurn(String hangupReason,
                                   String stageName,
                                   CustomerCallProfile profile,
                                   AdaptiveConversationBrain brain,
                                   TtsVoiceCatalog.VoiceProfile voiceProfile,
                                   int turnIndex) {
        int moodLevel = profile == null ? 0 : profile.getMoodLevel();
        float base = voiceProfile == null || voiceProfile.baseRate <= 0f ? 1.0f : voiceProfile.baseRate;
        ConversationState.Snapshot snap = brain == null ? null : brain.captureSnapshot();
        SpeechMode mode = resolveMode(hangupReason, stageName, moodLevel, snap);
        return buildPlan(mode, hangupReason, base, turnIndex);
    }

    static ProsodyPlan planBasic(String hangupReason, String stageName, int moodLevel, float baseRate) {
        SpeechMode mode = resolveMode(hangupReason, stageName, moodLevel, null);
        return buildPlan(mode, hangupReason, baseRate > 0f ? baseRate : 1.0f, 0);
    }

    static SpeechMode resolveMode(String hangupReason,
                                  String stageName,
                                  int moodLevel,
                                  ConversationState.Snapshot snap) {
        if ("CALLBACK".equals(hangupReason) || "REJECT".equals(hangupReason)
                || "WRONG_NUMBER".equals(hangupReason)) {
            return SpeechMode.REFUSAL_SOFT;
        }
        if ("MODEL_END".equals(hangupReason) || (stageName != null && stageName.contains("收口"))) {
            return SpeechMode.FAREWELL_CLEAN;
        }
        if (moodLevel >= 2 || (snap != null && snap.willingness == ConversationState.Willingness.UNWILLING)) {
            return SpeechMode.IMPATIENT_CONCISE;
        }
        if (snap != null && snap.willingness == ConversationState.Willingness.BUSY) {
            return SpeechMode.REFUSAL_SOFT;
        }
        if (moodLevel == 1 || (snap != null && snap.willingness == ConversationState.Willingness.HESITANT)) {
            return SpeechMode.HESITANT_EASE;
        }
        if (stageName != null && (stageName.contains("算账") || stageName.contains("权益")
                || stageName.contains("政策") || stageName.contains("方案"))) {
            return SpeechMode.VALUE_CLARIFY;
        }
        if (snap != null && snap.nextAction == ConversationState.ConversationAction.EXPLAIN_VALUE) {
            return SpeechMode.VALUE_CLARIFY;
        }
        if (snap != null && snap.nextAction == ConversationState.ConversationAction.DIRECT_ANSWER) {
            return SpeechMode.QUESTION_EXPLAIN;
        }
        if (snap != null && snap.willingness == ConversationState.Willingness.PROACTIVE) {
            return SpeechMode.PROACTIVE_WARM;
        }
        return SpeechMode.NORMAL;
    }

    private static ProsodyPlan buildPlan(SpeechMode mode, String hangupReason, float baseRate, int turnIndex) {
        float base = baseRate > 0f ? baseRate : 1.0f;
        float jitter = (((turnIndex & 0x7fffffff) % 3) - 1) * 0.02f;
        switch (mode) {
            case REFUSAL_SOFT: {
                boolean explicitHangup = "CALLBACK".equals(hangupReason) || "REJECT".equals(hangupReason);
                float rate = explicitHangup ? 0.94f : 0.96f;
                float pitch = explicitHangup ? 0.95f : 0.96f;
                return new ProsodyPlan(mode, clampRate(rate * base), pitch, "轻缓干脆收尾，尾音落下。");
            }
            case FAREWELL_CLEAN:
                return new ProsodyPlan(mode, clampRate(0.98f * base), 0.96f, "随口道别，尾音自然落下。");
            case IMPATIENT_CONCISE:
                // 客户急躁时稳住语速绝不跟着飙快，靠短句把话说干脆
                return new ProsodyPlan(mode, clampRate(1.00f * base), 0.97f, "短平干脆说重点，稳住别赶。");
            case HESITANT_EASE:
                return new ProsodyPlan(mode, clampRate(0.98f * base), clampPitch(0.97f + jitter * 0.5f), "放松慢半拍，别催对方。");
            case QUESTION_EXPLAIN:
                return new ProsodyPlan(mode, clampRate(1.02f * base), clampPitch(1.01f + jitter), "随口把事说清，别端着播音。");
            case VALUE_CLARIFY:
                return new ProsodyPlan(mode, clampRate(1.01f * base), clampPitch(0.98f + jitter), "实在口吻说重点，句尾别上扬。");
            case PROACTIVE_WARM:
                return new ProsodyPlan(mode, clampRate(1.04f * base), clampPitch(1.01f + jitter), "顺口自然聊，别刻意热情。");
            case OPENING_GREET:
                return new ProsodyPlan(mode, clampRate(1.02f * base), 0.99f, "拿手机随便打招呼，别播音腔。");
            case NORMAL:
            default:
                return new ProsodyPlan(mode, clampRate(1.03f * base), clampPitch(0.99f + jitter), "手机听筒随便聊，句尾自然落下。");
        }
    }

    public static ProsodyPlan planForAuditionPreset(AuditionPreset preset, TtsVoiceCatalog.VoiceProfile vp) {
        float base = vp == null || vp.baseRate <= 0f ? 1.0f : vp.baseRate;
        if (preset == null || preset == AuditionPreset.DEFAULT_V2) {
            return buildPlan(SpeechMode.NORMAL, null, base, 0);
        }
        return new ProsodyPlan(SpeechMode.NORMAL, clampRate(preset.rateOverride),
                preset.pitchOverride, preset.sceneCue);
    }

    private static float clampRate(float value) {
        return Math.max(0.5f, Math.min(2.0f, value));
    }

    private static float clampPitch(float value) {
        return Math.max(0.94f, Math.min(1.05f, value));
    }
}
