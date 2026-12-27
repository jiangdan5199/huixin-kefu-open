package com.huixin.outbound.service.call;

import android.content.Context;
import android.os.PowerManager;

import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.util.TimeUtil;

import java.util.List;

/**
 * 批量任务时段筛选、下次唤醒计算与服务 WakeLock 管理。
 */
final class BatchCallWindowHelper {

    private static final long WAKELOCK_TIMEOUT_MS = 10L * 60L * 1000L;
    private static final long WAKELOCK_RENEW_INTERVAL_MS = 7L * 60L * 1000L;
    private PowerManager.WakeLock wakeLock;
    private long wakeLockAcquiredAtMs;

    static OutboundTaskEntity pickNextRunning(List<OutboundTaskEntity> runningTasks, long lastTaskId) {
        int index = 0;
        for (int i = 0; i < runningTasks.size(); i++) {
            if (runningTasks.get(i).id == lastTaskId) {
                index = (i + 1) % runningTasks.size();
                break;
            }
        }
        return runningTasks.get(index);
    }

    static OutboundTaskEntity findAlternativeInWindow(List<OutboundTaskEntity> runningTasks,
                                                      long excludeId, long now) {
        for (OutboundTaskEntity candidate : runningTasks) {
            if (candidate != null && candidate.id != excludeId
                    && TimeUtil.isWithinWindow(candidate.scheduleWindow, now)) {
                return candidate;
            }
        }
        return null;
    }

    static long earliestWindowStart(List<OutboundTaskEntity> runningTasks, long now) {
        long earliest = Long.MAX_VALUE;
        for (OutboundTaskEntity candidate : runningTasks) {
            if (candidate == null || !TimeUtil.hasValidWindows(candidate.scheduleWindow)) {
                continue;
            }
            long start = TimeUtil.nextWindowStart(candidate.scheduleWindow, now);
            if (start > now && start < earliest) {
                earliest = start;
            }
        }
        return earliest == Long.MAX_VALUE ? now + 60L * 60_000L : earliest;
    }

    synchronized void acquireWakeLock(Context context) {
        long now = System.currentTimeMillis();
        if (wakeLock != null && wakeLock.isHeld()
                && (now - wakeLockAcquiredAtMs) < WAKELOCK_RENEW_INTERVAL_MS) {
            return;
        }
        if (wakeLock == null) {
            PowerManager powerManager = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (powerManager == null) {
                return;
            }
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HuixinOutbound:CallService");
            wakeLock.setReferenceCounted(false);
        }
        wakeLock.acquire(WAKELOCK_TIMEOUT_MS);
        wakeLockAcquiredAtMs = now;
    }

    synchronized void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        wakeLock = null;
        wakeLockAcquiredAtMs = 0L;
    }
}
