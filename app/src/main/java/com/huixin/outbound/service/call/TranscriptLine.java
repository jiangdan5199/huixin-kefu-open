package com.huixin.outbound.service.call;

/**
 * 单条通话转写记录（声文联动 + AI 推理轨迹回放）。
 */
public class TranscriptLine {

    public static final String ROLE_AI = "ai";
    public static final String ROLE_CUSTOMER = "customer";
    public static final String ROLE_SYSTEM = "system";

    /** 关键节点标记。 */
    public static final String MARKER_NONE = "";
    public static final String MARKER_PRICE = "price";
    public static final String MARKER_OBJECTION = "objection";
    public static final String MARKER_KB_HIT = "kb_hit";
    public static final String MARKER_HIGH_INTENT = "high_intent";
    public static final String MARKER_SENSITIVE = "sensitive";
    public static final String MARKER_FILLER = "filler";

    public final String role;
    public final String text;
    /** 该句在录音中的起始时间（毫秒）。 */
    public final long startMs;
    public final String marker;
    /** 当轮 AI `@plan` 推理依据摘要（非空时可在通话详情页折叠查看）。 */
    public final String reasoning;

    public TranscriptLine(String role, String text, long startMs, String marker) {
        this(role, text, startMs, marker, "");
    }

    public TranscriptLine(String role, String text, long startMs, String marker, String reasoning) {
        this.role = role == null ? ROLE_SYSTEM : role;
        this.text = text == null ? "" : text;
        this.startMs = Math.max(0L, startMs);
        this.marker = marker == null ? MARKER_NONE : marker;
        this.reasoning = reasoning == null ? "" : reasoning.trim();
    }

    public boolean isCustomer() {
        return ROLE_CUSTOMER.equals(role);
    }

    public boolean isAi() {
        return ROLE_AI.equals(role);
    }

    public boolean hasMarker() {
        return !MARKER_NONE.equals(marker);
    }

    public boolean hasReasoning() {
        return !reasoning.isEmpty();
    }
}
