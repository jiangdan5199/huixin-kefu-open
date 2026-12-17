package com.huixin.outbound.service.ai;

import android.os.SystemClock;

import com.huixin.outbound.util.Logger;

/**
 * 话轮级延迟埋点：精确测量客户 IPU 结束至 AI 首帧语音实际写入 SCO 的端到端间隙。
 */
public final class TurnMetrics {

    private static final String TAG = "TurnMetrics";

    private static volatile long lastCustomerIpuEndMs;
    private static volatile long turnStartMs;
    private static volatile long lastLoggedGapMs = -1L;

    private TurnMetrics() {
    }

    public static void reset() {
        lastCustomerIpuEndMs = 0L;
        turnStartMs = 0L;
        lastLoggedGapMs = -1L;
    }

    public static void onCustomerIpuStart() {
        turnStartMs = elapsedNowMs();
        lastLoggedGapMs = -1L;
    }

    public static void onCustomerIpuEnd() {
        lastCustomerIpuEndMs = elapsedNowMs();
    }

    public static void onAiFirstAudible() {
        long end = lastCustomerIpuEndMs;
        if (end <= 0L) {
            return;
        }
        long now = elapsedNowMs();
        long gap = Math.max(0L, now - end);
        lastCustomerIpuEndMs = 0L;
        lastLoggedGapMs = gap;
        long totalSpan = turnStartMs > 0L ? Math.max(gap, now - turnStartMs) : gap;
        Logger.i(TAG, "turnGapMs=" + gap + " ipuSpanMs=" + totalSpan);
    }

    public static long lastGapMs() {
        return lastLoggedGapMs;
    }

    private static long elapsedNowMs() {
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
