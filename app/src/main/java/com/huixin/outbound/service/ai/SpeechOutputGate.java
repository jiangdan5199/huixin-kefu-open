package com.huixin.outbound.service.ai;

import java.util.ArrayList;
import java.util.List;

/**
 * 单锁流式切句与播报闸门管理器：
 * <ul>
 *   <li>统一维护 {@code sentenceBuffer}、{@code gatedSentences} 与 {@code ttsRoundOpen} 的单一锁序；</li>
 *   <li>在意图分类未放行前缓存待播句子，确认放行后逐句送入 TTS；</li>
 *   <li>在未挂载知识库且命中事实性问题时执行无依据承诺拦截。</li>
 * </ul>
 */
final class SpeechOutputGate {

    private static final int MAX_TAIL_CHARS = 55;

    private static final class PendingGatedLine {
        final String displayText;
        final String ttsText;

        PendingGatedLine(String displayText, String ttsText) {
            this.displayText = displayText;
            this.ttsText = ttsText;
        }
    }

    interface Sink {
        void onSpeakableSentence(String sentence);
        void onUngroundedTriggered();
        void notifySpeechStart();
    }

    private final Object lock = new Object();
    private final StringBuilder sentenceBuffer = new StringBuilder();
    private final StringBuilder dispatchedText = new StringBuilder();
    private final List<PendingGatedLine> gatedSentences = new ArrayList<>();
    private final BailianTtsClient ttsClient;
    private final BargeInSpeechTracker speechTracker;
    private final Sink sink;

    private volatile BailianDuplexVoiceEngine.AudioFlushControl audioFlushControl;
    private volatile boolean replyInFlight;
    private volatile boolean ttsRoundOpen;
    private volatile boolean speechGateOpen = true;
    private volatile boolean ungroundedFactGuard;
    private volatile boolean ungroundedTripped;
    private volatile String guardedFallbackReply = "";
    private boolean firstClauseFlushed;
    private long activeRoundGen = 1L;

    SpeechOutputGate(BailianTtsClient ttsClient, BargeInSpeechTracker speechTracker, Sink sink) {
        this.ttsClient = ttsClient;
        this.speechTracker = speechTracker;
        this.sink = sink;
    }

    void setAudioFlushControl(BailianDuplexVoiceEngine.AudioFlushControl control) {
        this.audioFlushControl = control;
    }

    void startReplyRound() {
        long gen;
        synchronized (lock) {
            gen = ++activeRoundGen;
        }
        startReplyRound(gen);
    }

    void startReplyRound(long roundGen) {
        synchronized (lock) {
            this.activeRoundGen = roundGen;
            if (roundGen > 0L) {
                speechTracker.beginRound(roundGen);
            } else {
                speechTracker.resetRound();
            }
            guardedFallbackReply = "";
            ungroundedTripped = false;
            firstClauseFlushed = false;
            replyInFlight = true;
            sentenceBuffer.setLength(0);
            dispatchedText.setLength(0);
        }
        BailianDuplexVoiceEngine.AudioFlushControl control = audioFlushControl;
        if (control != null) {
            control.beginReplyRound(roundGen);
        }
    }

    boolean isReplyInFlight() {
        return replyInFlight;
    }

    boolean isTtsRoundOpen() {
        return ttsRoundOpen;
    }

    boolean isSpeechGateOpen() {
        return speechGateOpen;
    }

    boolean isUngroundedTripped() {
        return ungroundedTripped;
    }

    boolean hasBufferedGatedSpeech() {
        synchronized (lock) {
            return !speechGateOpen && !gatedSentences.isEmpty();
        }
    }

    void setUngroundedFactGuard(boolean enabled) {
        this.ungroundedFactGuard = enabled;
        if (!enabled) {
            this.guardedFallbackReply = "";
        }
    }

    String consumeGuardedFallbackReply() {
        String text = guardedFallbackReply;
        guardedFallbackReply = "";
        return text;
    }

    void cancelAndClear() {
        synchronized (lock) {
            sentenceBuffer.setLength(0);
            dispatchedText.setLength(0);
            replyInFlight = false;
            ungroundedTripped = false;
            ttsClient.cancelRound();
            ttsRoundOpen = false;
            gatedSentences.clear();
        }
        speechTracker.resetRound();
    }

    String getDispatchedTextSnapshot() {
        synchronized (lock) {
            return dispatchedText.toString().trim();
        }
    }

    void onTtsErrored() {
        synchronized (lock) {
            sentenceBuffer.setLength(0);
            replyInFlight = false;
            ttsRoundOpen = false;
            gatedSentences.clear();
        }
    }

    void finishReplyStream() {
        synchronized (lock) {
            replyInFlight = false;
            closeTtsRoundLocked();
        }
    }

    void onLlmFailed() {
        synchronized (lock) {
            replyInFlight = false;
            closeTtsRoundLocked();
        }
    }

    String collectPendingTextSnapshot() {
        synchronized (lock) {
            StringBuilder sb = new StringBuilder();
            for (PendingGatedLine s : gatedSentences) {
                sb.append(s.displayText);
            }
            sb.append(sentenceBuffer);
            return sb.toString();
        }
    }

