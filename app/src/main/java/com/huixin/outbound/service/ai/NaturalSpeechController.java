package com.huixin.outbound.service.ai;

/**
 * 通话级自然语流与动态韵律控制器（对应「声音质感 V2」第四章架构拆分）：
 * <p>把「长期音色画像（{@link TtsVoiceCatalog.VoiceProfile}）」、
 * 「当前对话状态（{@link SpeechMode}）」与「温和有界的 rate/pitch 韵律决策」解耦。
 * <p>设计铁律：
 * <ul>
 *   <li>平时坚持温暖、平稳、略舒缓区间（rate 0.96–1.00，pitch 0.97–0.99），不做大幅跳变；</li>
 *   <li>客户不耐烦时不加速抢答（保持稳重干脆，靠简短措辞提效，而不是拉高语速）；</li>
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

    /** 为通话第一句开场白计算稳定温暖的声线策略。 */
    static ProsodyPlan planForOpening(TtsVoiceCatalog.VoiceProfile voiceProfile) {
        float base = voiceProfile == null || voiceProfile.baseRate <= 0f ? 1.0f : voiceProfile.baseRate;
        float rate = clampRate(0.98f * base);
        return new ProsodyPlan(SpeechMode.OPENING_GREET, rate, 0.98f, "温和接通打招呼，像日常电话。");
    }

    /** 综合挂断状态、阶段、客户情绪与对话大脑动作，生成温和有界的本轮韵律方案。 */
    static ProsodyPlan planForTurn(String hangupReason,
                                   String stageName,
                                   CustomerCallProfile profile,
                                   AdaptiveConversationBrain brain,
                                   TtsVoiceCatalog.VoiceProfile voiceProfile) {
        int moodLevel = profile == null ? 0 : profile.getMoodLevel();
        float base = voiceProfile == null || voiceProfile.baseRate <= 0f ? 1.0f : voiceProfile.baseRate;
        ConversationState.Snapshot snap = brain == null ? null : brain.captureSnapshot();
        SpeechMode mode = resolveMode(hangupReason, stageName, moodLevel, snap);
        return buildPlan(mode, hangupReason, base);
    }

    static ProsodyPlan planBasic(String hangupReason, String stageName, int moodLevel, float baseRate) {
        SpeechMode mode = resolveMode(hangupReason, stageName, moodLevel, null);
        return buildPlan(mode, hangupReason, baseRate > 0f ? baseRate : 1.0f);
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

    private static ProsodyPlan buildPlan(SpeechMode mode, String hangupReason, float baseRate) {
        float base = baseRate > 0f ? baseRate : 1.0f;
        switch (mode) {
            case REFUSAL_SOFT: {
                boolean explicitHangup = "CALLBACK".equals(hangupReason) || "REJECT".equals(hangupReason);
                float rate = explicitHangup ? 0.90f : 0.92f;
                float pitch = explicitHangup ? 0.95f : 0.96f;
                return new ProsodyPlan(mode, clampRate(rate * base), pitch, "声音轻缓诚恳，干脆礼貌结束。");
            }
            case FAREWELL_CLEAN:
                return new ProsodyPlan(mode, clampRate(0.95f * base), 0.98f, "自然干脆道别，尾音放松。");
            case IMPATIENT_CONCISE:
                // 客户急躁时稳住语速绝不跟着飙快，靠短句把话说干脆
                return new ProsodyPlan(mode, clampRate(0.99f * base), 0.98f, "说得短平干脆，直接讲重点。");
            case HESITANT_EASE:
                return new ProsodyPlan(mode, clampRate(0.96f * base), 0.98f, "语气平稳放慢，不催促对方。");
            case QUESTION_EXPLAIN:
                return new ProsodyPlan(mode, clampRate(0.97f * base), 0.98f, "像平时聊天把事讲清楚。");
            case VALUE_CLARIFY:
                return new ProsodyPlan(mode, clampRate(0.97f * base), 0.98f, "语气笃定实在，把账讲明白。");
            case PROACTIVE_WARM:
                return new ProsodyPlan(mode, clampRate(1.00f * base), 0.98f, "自然温和顺畅交流，不刻意热情。");
            case OPENING_GREET:
                return new ProsodyPlan(mode, clampRate(0.98f * base), 0.98f, "温和接通打招呼，像日常电话。");
            case NORMAL:
            default:
                return new ProsodyPlan(mode, clampRate(0.99f * base), 0.98f, "声音温暖平稳，像平时电话交流。");
        }
    }

    public static ProsodyPlan planForAuditionPreset(AuditionPreset preset, TtsVoiceCatalog.VoiceProfile vp) {
        float base = vp == null || vp.baseRate <= 0f ? 1.0f : vp.baseRate;
        if (preset == null || preset == AuditionPreset.DEFAULT_V2) {
            return buildPlan(SpeechMode.NORMAL, null, base);
        }
        return new ProsodyPlan(SpeechMode.NORMAL, clampRate(preset.rateOverride),
                preset.pitchOverride, preset.sceneCue);
    }

    private static float clampRate(float value) {
        return Math.max(0.5f, Math.min(2.0f, value));
    }
}
