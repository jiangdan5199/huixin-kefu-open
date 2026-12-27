package com.huixin.outbound.service.ai;

/**
 * 流式前置思维头剥离器：识别并吞掉 `@plan{...}\n>>>\n`，将解析好的 {@link TurnPlan}
 * 在任何正文吐向 TTS 前回调给编排层，并将后续自然口语低延迟流式放行给语音门控。
 *
 * <p>设计要点：
 * <ul>
 *   <li>零思维头兼容：若首字非 `@` 或 `{`，立刻透传，零额外阻塞；</li>
 *   <li>异常兜底放行：若格式残缺超过阈值或未写 `>>>`，自动在换行处或闭合 `}` 后放行正文，不饿死语音流。</li>
 * </ul>
 */
final class ThinkingStreamFilter {

    interface Listener {
        void onPlan(TurnPlan plan);
        void onSpokenDelta(String spokenDelta);
    }

    private static final int MAX_HEADER_CHARS = 280;

    private enum State {
        PENDING,
        IN_PLAN,
        SPOKEN,
        PASSTHROUGH
    }

    private final boolean enabled;
    private final Listener listener;
    private final StringBuilder buffer = new StringBuilder();
    private State state;
    private TurnPlan parsedPlan = TurnPlan.empty();

    ThinkingStreamFilter(boolean enabled, Listener listener) {
        this.enabled = enabled;
        this.listener = listener;
        this.state = enabled ? State.PENDING : State.PASSTHROUGH;
    }

    void onDelta(String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        if (!enabled || state == State.SPOKEN || state == State.PASSTHROUGH) {
            emitSpoken(delta);
            return;
        }
        buffer.append(delta);
        if (state == State.PENDING) {
            trimLeadingWhitespace(buffer);
            if (buffer.length() == 0) {
                return;
            }
            char first = buffer.charAt(0);
            if (first == '@' || first == '{') {
                state = State.IN_PLAN;
            } else {
                state = State.PASSTHROUGH;
                String out = buffer.toString();
                buffer.setLength(0);
                emitSpoken(out);
                return;
            }
        }
        if (state == State.IN_PLAN) {
            tryReleasePlanHeader(false);
        }
    }

    void finish() {
        if (buffer.length() == 0) {
            return;
        }
        if (state == State.PENDING) {
            state = State.PASSTHROUGH;
            String out = buffer.toString();
            buffer.setLength(0);
            emitSpoken(out);
            return;
        }
        if (state == State.IN_PLAN) {
            tryReleasePlanHeader(true);
            if (state == State.IN_PLAN && buffer.length() > 0) {
                String fallback = TurnPlan.stripHeader(buffer.toString());
                buffer.setLength(0);
                state = State.SPOKEN;
                if (!fallback.isEmpty()) {
                    emitSpoken(fallback);
                }
            }
        }
    }

    TurnPlan getParsedPlan() {
        return parsedPlan;
    }

    private void tryReleasePlanHeader(boolean streamEnd) {
        int closeIdx = buffer.indexOf("}");
        if (closeIdx >= 0) {
            int p = closeIdx + 1;
            while (p < buffer.length() && isWhitespace(buffer.charAt(p))) {
                p++;
            }
            if (p < buffer.length()) {
                char next = buffer.charAt(p);
                if (next == '>') {
                    int endGt = p;
                    while (endGt < buffer.length() && buffer.charAt(endGt) == '>') {
                        endGt++;
                    }
                    if (!streamEnd && endGt == buffer.length() && (endGt - p) < 3) {
                        return;
                    }
                    releaseWithSplit(closeIdx + 1, endGt);
                    return;
                }
                int afterPrefix = skipSayPrefix(buffer, p);
                releaseWithSplit(closeIdx + 1, afterPrefix);
                return;
            }
            if (streamEnd) {
                releaseWithSplit(closeIdx + 1, buffer.length());
            }
            return;
        }

        // 无 `}` 闭合时：若存在 `{` 则保留多行 @plan 直到闭合或超长；无 `{` 才按换行兜底拆分
        boolean hasOpenBrace = buffer.indexOf("{") >= 0;
        if (!hasOpenBrace) {
            int newline = buffer.indexOf("\n");
            if (newline >= 0) {
                String line = buffer.substring(0, newline);
                if (line.contains("=")) {
                    parsedPlan = TurnPlan.parseHeader(line);
                    if (listener != null) {
                        listener.onPlan(parsedPlan);
                    }
                }
                int spokenStart = skipLeadingSeparator(buffer, newline + 1);
                String rest = buffer.substring(spokenStart);
                buffer.setLength(0);
                state = State.SPOKEN;
                if (!rest.isEmpty()) {
                    emitSpoken(rest);
                }
                return;
            }
        }
        if (buffer.length() > MAX_HEADER_CHARS) {
            state = State.PASSTHROUGH;
            String cleaned = TurnPlan.stripHeader(buffer.toString());
            buffer.setLength(0);
            if (!cleaned.isEmpty()) {
                emitSpoken(cleaned);
            }
        }
    }

    private void releaseWithSplit(int planEndExclusive, int rawSpokenStart) {
        String rawHeader = buffer.substring(0, planEndExclusive);
        int spokenStart = skipLeadingSeparator(buffer, rawSpokenStart);
        String rest = spokenStart < buffer.length() ? buffer.substring(spokenStart) : "";
        buffer.setLength(0);
        state = State.SPOKEN;
        parsedPlan = TurnPlan.parseHeader(rawHeader);
        if (listener != null) {
            listener.onPlan(parsedPlan);
        }
        if (!rest.isEmpty()) {
            emitSpoken(rest);
        }
    }

    private void emitSpoken(String text) {
        if (text != null && !text.isEmpty() && listener != null) {
            listener.onSpokenDelta(text);
        }
    }

    private static int skipSayPrefix(StringBuilder sb, int start) {
        if (sb.length() - start >= 4) {
            String head = sb.substring(start, start + 4);
            if ("say:".equalsIgnoreCase(head) || "say：".equalsIgnoreCase(head)) {
                return start + 4;
            }
        }
        return start;
    }

    private static int skipLeadingSeparator(StringBuilder sb, int idx) {
        int i = idx;
        while (i < sb.length() && isWhitespace(sb.charAt(i))) {
            i++;
        }
        if (i + 3 <= sb.length() && sb.substring(i, i + 3).equals(">>>")) {
            i += 3;
            while (i < sb.length() && isWhitespace(sb.charAt(i))) {
                i++;
            }
        }
        return skipSayPrefix(sb, i);
    }

    private static void trimLeadingWhitespace(StringBuilder sb) {
        int i = 0;
        while (i < sb.length() && isWhitespace(sb.charAt(i))) {
            i++;
        }
        if (i > 0) {
            sb.delete(0, i);
        }
    }

    private static boolean isWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }
}
