package com.huixin.outbound.service.ai.dto;

import com.google.gson.annotations.SerializedName;

/**
 * 全局意图分类器输出（对应 assets/prompts/intent_classifier.txt 的 JSON 契约）。
 */
public class IntentClassification {

    @SerializedName("matched")
    public boolean matched;

    @SerializedName("intentId")
    public String intentId;

    @SerializedName("actionType")
    public String actionType;

    @SerializedName("extractedCallbackTime")
    public String extractedCallbackTime;

    @SerializedName("confidence")
    public double confidence;

    @SerializedName("advanceStage")
    public boolean advanceStage;

    /** ON_TOPIC / SMALL_TALK / FILLER */
    @SerializedName("utteranceType")
    public String utteranceType;

    /** positive / neutral / negative */
    @SerializedName("sentiment")
    public String sentiment;

    /** 价格成本 / 效果与信任 / 身份核实 / 时间不便 / 使用体验 / 无 */
    @SerializedName("customerConcern")
    public String customerConcern;

    public static IntentClassification none() {
        IntentClassification result = new IntentClassification();
        result.matched = false;
        result.intentId = null;
        result.actionType = "NONE";
        result.extractedCallbackTime = null;
        result.confidence = 0.0d;
        result.advanceStage = false;
        result.utteranceType = "ON_TOPIC";
        result.sentiment = "neutral";
        return result;
    }

    public boolean isNegativeSentiment() {
        return "negative".equalsIgnoreCase(sentiment);
    }

    public boolean isPositiveSentiment() {
        return "positive".equalsIgnoreCase(sentiment);
    }

    public boolean isSmallTalk() {
        return "SMALL_TALK".equalsIgnoreCase(utteranceType);
    }

    public boolean isFiller() {
        return "FILLER".equalsIgnoreCase(utteranceType);
    }

    public boolean isHangupAction() {
        return isCallbackHangup() || isRejectHangup() || "END_CALL".equals(actionType);
    }

    public boolean isCallbackHangup() {
        return "CALLBACK_HANGUP".equals(actionType);
    }

    public boolean isRejectHangup() {
        return "REJECT_HANGUP".equals(actionType);
    }

    public boolean isJumpStage() {
        return "JUMP_STAGE".equals(actionType);
    }

    public boolean isReturnStage() {
        return "RETURN_STAGE".equals(actionType);
    }
}