    void consumeDelta(String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        List<String> toEmit = new ArrayList<>();
        synchronized (lock) {
            sentenceBuffer.append(delta);
            int index;
            while ((index = TtsTextSanitizer.indexOfSentenceEnd(sentenceBuffer)) >= 0) {
                toEmit.add(sentenceBuffer.substring(0, index + 1));
                sentenceBuffer.delete(0, index + 1);
                firstClauseFlushed = true;
            }
            if (!firstClauseFlushed && sentenceBuffer.length() >= 12) {
                int earlyCut = TtsTextSanitizer.lastCommaBefore(sentenceBuffer, 26, 6);
                if (earlyCut >= 6) {
                    toEmit.add(sentenceBuffer.substring(0, earlyCut + 1));
                    sentenceBuffer.delete(0, earlyCut + 1);
                    firstClauseFlushed = true;
                }
            }
            if (sentenceBuffer.length() > MAX_TAIL_CHARS) {
                int cut = TtsTextSanitizer.lastCommaBefore(sentenceBuffer, MAX_TAIL_CHARS);
                if (cut > 0) {
                    toEmit.add(sentenceBuffer.substring(0, cut + 1));
                    sentenceBuffer.delete(0, cut + 1);
                    firstClauseFlushed = true;
                }
            }
        }
        for (String sentence : toEmit) {
            emitSentence(sentence);
        }
    }

    void flushTail() {
        String tail = null;
        synchronized (lock) {
            if (sentenceBuffer.length() > 0) {
                tail = sentenceBuffer.toString();
                sentenceBuffer.setLength(0);
            }
        }
        if (tail != null) {
            emitSentence(tail);
        }
    }

    void speakFixed(String text) {
        long gen;
        synchronized (lock) {
            gen = ++activeRoundGen;
        }
        speakFixed(text, gen);
    }

    void speakFixed(String text, long roundGen) {
        synchronized (lock) {
            if (ttsRoundOpen) {
                ttsClient.cancelRound();
                ttsRoundOpen = false;
            }
            this.activeRoundGen = roundGen;
            sentenceBuffer.setLength(0);
            dispatchedText.setLength(0);
            gatedSentences.clear();
            if (roundGen > 0L) {
                speechTracker.beginRound(roundGen);
            } else {
                speechTracker.resetRound();
            }
        }
        consumeDelta(text);
        flushTail();
        synchronized (lock) {
            closeTtsRoundLocked();
        }
    }

    void enqueueRawSentence(String sentence) {
        if (sentence == null || sentence.trim().isEmpty()) {
            return;
        }
        String trimmed = sentence.trim();
        synchronized (lock) {
            if (!speechGateOpen) {
                gatedSentences.add(new PendingGatedLine(trimmed, trimmed));
                return;
            }
            appendToTtsLocked(trimmed);
        }
    }

    void setSpeechGate(boolean open) {
        List<PendingGatedLine> pendingToEmit = null;
        synchronized (lock) {
            if (open == speechGateOpen) {
                return;
            }
            speechGateOpen = open;
            if (!open) {
                return;
            }
            if (!gatedSentences.isEmpty()) {
                pendingToEmit = new ArrayList<>(gatedSentences);
                gatedSentences.clear();
            }
        }
        if (pendingToEmit != null) {
            for (PendingGatedLine item : pendingToEmit) {
                sink.onSpeakableSentence(item.displayText);
                synchronized (lock) {
                    if (!speechGateOpen) {
                        gatedSentences.add(item);
                        continue;
                    }
                    dispatchedText.append(item.displayText);
                    appendToTtsLocked(item.ttsText);
                }
            }
        }
        synchronized (lock) {
            if (speechGateOpen && !replyInFlight) {
                closeTtsRoundLocked();
            }
        }
    }

    private void emitSentence(String rawSentence) {
        String sanitized = TtsTextSanitizer.sanitize(rawSentence);
        if (!TtsTextSanitizer.isSpeakable(sanitized)) {
            return;
        }
        if (ungroundedFactGuard && UngroundedReplyGuard.containsUngroundedCommitment(sanitized)) {
            ungroundedFactGuard = false;
            ungroundedTripped = true;
            guardedFallbackReply = UngroundedReplyGuard.SAFE_FALLBACK;
            sink.onUngroundedTriggered();
            return;
        }
        String ttsText = TtsTextSanitizer.normalizeForSpeech(sanitized);
        boolean emitNow;
        synchronized (lock) {
            if (!speechGateOpen) {
                // 意图闸门未放行前严禁外发转写或写入已播快照，防止被取消的主线草稿污染通话记录
                gatedSentences.add(new PendingGatedLine(sanitized, ttsText));
                return;
            }
            dispatchedText.append(sanitized);
            emitNow = true;
        }
        if (emitNow) {
            sink.onSpeakableSentence(sanitized);
            synchronized (lock) {
                appendToTtsLocked(ttsText);
            }
        }
    }

    void sendFallbackNow(String fallback) {
        synchronized (lock) {
            speechGateOpen = true;
            appendToTtsLocked(TtsTextSanitizer.normalizeForSpeech(TtsTextSanitizer.sanitize(fallback)));
            closeTtsRoundLocked();
        }
    }

    private void appendToTtsLocked(String sentence) {
        List<String> chunks = TtsTextSanitizer.splitForStreaming(sentence);
        if (chunks.isEmpty()) {
            return;
        }
        if (!ttsRoundOpen) {
            speechTracker.resetRound();
            BailianDuplexVoiceEngine.AudioFlushControl control = audioFlushControl;
            if (control != null) {
                control.resetAiRoundPlayback();
            }
            ttsClient.beginRound(activeRoundGen);
            ttsRoundOpen = true;
        }
        for (String chunk : chunks) {
            speechTracker.onTextSentToTts(chunk);
            ttsClient.appendChunk(chunk);
        }
    }

    private void closeTtsRoundLocked() {
        if (ttsRoundOpen) {
            ttsClient.endRound();
            ttsRoundOpen = false;
        }
    }
}
