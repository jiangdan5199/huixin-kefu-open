package com.huixin.outbound.service.call;

import com.huixin.outbound.data.db.entity.OutboundTaskEntity;

/**
 * 任务级重呼策略与防频呼间隔解析，确保不重呼/次数/延时与任务自身防频呼设置生效。
 */
public final class TaskRetryPolicy {

    private static final long HOUR_MS = 60L * 60L * 1000L;
    private static final long HALF_HOUR_MS = 30L * 60L * 1000L;
    private static final long DAY_MS = 24L * HOUR_MS;

    private TaskRetryPolicy() {
    }

    /** 根据任务重呼策略与全局最大重呼上限，计算单条客户允许的最大重呼次数。 */
    public static int maxRetriesFor(OutboundTaskEntity task, int globalMaxRetry) {
        String policy = task == null || task.retryPolicy == null ? "" : task.retryPolicy.trim();
        if (policy.contains("不重呼")) {
            return 0;
        }
        int safeGlobal = Math.max(0, globalMaxRetry);
        if (policy.isEmpty()) {
            return safeGlobal;
        }
        if (policy.contains("1 次") || policy.contains("1次")) {
            return Math.min(1, safeGlobal);
        }
        return safeGlobal;
    }

    /** 根据任务策略计算下次重呼延迟（毫秒）。 */
    public static long retryDelayMs(OutboundTaskEntity task) {
        String policy = task == null || task.retryPolicy == null ? "" : task.retryPolicy.trim();
        if (policy.contains("30 分钟")) {
            return HALF_HOUR_MS;
        }
        if (policy.contains("2 小时")) {
            return 2L * HOUR_MS;
        }
        if (policy.contains("次日")) {
            return DAY_MS;
        }
        if (policy.contains("1 小时")) {
            return HOUR_MS;
        }
        return HOUR_MS;
    }

    /**
     * 计算下次允许重呼的时间戳：对于“次日”策略，若 24h 后恰好错过任务允许时段（例如 17:59 未接 +24h 落在 18:00 窗口外），
     * 自动校准到次日第一个合法时段起点，防止顺延至第 3 天。
     */
    public static long computeNextRetryAtMs(OutboundTaskEntity task, long nowMs) {
        String policy = task == null || task.retryPolicy == null ? "" : task.retryPolicy.trim();
        long candidate = nowMs + retryDelayMs(task);
        if (policy.contains("次日") && task != null && task.scheduleWindow != null
                && com.huixin.outbound.util.TimeUtil.hasValidWindows(task.scheduleWindow)
                && !com.huixin.outbound.util.TimeUtil.isWithinWindow(task.scheduleWindow, candidate)) {
            long tomorrowStart = com.huixin.outbound.util.TimeUtil.nextWindowStart(
                    task.scheduleWindow, com.huixin.outbound.util.TimeUtil.endOfToday());
            if (tomorrowStart > nowMs) {
                return tomorrowStart;
            }
        }
        return candidate;
    }

    /** 优先取任务级防频呼区间（秒），无效时回落到全局设置。 */
    public static int[] cooldownRangeSec(OutboundTaskEntity task, int globalMinSec, int globalMaxSec) {
        int fallbackMin = Math.max(1, globalMinSec);
        int fallbackMax = Math.max(fallbackMin, globalMaxSec);
        if (task == null || task.intervalMinSec <= 0) {
            return new int[]{fallbackMin, fallbackMax};
        }
        int min = Math.max(1, task.intervalMinSec);
        int max = task.intervalMaxSec >= min ? task.intervalMaxSec : Math.max(min, fallbackMax);
        return new int[]{min, max};
    }
}
