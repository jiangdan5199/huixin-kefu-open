package com.huixin.outbound.service.ai;

import java.util.regex.Pattern;

/**
 * 话轮防抢答合并器：在 ASR 触发 sentence_end 后做自适应短缓冲与未出声让渡，
 * 把被短暂换气切碎的句子（例如“嗯，呃” + “方便，我姓李”）拼回同一轮再交给 LLM，
 * 避免 AI 在客户话音未落时急切抢答。
 *
 * <p>纯 Java 实现，可直接运行于 JVM 单元测试。
 */
final class TurnCoalescer {

    static final long FAST_GOODBYE_DELAY_MS = 80L;
    static final long HESITATION_DELAY_MS = 400L;
    static final long SHORT_HOLD_DELAY_MS = 240L;
    static final long COMPLETE_HOLD_DELAY_MS = 130L;
    static final long PARTIAL_EXTEND_DELAY_MS = 520L;

    private static final Pattern TRAILING_HESITATION_PATTERN =
            Pattern.compile("(?:^|.*[，,、 ])(?:嗯|呃|额|那个|就是|其实|不过|但是|然后|对了|反正|哎|啊|唉)$");

    static final class CoalescedTurn {
        final String text;
        final long beginMs;
        final long endMs;

        CoalescedTurn(String text, long beginMs, long endMs) {
            this.text = text;
            this.beginMs = beginMs;
            this.endMs = endMs;
        }
    }

    private String pendingText = "";
    private long pendingBeginMs;
    private long pendingEndMs;
    private boolean sawPartialWhileHolding;
    private String lastDispatchedText = "";
    private long lastDispatchedBeginMs;
    private long lastDispatchedEndMs;

    /** 追加一条 ASR final 片段，返回合并后的最新等待延迟（毫秒）。 */
    synchronized long appendFinal(String text, long beginMs, long endMs) {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty()) {
            return pendingText.isEmpty() ? 0L : computeHoldDelayMs(pendingText, sawPartialWhileHolding);
        }
        if (pendingText.isEmpty()) {
            pendingText = trimmed;
            pendingBeginMs = beginMs;
            pendingEndMs = endMs;
        } else {
            pendingText = joinSegments(pendingText, trimmed);
            if (pendingBeginMs <= 0L && beginMs > 0L) {
                pendingBeginMs = beginMs;
            }
            if (endMs > 0L) {
                pendingEndMs = endMs;
            }
        }
        sawPartialWhileHolding = false;
        return computeHoldDelayMs(pendingText, false);
    }

    /** 记录在缓冲窗口或思考未播报期间观察到客户继续说话，应延长等待。 */
    synchronized void notePartialActivity() {
        if (!pendingText.isEmpty()) {
            sawPartialWhileHolding = true;
        }
    }

    synchronized boolean hasPending() {
        return !pendingText.isEmpty();
    }

    synchronized boolean hasReclaimableDispatched() {
        return !lastDispatchedText.isEmpty();
    }

    /** 取出当前合并话轮准备送往编排器，同时暂存以支持 AI 未出声前的思考让渡。 */
    synchronized CoalescedTurn consumePendingForDispatch() {
        if (pendingText.isEmpty()) {
            return null;
        }
        CoalescedTurn turn = new CoalescedTurn(pendingText, pendingBeginMs, pendingEndMs);
        lastDispatchedText = pendingText;
        lastDispatchedBeginMs = pendingBeginMs;
        lastDispatchedEndMs = pendingEndMs;
        pendingText = "";
        pendingBeginMs = 0L;
        pendingEndMs = 0L;
        sawPartialWhileHolding = false;
        return turn;
    }

    /** AI 尚在思考/合成未出声时客户继续说话：收回上一句草稿并与后续输入合并。 */
    synchronized boolean reclaimDispatchedForContinuation() {
        if (lastDispatchedText.isEmpty()) {
            return false;
        }
        pendingText = pendingText.isEmpty()
                ? lastDispatchedText
                : joinSegments(lastDispatchedText, pendingText);
        if (pendingBeginMs <= 0L) {
            pendingBeginMs = lastDispatchedBeginMs;
        }
        if (pendingEndMs <= 0L) {
            pendingEndMs = lastDispatchedEndMs;
        }
        sawPartialWhileHolding = true;
        lastDispatchedText = "";
        lastDispatchedBeginMs = 0L;
        lastDispatchedEndMs = 0L;
        return true;
    }

    /** AI 已实际播放有声语音后不再允许回滚上一轮客户输入。 */
    synchronized void clearReclaimableDispatched() {
        lastDispatchedText = "";
        lastDispatchedBeginMs = 0L;
        lastDispatchedEndMs = 0L;
    }

    synchronized void reset() {
        pendingText = "";
        pendingBeginMs = 0L;
        pendingEndMs = 0L;
        sawPartialWhileHolding = false;
        clearReclaimableDispatched();
    }

    static long computeHoldDelayMs(String combinedText, boolean hasActivePartial) {
        if (hasActivePartial) {
            return PARTIAL_EXTEND_DELAY_MS;
        }
        String text = combinedText == null ? "" : combinedText.trim();
        if (CustomerCallProfile.isHardRefusalOrGoodbye(text)) {
            return FAST_GOODBYE_DELAY_MS;
        }
        String norm = BargeInSpeechTracker.normalizeForBargeIn(text);
        if (norm.length() <= 2 || matchesTrailingHesitation(text)) {
            return HESITATION_DELAY_MS;
        }
        if (norm.length() <= 7) {
            return SHORT_HOLD_DELAY_MS;
        }
        return COMPLETE_HOLD_DELAY_MS;
    }

    private static boolean matchesTrailingHesitation(String text) {
        String stripped = text.replaceAll("[。！？!?、,.~～…\\s]+$", "");
        return !stripped.isEmpty() && TRAILING_HESITATION_PATTERN.matcher(stripped).matches();
    }

    private static String joinSegments(String first, String second) {
        if (first.isEmpty()) {
            return second;
        }
        if (second.isEmpty()) {
            return first;
        }
        char tail = first.charAt(first.length() - 1);
        if ("，,。！？!?;；、".indexOf(tail) >= 0) {
            return first + second;
        }
        return first + "，" + second;
    }
}
