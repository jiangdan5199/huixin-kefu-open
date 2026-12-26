package com.huixin.outbound.service.ai.dto;

import com.google.gson.annotations.SerializedName;

/**
 * 转写条目（写入 call_attempts.transcriptJson，支持声文联动与 AI 推理依据回放）。
 */
public class TranscriptEntry {

    @SerializedName("role")
    public String role;

    @SerializedName("text")
    public String text;

    @SerializedName("startMs")
    public long startMs;

    @SerializedName("marker")
    public String marker;

    @SerializedName("reasoning")
    public String reasoning;

    public TranscriptEntry() {
    }

    public TranscriptEntry(String role, String text, long startMs, String marker) {
        this(role, text, startMs, marker, "");
    }

    public TranscriptEntry(String role, String text, long startMs, String marker, String reasoning) {
        this.role = role;
        this.text = text;
        this.startMs = startMs;
        this.marker = marker == null ? "" : marker;
        this.reasoning = (reasoning == null || reasoning.trim().isEmpty()) ? null : reasoning.trim();
    }
}
