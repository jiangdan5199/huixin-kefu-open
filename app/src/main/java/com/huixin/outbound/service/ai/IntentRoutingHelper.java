package com.huixin.outbound.service.ai;

import android.content.Context;

import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.service.ai.dto.IntentClassification;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 意图分类 JSON 构造/解析与安全阈值判断（供 {@link StageIntentOrchestrator} 与单元测试共用）。
 */
final class IntentRoutingHelper {

    private static final String TAG = "StageOrchestrator";
    static final double MIN_INTENT_CONFIDENCE = 0.6d;
    static final double MIN_HANGUP_CONFIDENCE = 0.78d;
    static final String UTTERANCE_ON_TOPIC = "ON_TOPIC";
    static final String UTTERANCE_SMALL_TALK = "SMALL_TALK";
    static final String UTTERANCE_FILLER = "FILLER";

    /** 阶段流转判定结果：停留当前阶段、推进下一阶段、或终局收口挂断。 */
    enum StageTransitionAction {
        STAY,
        ADVANCE_NEXT,
        CLOSE_CALL
    }

    private static final Pattern EXPLICIT_GOODBYE_PATTERN =
            Pattern.compile("(?:再见|拜拜|先挂了|先挂啦|先这样吧|先这样|回聊|回头见|微信上见|微信聊|保持联系|您先忙|您忙您的|您忙着)(?:[，,、！!。.~～… ]*(?:再见|拜拜|您先忙|微信上见))*[！!。.~～… ]*$");
    private static final Pattern POLITE_BLESSING_END_PATTERN =
            Pattern.compile("(?:祝您[^？?]{0,16}(?:愉快|顺利|兴隆|顺心|健康|顺意|大吉)|先不打扰|就不打扰|不打扰您了|先不耽误您|不耽误您|您先忙[^？?]{0,14}(?:联系|再沟通|回电话))");
    private static final Pattern LAST_STAGE_WRAP_UP_PATTERN =
            Pattern.compile("(?:挂机后[^？?]{2,}|挂完电话[^？?]{2,}|挂断后[^？?]{2,}|先不打扰|就不打扰|不打扰您|那就先这样|微信上见|后续有需要[^？?]{1,8}联系)");
    private static final Pattern TRAILING_QUESTION_PATTERN =
            Pattern.compile("(?:吗|么|呢|怎么样|方不方便|可不可以|行不行|对不对|是不是)[？?！!。.~～… ]*$");
    private static final Pattern WH_QUESTION_CLAUSE_PATTERN =
            Pattern.compile("(?:什么时候|哪天|几点|哪个时间|什么时间|怎么称呼|贵姓|哪位)");

    private IntentRoutingHelper() {
    }

    static boolean isSmallTalk(IntentClassification classification) {
        return classification != null && UTTERANCE_SMALL_TALK.equalsIgnoreCase(classification.utteranceType);
    }

    static boolean isFiller(IntentClassification classification) {
        return classification != null && UTTERANCE_FILLER.equalsIgnoreCase(classification.utteranceType);
    }

    static boolean shouldAdvanceStage(IntentClassification classification) {
        return classification != null
                && classification.advanceStage
                && !isSmallTalk(classification)
                && !isFiller(classification);
    }

