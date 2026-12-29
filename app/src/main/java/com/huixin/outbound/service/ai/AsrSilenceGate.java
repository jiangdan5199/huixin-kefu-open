package com.huixin.outbound.service.ai;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 本地 ASR 静音门控（零网络开销，减少纯静音帧的 ASR 按秒计费）：
 * <ul>
 *   <li>起呼初期及每次命中人声后保持打开 {@code hangoverMs}（默认 1800ms，长于断句阈值，避免破坏服务端 VAD 收尾）；</li>
 *   <li>静默关门期间保留 {@code preRollMs}（默认 300ms）环形缓冲，检测到人声时按序补发，防止吞字首；</li>
 *   <li>长时间静默每 {@code keepaliveMs}（默认 5000ms）透传 1 帧，防止实时 WebSocket 空闲断开。</li>
 * </ul>
 */
final class AsrSilenceGate {

    static final long DEFAULT_PRE_ROLL_MS = 300L;
    static final long DEFAULT_HANGOVER_MS = 1800L;
    static final long DEFAULT_KEEPALIVE_MS = 5000L;

    private final int sampleRate;
    private final long preRollMs;
    private final long hangoverMs;
    private final long keepaliveMs;
    private final ArrayDeque<byte[]> preRoll = new ArrayDeque<>();

    private boolean initialized;
    private boolean open = true;
    private long preRollDurationMs;
    private long lastVoicedAtMs;
    private long lastSentAtMs;
    private long forwardedFrames;
    private long skippedFrames;

    AsrSilenceGate(int sampleRate) {
        this(sampleRate, DEFAULT_PRE_ROLL_MS, DEFAULT_HANGOVER_MS, DEFAULT_KEEPALIVE_MS);
    }

    AsrSilenceGate(int sampleRate, long preRollMs, long hangoverMs, long keepaliveMs) {
        this.sampleRate = sampleRate <= 0 ? 8000 : sampleRate;
        this.preRollMs = Math.max(0L, preRollMs);
        this.hangoverMs = Math.max(0L, hangoverMs);
        this.keepaliveMs = Math.max(1000L, keepaliveMs);
    }

    synchronized void reset() {
        initialized = false;
        open = true;
        preRoll.clear();
        preRollDurationMs = 0L;
        lastVoicedAtMs = 0L;
        lastSentAtMs = 0L;
        forwardedFrames = 0L;
        skippedFrames = 0L;
    }

    /**
     * 过滤一帧 16-bit 单声道 PCM，返回应立刻发送给 ASR 的帧序列（含可能补发的 pre-roll）。
     */
    synchronized List<byte[]> filter(byte[] pcmFrame, double rmsThreshold, long nowMs) {
        if (pcmFrame == null || pcmFrame.length == 0) {
            return Collections.emptyList();
        }
        long frameMs = Math.max(1L, Math.round((pcmFrame.length / 2.0d) * 1000.0d / sampleRate));
        if (!initialized) {
            // 通话刚启动先放行一个 hangover 窗口，避免漏掉对方接通即说的“喂”。
            initialized = true;
            lastVoicedAtMs = nowMs;
            lastSentAtMs = nowMs;
            open = true;
        }
        double rms = AudioEnergyVad.rmsOf(pcmFrame);
        if (rms >= rmsThreshold) {
            lastVoicedAtMs = nowMs;
            lastSentAtMs = nowMs;
            if (!open) {
                open = true;
                List<byte[]> out = new ArrayList<>(preRoll.size() + 1);
                while (!preRoll.isEmpty()) {
                    out.add(preRoll.pollFirst());
                }
                preRollDurationMs = 0L;
                out.add(pcmFrame);
                forwardedFrames += out.size();
                return out;
            }
            forwardedFrames++;
            return Collections.singletonList(pcmFrame);
        }
        if (open) {
            if (nowMs - lastVoicedAtMs <= hangoverMs) {
                lastSentAtMs = nowMs;
                forwardedFrames++;
                return Collections.singletonList(pcmFrame);
            }
            open = false;
        }
        if (nowMs - lastSentAtMs >= keepaliveMs) {
            lastSentAtMs = nowMs;
            forwardedFrames++;
            return Collections.singletonList(pcmFrame);
        }
        pushPreRoll(pcmFrame, frameMs);
        skippedFrames++;
        return Collections.emptyList();
    }

    private void pushPreRoll(byte[] pcmFrame, long frameMs) {
        if (preRollMs <= 0L) {
            return;
        }
        preRoll.offerLast(pcmFrame);
        preRollDurationMs += frameMs;
        while (preRollDurationMs > preRollMs && !preRoll.isEmpty()) {
            byte[] dropped = preRoll.pollFirst();
            long droppedMs = dropped == null ? 0L : Math.max(1L, Math.round((dropped.length / 2.0d) * 1000.0d / sampleRate));
            preRollDurationMs = Math.max(0L, preRollDurationMs - droppedMs);
        }
    }

    synchronized boolean isOpen() {
        return open;
    }

    synchronized long getForwardedFrames() {
        return forwardedFrames;
    }

    synchronized long getSkippedFrames() {
        return skippedFrames;
    }

    synchronized int savedPercent() {
        long total = forwardedFrames + skippedFrames;
        if (total <= 0L) {
            return 0;
        }
        return (int) Math.round((skippedFrames * 100.0d) / total);
    }
}
