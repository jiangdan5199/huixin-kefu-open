package com.huixin.outbound.service.ai;

import android.os.SystemClock;

import com.huixin.outbound.util.Logger;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 话轮级延迟埋点：基于真实语音结束时刻（{@code origin + end_time}）与 AI 首帧实际写入 SCO 时刻，
 * 精确测量客户端感知的端到端间隙、ASR 端点耗时与 TTS 重连次数。
 */
public final class TurnMetrics {

    private static final String TAG = "TurnMetrics";

    private static volatile long lastCustomerIpuEndMs;
    private static volatile long turnStartMs;
    private static volatile long lastEndpointMs = -1L;
    private static volatile long lastLoggedGapMs = -1L;
    private static final AtomicInteger TTS_RECONNECTS = new AtomicInteger(0);

    private TurnMetrics() {
    }

    public static void reset() {
        lastCustomerIpuEndMs = 0L;
        turnStartMs = 0L;
        lastEndpointMs = -1L;
        lastLoggedGapMs = -1L;
        TTS_RECONNECTS.set(0);
    }

    /** 仅清除待测的客户话尾时间戳，用于静默探测/无实际回复场景，避免污染下一轮计数。 */
    public static void disarm() {
        lastCustomerIpuEndMs = 0L;
        lastEndpointMs = -1L;
    }

    public static void noteTtsReconnect() {
        TTS_RECONNECTS.incrementAndGet();
    }

    public static int getReconnectCount() {
        return TTS_RECONNECTS.get();
    }

    public static void onCustomerIpuStart() {
        turnStartMs = elapsedNowMs();
        lastLoggedGapMs = -1L;
    }

    public static void onCustomerIpuEnd() {
        onCustomerIpuEndAt(elapsedNowMs());
    }

    /** 使用 ASR 真实语音结束墙钟时间 {@code origin + end_time} 记录 IPU 结束时刻。 */
    public static void onCustomerIpuEndAt(long wallMs) {
        if (wallMs <= 0L) {
            return;
        }
        long now = elapsedNowMs();
        long clampedWall = Math.min(wallMs, now);
        lastCustomerIpuEndMs = clampedWall;
        lastEndpointMs = Math.max(0L, now - clampedWall);
    }

    public static void onAiFirstAudible() {
        long end = lastCustomerIpuEndMs;
        if (end <= 0L) {
            return;
        }
        long now = elapsedNowMs();
        long gap = Math.max(0L, now - end);
        long endpoint = lastEndpointMs;
        lastCustomerIpuEndMs = 0L;
        lastEndpointMs = -1L;
        lastLoggedGapMs = gap;
        long totalSpan = turnStartMs > 0L ? Math.max(gap, now - turnStartMs) : gap;
        Logger.i(TAG, "turnGapMs=" + gap + " endpointMs=" + endpoint
                + " ipuSpanMs=" + totalSpan + " ttsReconnects=" + TTS_RECONNECTS.get());
    }

    public static long lastGapMs() {
        return lastLoggedGapMs;
    }

    /** 供多处音频/引擎状态共用的单调时钟（兼容无 Robolectric 的纯 JVM 单测）。 */
    public static long elapsedNowMs() {
        try {
            return SystemClock.elapsedRealtime();
        } catch (RuntimeException e) {
            String msg = e.getMessage();
            if (msg != null && msg.contains("not mocked")) {
                return System.nanoTime() / 1_000_000L;
            }
            throw e;
        }
    }
}
