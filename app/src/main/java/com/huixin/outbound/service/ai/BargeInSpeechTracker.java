package com.huixin.outbound.service.ai;

import android.content.Context;

import com.huixin.outbound.util.Logger;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 追踪当前轮 AI 播报进度与打断切分点，确保打断后模型明确知道“说到哪儿被打断、还有哪些未说出”。
 *
 * <p>纯 Java 逻辑，可直接运行于 JVM 单元测试。
 */
public final class BargeInSpeechTracker {

    /** 附和词分类：纯语气附和（可豁免）、可作答确认词（仅句中豁免）、非附和实质内容。 */
    enum BackchannelKind {
        NONE,
        PURE_TONE,
        ANSWERABLE
    }

    static final class BackchannelWordLists {
        final List<String> pureTone;
        final List<String> answerable;
        final List<String> combined;

        BackchannelWordLists(List<String> pureTone, List<String> answerable) {
            this.pureTone = new ArrayList<>(pureTone);
            this.answerable = new ArrayList<>(answerable);
            this.combined = new ArrayList<>(pureTone.size() + answerable.size());
            this.combined.addAll(pureTone);
            this.combined.addAll(answerable);
            this.pureTone.sort((a, b) -> b.length() - a.length());
            this.answerable.sort((a, b) -> b.length() - a.length());
            this.combined.sort((a, b) -> b.length() - a.length());
        }
    }
    private static final long AVG_CHAR_DURATION_MS = 185L;
    /** 低于该有效播放时长（含线路延迟）视为客户尚未听到任何正文。 */
    private static final long MIN_AUDIBLE_PLAYED_MS = 80L;

    /** 打断瞬间快照：已播出口内容、未说出口内容及已播比例。 */
    public static final class InterruptedSpeech {
        public final String spokenPrefix;
        public final String unspokenRemainder;
        public final double spokenRatio;
        public final boolean anythingSpoken;

        public InterruptedSpeech(String spokenPrefix, String unspokenRemainder,
                                 double spokenRatio, boolean anythingSpoken) {
            this.spokenPrefix = spokenPrefix == null ? "" : spokenPrefix;
            this.unspokenRemainder = unspokenRemainder == null ? "" : unspokenRemainder;
            this.spokenRatio = spokenRatio;
            this.anythingSpoken = anythingSpoken;
        }
    }

    private final Object lock = new Object();
    private final StringBuilder sentText = new StringBuilder();
    private long receivedAudioMs;
    private boolean ttsFinished;

    void resetRound() {
        synchronized (lock) {
            sentText.setLength(0);
            receivedAudioMs = 0L;
            ttsFinished = false;
        }
    }

    void onTextSentToTts(String chunk) {
        if (chunk == null) {
            return;
        }
        String trimmed = chunk.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        synchronized (lock) {
            sentText.append(trimmed);
        }
    }

    void onAudioReceived(int byteCount, int sampleRate) {
        if (byteCount <= 0 || sampleRate <= 0) {
            return;
        }
        long durationMs = (byteCount * 1000L) / (sampleRate * 2L);
        if (durationMs <= 0L) {
            return;
        }
        synchronized (lock) {
            receivedAudioMs += durationMs;
        }
    }

    void onTtsFinished() {
        synchronized (lock) {
            ttsFinished = true;
        }
    }

    /** 根据底层 SCO 实际已播放毫秒数与已合成内容，计算精准打断前缀与剩余未播内容。 */
    InterruptedSpeech snapshotOnBargeIn(long playedMs, String fullCompletedReply, String pendingText) {
        final String sent;
        final long audioMs;
        final boolean finished;
        synchronized (lock) {
            sent = sentText.toString();
            audioMs = receivedAudioMs;
            finished = ttsFinished;
        }
        String pending = pendingText == null ? "" : pendingText.trim();
        String completed = fullCompletedReply == null ? "" : fullCompletedReply.trim();
        String totalPlan = !completed.isEmpty() ? completed : (sent + pending);

        if (sent.isEmpty() || playedMs <= MIN_AUDIBLE_PLAYED_MS) {
            return new InterruptedSpeech("", totalPlan, 0.0d, false);
        }

        int spokenChars = estimateSpokenChars(sent.length(), playedMs, audioMs, finished);
        String spokenPrefix = sent.substring(0, spokenChars);
        String sentTail = spokenChars < sent.length() ? sent.substring(spokenChars) : "";
        String remainder = (sentTail + pending).trim();
        if (remainder.isEmpty() && !completed.isEmpty() && spokenChars < completed.length()) {
            // 若已完成全句格式与分段标点略有差异，按等比例截取尾部作未说出提示
            int estCompletedPos = Math.min(completed.length(),
                    (int) Math.round(completed.length() * ((double) spokenChars / Math.max(1, sent.length()))));
            remainder = completed.substring(estCompletedPos).trim();
        }
        int totalLen = Math.max(1, spokenPrefix.length() + remainder.length());
        double ratio = Math.min(1.0d, (double) spokenPrefix.length() / totalLen);
        return new InterruptedSpeech(spokenPrefix, remainder, ratio, !spokenPrefix.isEmpty());
    }

    static int estimateSpokenChars(int sentLen, long playedMs, long audioMs, boolean ttsFinished) {
        if (sentLen <= 0 || playedMs <= MIN_AUDIBLE_PLAYED_MS) {
            return 0;
        }
        if (ttsFinished && audioMs > 0L) {
            int byRatio = (int) Math.round(sentLen * Math.min(1.0d, (double) playedMs / audioMs));
            return Math.max(1, Math.min(sentLen, byRatio));
        }
        long estTotalMs = Math.max(audioMs, sentLen * AVG_CHAR_DURATION_MS);
        int byEstimate = (int) Math.round(sentLen * Math.min(1.0d, (double) playedMs / Math.max(1L, estTotalMs)));
        return Math.max(1, Math.min(sentLen, byEstimate));
    }

