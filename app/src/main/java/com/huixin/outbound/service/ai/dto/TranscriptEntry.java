package com.huixin.outbound.service.ai.dto;

import com.google.gson.annotations.SerializedName;

/**
 * 转写条目（写入 call_attempts.transcriptJson，支持声文联动）。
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

    public TranscriptEntry() {
    }

    public TranscriptEntry(String role, String text, long startMs, String marker) {
        this.role = role;
        this.text = text;
        this.startMs = startMs;
        this.marker = marker == null ? "" : marker;
    }
}