    /** 判断文本末尾是否仍在向客户发问，避免收尾提问未获答复前误挂断。 */
    static boolean endsWithQuestion(String reply) {
        if (reply == null) {
            return false;
        }
        String text = reply.trim();
        if (text.isEmpty()) {
            return false;
        }
        if (text.endsWith("？") || text.endsWith("?") || text.indexOf('？') >= 0 || text.indexOf('?') >= 0) {
            return true;
        }
        String[] clauses = text.split("[。！!；;\\n]+");
        int checked = 0;
        for (int i = clauses.length - 1; i >= 0 && checked < 2; i--) {
            String tail = clauses[i].trim();
            if (!tail.isEmpty()) {
                checked++;
                if (checked == 1 && TRAILING_QUESTION_PATTERN.matcher(tail).find()) {
                    return true;
                }
                if (WH_QUESTION_CLAUSE_PATTERN.matcher(tail).find()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 判断 AI 最新回复是否已经完成了礼貌道别/收尾承诺。
     * 仍在提问（含“吗/呢/？”）或仅说了“理解/好的/明白”等极短认可词时返回 false，避免误挂断。
     */
    static boolean isClosingFarewell(String reply, boolean isLastStage) {
        if (reply == null) {
            return false;
        }
        String text = reply.trim();
        if (text.isEmpty() || endsWithQuestion(text)) {
            return false;
        }
        int speakableLen = countSpeakableChars(text);
        if (speakableLen >= 4 && EXPLICIT_GOODBYE_PATTERN.matcher(text).find()) {
            return true;
        }
        if (speakableLen >= 6 && POLITE_BLESSING_END_PATTERN.matcher(text).find()) {
            return true;
        }
        return isLastStage && speakableLen >= 8 && LAST_STAGE_WRAP_UP_PATTERN.matcher(text).find();
    }

    private static int countSpeakableChars(String text) {
        return text.replaceAll("[\\s，。！？、,.!?~～…·:：;；\"'“”‘’()（）\\[\\]【】]", "").length();
    }

    /** 计算阶段流转动作；终局阶段必须已真正说出礼貌收尾/道别语才触发挂断，严禁单靠“理解/好的”误挂。 */
    static StageTransitionAction evaluateStageTransition(boolean isLastStage, String targetSlots, boolean slotsDone,
                                                         boolean modelAdvance, int turnsInStage,
                                                         int maxTurnsPerStage, String lastAiSentence) {
        if (isLastStage) {
            boolean hasExplicitSlots = targetSlots != null && !targetSlots.trim().isEmpty();
            if ((modelAdvance || (hasExplicitSlots && slotsDone))
                    && turnsInStage >= 1
                    && isClosingFarewell(lastAiSentence, true)) {
                return StageTransitionAction.CLOSE_CALL;
            }
            return StageTransitionAction.STAY;
        }
        if (modelAdvance || slotsDone || turnsInStage >= maxTurnsPerStage) {
            return StageTransitionAction.ADVANCE_NEXT;
        }
        return StageTransitionAction.STAY;
    }

    /** 构造意图分类器的 system/user 请求消息。 */
    static List<BailianLlmClient.Message> buildClassifierMessages(Context appContext, AiRuntimeConfig aiConfig,
                                                                  AgentStageEntity stage, String lastAiSentence,
                                                                  List<AgentGlobalIntentEntity> intents,
                                                                  String userText, boolean silenceProbe) {
        String stageName = stage == null || stage.stageName.isEmpty() ? "开场" : stage.stageName;
        String targetSlots = stage == null || stage.targetSlots.isEmpty() ? "无" : stage.targetSlots;
        String advanceCond = silenceProbe
                ? "静默探测中（advanceStage 必须为 false）"
                : (stage == null || stage.advanceCondition.isEmpty() ? "完成本阶段提问与确认" : stage.advanceCondition);
        String aiText = lastAiSentence == null || lastAiSentence.isEmpty()
                ? "无" : lastAiSentence.replace('\n', ' ');
        String prompt = PromptTemplates.render(
                PromptTemplates.load(appContext, PromptTemplates.INTENT_CLASSIFIER),
                PromptTemplates.vars(
                        "stage_name", stageName,
                        "target_slots", targetSlots,
                        "advance_condition", advanceCond,
                        "last_ai_text", aiText,
                        "enabled_intents_json", buildEnabledIntentsJson(aiConfig, intents),
                        "user_text", userText));
        List<BailianLlmClient.Message> messages = new ArrayList<>();
        messages.add(BailianLlmClient.Message.system("你是电话外呼实时意图路由器，只输出合法 JSON。"));
        messages.add(BailianLlmClient.Message.user(prompt));
        return messages;
    }

    static AgentGlobalIntentEntity prefilter(String userText, List<AgentGlobalIntentEntity> intents) {
        return prefilter(userText, intents, null);
    }

    static AgentGlobalIntentEntity prefilter(String userText, List<AgentGlobalIntentEntity> intents,
                                           AiRuntimeConfig aiConfig) {
        if (userText == null) {
            return null;
        }
        String normalized = userText.replaceAll("\\s+", "");
        if (normalized.length() < 2) {
            return null;
        }
        if (intents != null) {
            for (AgentGlobalIntentEntity intent : intents) {
                if (intent == null || !intent.enabled) {
                    continue;
                }
                if (matchesTriggerExamples(normalized, intent.triggerExamples)) {
                    return intent;
                }
            }
        }
        if (aiConfig != null) {
            for (AiRuntimeConfig.SystemIntent sys : aiConfig.systemIntents()) {
                if (sys != null && matchesTriggerExamples(normalized, sys.triggerExamples)) {
                    AgentGlobalIntentEntity hit = new AgentGlobalIntentEntity();
                    hit.intentName = sys.name;
                    hit.actionType = sys.actionType;
                    hit.triggerExamples = sys.triggerExamples;
                    hit.enabled = true;
                    return hit;
                }
            }
        }
        return null;
    }

    /**
     * 判断该轮是否需要先关闭播报闸门等待分类器裁决（仅在短句、敷衍、异议/挂断歧义词时等待，
     * 明确的正向口语答复直接边生成边吐音，削减 500ms+ 死寂等待）。
     */
    static boolean shouldGateForClassification(String userText) {
        if (userText == null) {
            return true;
        }
        String compact = BargeInSpeechTracker.normalizeForBargeIn(userText);
        if (compact.length() <= 4) {
            return true;
        }
        return compact.contains("不用") || compact.contains("不需") || compact.contains("不考虑")
                || compact.contains("再见") || compact.contains("拜拜") || compact.contains("别打")
                || compact.contains("在忙") || compact.contains("开车") || compact.contains("开会")
                || compact.contains("打错") || compact.contains("人工") || compact.contains("微信")
                || compact.contains("太贵") || compact.contains("考虑") || compact.contains("不方便");
    }

    private static boolean matchesTriggerExamples(String normalizedText, String triggerExamples) {
        String examples = triggerExamples == null ? "" : triggerExamples;
        for (String example : examples.split("[,，;；\\n]+")) {
            String keyword = example.trim().replaceAll("\\s+", "");
            if (keyword.length() >= 2 && normalizedText.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    static boolean isSystemIntentId(AiRuntimeConfig aiConfig, String intentId) {
        if (intentId == null || intentId.isEmpty() || aiConfig == null) {
            return false;
        }
        for (AiRuntimeConfig.SystemIntent intent : aiConfig.systemIntents()) {
            if (intent.id.equals(intentId)) {
                return true;
            }
        }
        return false;
    }

    static String systemIntentName(AiRuntimeConfig aiConfig, String actionType) {
        if (aiConfig != null) {
            for (AiRuntimeConfig.SystemIntent intent : aiConfig.systemIntents()) {
                if (intent.actionType.equals(actionType)) {
                    return intent.name;
                }
            }
        }
        return "结束通话";
    }

    static AgentGlobalIntentEntity findIntent(List<AgentGlobalIntentEntity> intents, String intentId) {
        if (intentId == null || intentId.isEmpty() || intents == null) {
            return null;
        }
        for (AgentGlobalIntentEntity intent : intents) {
            if (intent != null && (String.valueOf(intent.id).equals(intentId) || intent.intentName.equals(intentId))) {
                return intent;
            }
        }
        return null;
    }

    static int findStageIndex(List<AgentStageEntity> stages, long targetStageId) {
        if (stages == null || stages.isEmpty()) {
            return 0;
        }
        for (int i = 0; i < stages.size(); i++) {
            if (stages.get(i).id == targetStageId) {
                return i;
            }
        }
        return stages.size() - 1;
    }

    static boolean isHangupAction(String actionType) {
        return AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP.equals(actionType)
                || AgentGlobalIntentEntity.ACTION_REJECT_HANGUP.equals(actionType)
                || StageIntentOrchestrator.ACTION_END_CALL.equals(actionType)
                || StageIntentOrchestrator.ACTION_WRONG_NUMBER.equals(actionType);
    }

    static boolean isHumanHandoffClassification(IntentClassification classification) {
        return classification != null
                && (StageIntentOrchestrator.ACTION_HUMAN_HANDOFF.equals(classification.actionType)
                || "sys_human_handoff".equals(classification.intentId));
    }

    static boolean isWrongNumberClassification(IntentClassification classification) {
        return classification != null
                && (StageIntentOrchestrator.ACTION_WRONG_NUMBER.equals(classification.actionType)
                || "sys_wrong_number".equals(classification.intentId));
    }

    static boolean isEndCallClassification(AiRuntimeConfig aiConfig, IntentClassification classification) {
        if (classification == null) {
            return false;
        }
        if (StageIntentOrchestrator.ACTION_END_CALL.equals(classification.actionType)) {
            return true;
        }
        if (classification.actionType != null && !classification.actionType.isEmpty()
                && !"NONE".equals(classification.actionType)) {
            return false;
        }
        return "sys_end_call".equals(classification.intentId);
    }

    /** 校验分类结果是否真正达到拦截门槛；挂断类动作使用更高置信度阈值。 */
    static boolean shouldIntercept(IntentClassification classification) {
        if (classification == null || !classification.matched) {
            return false;
        }
        double threshold = isHangupAction(classification.actionType)
                ? MIN_HANGUP_CONFIDENCE
                : MIN_INTENT_CONFIDENCE;
        if (isHangupAction(classification.actionType)) {
            return classification.confidence >= threshold;
        }
        return classification.confidence <= 0.0d || classification.confidence >= threshold;
    }

    static String buildEnabledIntentsJson(AiRuntimeConfig aiConfig, List<AgentGlobalIntentEntity> intents) {
        StringBuilder builder = new StringBuilder("[");
        boolean first = true;
        for (AiRuntimeConfig.SystemIntent intent : aiConfig.systemIntents()) {
            if (!first) {
                builder.append(',');
            }
            first = false;
            builder.append("{\"intentId\":\"").append(escape(intent.id)).append('"')
                    .append(",\"intentName\":\"").append(escape(intent.name)).append('"')
                    .append(",\"triggerExamples\":\"").append(escape(intent.triggerExamples)).append('"')
                    .append(",\"actionType\":\"").append(escape(intent.actionType)).append("\"}");
        }
        for (int i = 0; i < intents.size(); i++) {
            AgentGlobalIntentEntity intent = intents.get(i);
            if (!first) {
                builder.append(',');
            }
            first = false;
            builder.append("{\"intentId\":\"").append(intent.id).append('"')
                    .append(",\"intentName\":\"").append(escape(intent.intentName)).append('"')
                    .append(",\"triggerExamples\":\"").append(escape(intent.triggerExamples)).append('"')
                    .append(",\"actionType\":\"").append(escape(intent.actionType)).append("\"}");
        }
        builder.append(']');
        return builder.toString();
    }

    static IntentClassification parseClassification(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String text = raw.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        String json = text.substring(start, end + 1);
        try {
            return JsonUtil.get().fromJson(json, IntentClassification.class);
        } catch (Exception error) {
            Logger.w(TAG, "parse classification failed: " + json, error);
            return null;
        }
    }

    static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\r", "\\r")
                .replace("\n", "\\n")
                .replace("\t", "\\t");
    }

    static String silenceProbeText(int silentSeconds, int probeIndex) {
        return "（客户已静默 " + silentSeconds + " 秒未说话，本通电话第 " + probeIndex + " 次静默探测）";
    }

    static String silenceInstruction(AiRuntimeConfig aiConfig, int probeIndex) {
        int level = Math.max(1, Math.min(StageIntentOrchestrator.MAX_SILENCE_PROBES, probeIndex));
        String instruction = aiConfig.instruction("silenceFollowUp" + level, "");
        if (!instruction.isEmpty()) {
            return instruction;
        }
        return aiConfig.instruction("silenceFollowUp",
                "客户长时间未回应，请用一句简短口语自然承接，并把话头重新抛给客户");
    }

    static String fillerResumeInstruction(AiRuntimeConfig aiConfig) {
        return aiConfig.instruction("fillerResume",
                "客户刚才只简短敷衍应答了“嗯/哦”等语气词，没有正面回答问题。请用半句自然过渡并换一种轻松口语再确认一次本阶段核心问题，严禁跳过本阶段或提前收尾。");
    }

    /** 语气词承接话术：若刚开场白播报完收到“喂/你好”则严禁重念开场自我介绍。 */
    static String resumeAfterFillerInstruction(AiRuntimeConfig aiConfig, CustomerCallProfile profile, String userText) {
        if (profile != null && profile.isPostOpeningGreetingOnly(userText)) {
            return profile.buildPostOpeningInstruction();
        }
        return fillerResumeInstruction(aiConfig);
    }

    /** 构造全流程阶段路径，标注已完成、当前与未开始阶段，防止模型越级或提前收尾。 */
    static String buildStageRoadmap(List<AgentStageEntity> stages, int currentIndex) {
        if (stages == null || stages.isEmpty()) {
            return "无配置阶段";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < stages.size(); i++) {
            if (i > 0) {
                sb.append(" -> ");
            }
            String name = stages.get(i).stageName;
            String label = name == null || name.trim().isEmpty() ? ("阶段" + (i + 1)) : name.trim();
            if (i < currentIndex) {
                sb.append(i + 1).append('.').append(label).append("[已过]");
            } else if (i == currentIndex) {
                sb.append("【当前 ").append(i + 1).append('/').append(stages.size()).append(':').append(label).append("】");
            } else {
                sb.append(i + 1).append('.').append(label).append("[未开始]");
            }
        }
        return sb.toString();
    }
}
