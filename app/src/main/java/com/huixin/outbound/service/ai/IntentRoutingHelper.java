package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.service.ai.dto.IntentClassification;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.Logger;

import java.util.List;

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

    static AgentGlobalIntentEntity prefilter(String userText, List<AgentGlobalIntentEntity> intents) {
        if (userText == null || intents == null) {
            return null;
        }
        String normalized = userText.replaceAll("\\s+", "");
        if (normalized.length() < 2) {
            return null;
        }
        for (AgentGlobalIntentEntity intent : intents) {
            if (intent == null || !intent.enabled) {
                continue;
            }
            String examples = intent.triggerExamples == null ? "" : intent.triggerExamples;
            for (String example : examples.split("[,，;；\\n]+")) {
                String keyword = example.trim().replaceAll("\\s+", "");
                if (keyword.length() >= 2 && normalized.contains(keyword)) {
                    return intent;
                }
            }
        }
        return null;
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

    static boolean isHangupAction(String actionType) {
        return AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP.equals(actionType)
                || AgentGlobalIntentEntity.ACTION_REJECT_HANGUP.equals(actionType)
                || StageIntentOrchestrator.ACTION_END_CALL.equals(actionType);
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
}