    /** 将打断位置与未说完上下文拼装为历史 assistant 记录，供下一轮精准衔接。 */
    static String formatInterruptedHistory(InterruptedSpeech speech) {
        if (speech == null || !speech.anythingSpoken || speech.spokenPrefix.isEmpty()) {
            return "";
        }
        String remainder = speech.unspokenRemainder == null ? "" : speech.unspokenRemainder.trim();
        if (remainder.isEmpty()) {
            return speech.spokenPrefix + "……（[在此处被客户打断]）";
        }
        if (remainder.length() > 60) {
            remainder = remainder.substring(0, 60) + "…";
        }
        return speech.spokenPrefix + "……（[在此处被客户打断]，未说出口：" + remainder + "）";
    }

    /** 把打断位置同步回对话历史列表，返回更新后的 {@code lastAiSentence}（若无可回显则返回备选句）。 */
    static String applyBargeInToHistory(List<BailianLlmClient.Message> history, int activeHistoryIdx,
                                        String previousAiSentence, InterruptedSpeech speech) {
        String note = formatInterruptedHistory(speech);
        if (activeHistoryIdx >= 0 && activeHistoryIdx < history.size()) {
            if (note.isEmpty()) {
                history.remove(activeHistoryIdx);
                return previousAiSentence == null ? "" : previousAiSentence;
            }
            history.set(activeHistoryIdx, BailianLlmClient.Message.assistant(note));
            return speech.spokenPrefix + "……（被客户打断）";
        }
        if (!note.isEmpty()) {
            history.add(BailianLlmClient.Message.assistant(note));
            return speech.spokenPrefix + "……（被客户打断）";
        }
        return previousAiSentence == null ? "" : previousAiSentence;
    }

    /** 撤销尚未实际播音却已写入历史的草稿回复。 */
    static String removeHistoryEntry(List<BailianLlmClient.Message> history, int historyIdx,
                                     String previousAiSentence) {
        if (historyIdx >= 0 && historyIdx < history.size()) {
            history.remove(historyIdx);
            return previousAiSentence == null ? "" : previousAiSentence;
        }
        return previousAiSentence == null ? "" : previousAiSentence;
    }

    /** 从 assets/prompts 读取非空行配置（垫场语 / 附和词表共用）。 */
    static List<String> loadPromptLines(Context context, String assetPath, String tag, String errLog) {
        List<String> lines = new ArrayList<>();
        try (InputStream in = context.getApplicationContext().getAssets().open(assetPath);
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String text = line.trim();
                if (!text.isEmpty() && !text.startsWith("#")) {
                    lines.add(text);
                }
            }
            return lines;
        } catch (Exception error) {
            Logger.w(tag, errLog, error);
            return Collections.emptyList();
        }
    }

    static String normalizeForBargeIn(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("[\\s，。！？、,.!?~～…·:：;；\"'“”‘’()（）\\[\\]【】]", "");
    }

    /** 按 [PURE_TONE] / [ANSWERABLE] 区块加载分级附和词表。 */
    static BackchannelWordLists loadSegmentedBackchannels(Context context, String assetPath,
                                                        String tag, String errLog) {
        List<String> pure = new ArrayList<>();
        List<String> answerable = new ArrayList<>();
        boolean inAnswerable = false;
        try (InputStream in = context.getApplicationContext().getAssets().open(assetPath);
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String text = line.trim();
                if (text.isEmpty()) continue;
                if (text.startsWith("#")) {
                    if (text.contains("[ANSWERABLE]")) inAnswerable = true;
                    else if (text.contains("[PURE_TONE]")) inAnswerable = false;
                    continue;
                }
                if (inAnswerable) answerable.add(text);
                else pure.add(text);
            }
            return new BackchannelWordLists(pure, answerable);
        } catch (Exception error) {
            Logger.w(tag, errLog, error);
            return new BackchannelWordLists(Collections.emptyList(), Collections.emptyList());
        }
    }

    /** 分级识别附和词：全由 pureTone 组成返回 PURE_TONE；含肯定答复词但仍属短应答则返回 ANSWERABLE。 */
    static BackchannelKind classifyBackchannel(BackchannelWordLists lists, String normalized) {
        if (lists == null || normalized == null || normalized.isEmpty()) {
            return BackchannelKind.NONE;
        }
        if (isBackchannel(lists.pureTone, normalized)) {
            return BackchannelKind.PURE_TONE;
        }
        if (isBackchannel(lists.combined, normalized)) {
            return BackchannelKind.ANSWERABLE;
        }
        return BackchannelKind.NONE;
    }

    /** 逐段剥离附和词（最长优先），全部剥离完即视为无信息量的附和。 */
    static boolean isBackchannel(List<String> backchannels, String normalized) {
        if (normalized == null || normalized.isEmpty() || backchannels == null || backchannels.isEmpty()) {
            return false;
        }
        String rest = normalized;
        boolean removed = true;
        while (removed && !rest.isEmpty()) {
            removed = false;
            for (String token : backchannels) {
                if (!token.isEmpty() && rest.startsWith(token)) {
                    rest = rest.substring(token.length());
                    removed = true;
                    break;
                }
            }
        }
        return rest.isEmpty();
    }
}
