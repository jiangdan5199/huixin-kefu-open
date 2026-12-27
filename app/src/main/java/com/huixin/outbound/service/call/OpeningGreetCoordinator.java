package com.huixin.outbound.service.call;

import com.huixin.outbound.service.ai.CustomerCallProfile;
import com.huixin.outbound.service.ai.TurnMetrics;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 接通后开场让位与防抢话协调器：
 * <ul>
 *   <li>原子性争抢唯一开场权，杜绝定时器与 ASR 回调并发触发双开场；</li>
 *   <li>客户只要仍在开口（任意非空 partial），自动顺延等待直至 deadline，超时则让出开场由客户话轮自然接管；</li>
 *   <li>开场播报中收到的纯“喂/你好”仅作应声吞掉，防止重复开场与竞争回合。</li>
 * </ul>
 */
final class OpeningGreetCoordinator {

    interface Scheduler {
        void schedule(Runnable runnable, long delayMs);
        void cancel(Runnable runnable);
        long nowMs();
    }

    private final Object lock = new Object();
    private final Scheduler scheduler;
    private final Runnable onFireOpening;
    private final Runnable timeoutTask;

    private volatile boolean pending;
    private volatile boolean openingPlaying;
    private long deadlineAtMs;
    private boolean claimed;

    OpeningGreetCoordinator(Scheduler scheduler, Runnable onFireOpening) {
        this.scheduler = scheduler;
        this.onFireOpening = onFireOpening;
        this.timeoutTask = () -> triggerIfPending("greet_window");
    }

    void reset() {
        synchronized (lock) {
            pending = false;
            openingPlaying = false;
            deadlineAtMs = 0L;
            claimed = false;
            scheduler.cancel(timeoutTask);
        }
    }

    void onConnected(int greetWindowMs) {
        if (greetWindowMs <= 0) {
            synchronized (lock) {
                pending = false;
                claimed = true;
                openingPlaying = true;
                scheduler.cancel(timeoutTask);
            }
            onFireOpening.run();
            return;
        }
        long delay = Math.min(1500L, greetWindowMs);
        synchronized (lock) {
            claimed = false;
            pending = true;
            deadlineAtMs = scheduler.nowMs() + Math.max(delay + 600L, 1200L);
            scheduler.cancel(timeoutTask);
            scheduler.schedule(timeoutTask, delay);
        }
    }

    /** 任意非空 partial 均顺延等待（最多 280ms，不超过 deadline）；若到 deadline 仍在讲则让出开场。 */
    boolean onPartial(String partialText) {
        if (partialText == null || partialText.trim().isEmpty()) {
            return false;
        }
        synchronized (lock) {
            if (!pending) {
                return false;
            }
            long now = scheduler.nowMs();
            long remain = deadlineAtMs - now;
            scheduler.cancel(timeoutTask);
            if (remain > 0L) {
                scheduler.schedule(timeoutTask, Math.min(280L, remain));
                return false;
            }
            if (!claimed) {
                claimed = true;
                pending = false;
                return true;
            }
            return false;
        }
    }

    /** 返回 true 表示本次 final 已由协调器消费（触发开场或开场期间冗余招呼），调用方无需再进 orchestrator。 */
    boolean consumeFinalIfHandled(String finalText, boolean engineSpeaking) {
        boolean shouldTriggerNow = false;
        synchronized (lock) {
            if (pending) {
                if (CustomerCallProfile.isPickupGreeting(finalText)) {
                    claimed = true;
                    pending = false;
                    openingPlaying = true;
                    scheduler.cancel(timeoutTask);
                    shouldTriggerNow = true;
                } else {
                    pending = false;
                    claimed = true;
                    scheduler.cancel(timeoutTask);
                    return false;
                }
            } else if ((openingPlaying || engineSpeaking) && CustomerCallProfile.isPickupGreeting(finalText)) {
                TurnMetrics.disarm();
                return true;
            } else {
                return false;
            }
        }
        if (shouldTriggerNow) {
            TurnMetrics.disarm();
            onFireOpening.run();
            return true;
        }
        return false;
    }

    boolean triggerIfPending(String reason) {
        synchronized (lock) {
            if (!pending || claimed) {
                return false;
            }
            claimed = true;
            pending = false;
            openingPlaying = true;
            scheduler.cancel(timeoutTask);
        }
        onFireOpening.run();
        return true;
    }

    void onOpeningFinishedOrInterrupted() {
        synchronized (lock) {
            openingPlaying = false;
        }
    }

    boolean isPending() {
        return pending;
    }
}
