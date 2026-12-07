package com.huixin.outbound.service.ai.dto;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 挂断后 4 维意向分析与纪要（对应 assets/prompts/post_call_intent.txt 的强 Schema JSON）。
 */
public class PostCallAnalysis {

    @SerializedName("intentGrade")
    public String intentGrade;

    @SerializedName("intentScore")
    public int intentScore;

    @SerializedName("intentReason")
    public String intentReason;

    @SerializedName("summary")
    public String summary;

    @SerializedName("dims")
    public List<Dim> dims;

    @SerializedName("slots")
    public Map<String, String> slots;

    @SerializedName("needCallback")
    public boolean needCallback;

    @SerializedName("callbackTimeText")
    public String callbackTimeText;

    /** 单个评分维度。 */
    public static class Dim {
        @SerializedName("label")
        public String label;

        @SerializedName("score")
        public int score;
    }

    public static PostCallAnalysis empty() {
        PostCallAnalysis analysis = new PostCallAnalysis();
        analysis.intentGrade = "D";
        analysis.intentScore = 0;
        analysis.intentReason = "";
        analysis.summary = "";
        analysis.dims = new ArrayList<>();
        analysis.slots = new LinkedHashMap<>();
        analysis.needCallback = false;
        analysis.callbackTimeText = null;
        return analysis;
    }

    public List<Dim> safeDims() {
        return dims == null ? new ArrayList<>() : dims;
    }

    public Map<String, String> safeSlots() {
        return slots == null ? new LinkedHashMap<>() : slots;
    }
}
