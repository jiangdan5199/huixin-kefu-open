package com.huixin.outbound.ui.workbench;

import android.content.Context;
import android.database.Cursor;
import android.text.TextUtils;

import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作台与意向页的只读统计查询：时段趋势、记录摘要、智能体当日统计。
 *
 * <p>全部走 IO 线程的原始 SQL，结果通过 {@link RepositoryCallback} 回到主线程；任何异常都退化为空结果。
 */
public final class CallStatsQuery {

    private static final String TAG = "CallStatsQuery";
    private static final int TREND_START_HOUR = 9;
    private static final int TREND_END_HOUR = 18;

    private CallStatsQuery() {
    }

    /** 单个小时桶：外呼量与接通量。 */
    public static final class HourBucket {
        public final int hour;
        public final int total;
        public final int connected;

        HourBucket(int hour, int total, int connected) {
            this.hour = hour;
            this.total = total;
            this.connected = connected;
        }

        public String label() {
            return hour + "时";
        }

        public int missed() {
            return Math.max(0, total - connected);
        }

        public int connectRate() {
            return total <= 0 ? 0 : Math.round(connected * 100f / total);
        }
    }

    /** 统计页区间快照：指标汇总、A/B/C/D 意向计数、时段桶与智能体表现。 */
    public static final class StatisticsSnapshot {
        public final int totalCalls;
        public final int connectedCalls;
        public final int highIntentCalls;
        public final int avgDurationSec;
        public final int totalDurationSec;
        public final int effectiveCommCalls;
        public final int totalBargeIns;
        public final int totalSilenceProbes;
        public final int totalSilenceRecoveries;
        public final long totalEstimatedCostMilliYuan;
        public final int avgCostMilliYuan;
        public final Map<String, Integer> gradeCounts;
        public final List<HourBucket> hourBuckets;
        public final List<AgentStat> agentStats;

        StatisticsSnapshot(int totalCalls, int connectedCalls, int highIntentCalls,
                           int avgDurationSec, int totalDurationSec,
                           int effectiveCommCalls, int totalBargeIns,
                           int totalSilenceProbes, int totalSilenceRecoveries,
                           long totalEstimatedCostMilliYuan, int avgCostMilliYuan,
                           Map<String, Integer> gradeCounts,
                           List<HourBucket> hourBuckets, List<AgentStat> agentStats) {
            this.totalCalls = totalCalls;
            this.connectedCalls = connectedCalls;
            this.highIntentCalls = highIntentCalls;
            this.avgDurationSec = avgDurationSec;
            this.totalDurationSec = totalDurationSec;
            this.effectiveCommCalls = effectiveCommCalls;
            this.totalBargeIns = totalBargeIns;
            this.totalSilenceProbes = totalSilenceProbes;
            this.totalSilenceRecoveries = totalSilenceRecoveries;
            this.totalEstimatedCostMilliYuan = totalEstimatedCostMilliYuan;
            this.avgCostMilliYuan = avgCostMilliYuan;
            this.gradeCounts = gradeCounts;
            this.hourBuckets = hourBuckets;
            this.agentStats = agentStats;
        }
    }

    /** 智能体区间统计。 */
    public static final class AgentStat {
        public final long agentId;
        public final String agentName;
        public final String agentAvatar;
        public final int total;
        public final int connected;
        public final int highIntent;
        public final int avgDurationSec;

        AgentStat(long agentId, String agentName, String agentAvatar,
                  int total, int connected, int highIntent, int avgDurationSec) {
            this.agentId = agentId;
            this.agentName = agentName;
            this.agentAvatar = agentAvatar;
            this.total = total;
            this.connected = connected;
            this.highIntent = highIntent;
            this.avgDurationSec = avgDurationSec;
        }

        public int connectRate() {
            return total <= 0 ? 0 : Math.round(connected * 100f / total);
        }
    }

    /** 通话主记录的摘要：最近一次已接通明细的纪要、时长与执行智能体头像。 */
    public static final class RecordBrief {
        public final String summary;
        public final int durationSec;
        public final String agentAvatar;

        RecordBrief(String summary, int durationSec, String agentAvatar) {
            this.summary = summary == null ? "" : summary;
            this.durationSec = Math.max(0, durationSec);
            this.agentAvatar = agentAvatar == null ? "" : agentAvatar;
        }
    }

    /** 智能体当日统计。 */
    public static final class AgentTodayStats {
        public final int total;
        public final int connected;

        AgentTodayStats(int total, int connected) {
            this.total = Math.max(0, total);
            this.connected = Math.max(0, connected);
        }

        public int connectRate() {
            return total <= 0 ? 0 : Math.round(connected * 100f / total);
        }
    }

    /**
     * 时段外呼量 / 接通量：默认覆盖 09:00 - 18:00，若区间外存在真实通话则自动扩展起止整点。
     */
    public static void hourlyTrend(Context context, long dayStart, long dayEnd,
                                   RepositoryCallback<List<HourBucket>> cb) {
        AppExecutors.io().execute(() -> {
            List<HourBucket> buckets = new ArrayList<>();
            try {
                Map<Integer, int[]> counts = new HashMap<>();
                Cursor cursor = AppDatabase.get(context.getApplicationContext()).query(
                        "SELECT calledAt, status FROM call_attempts WHERE calledAt >= ? AND calledAt < ?",
                        new Object[]{dayStart, dayEnd});
                if (cursor != null) {
                    try {
                        ZoneId zone = ZoneId.systemDefault();
                        while (cursor.moveToNext()) {
                            long calledAt = cursor.getLong(0);
                            String status = cursor.getString(1);
                            int hour = Instant.ofEpochMilli(calledAt).atZone(zone).getHour();
                            int[] pair = counts.containsKey(hour) ? counts.get(hour) : new int[2];
                            pair[0]++;
                            if (CallAttemptEntity.STATUS_CONNECTED.equals(status)) {
                                pair[1]++;
                            }
                            counts.put(hour, pair);
                        }
                    } finally {
                        cursor.close();
                    }
                }
                buckets = buildHourBuckets(counts, TREND_START_HOUR, TREND_END_HOUR);
            } catch (Throwable error) {
                Logger.w(TAG, "查询时段趋势失败", error);
            }
            List<HourBucket> finalBuckets = buckets;
            AppExecutors.runOnMain(() -> {
                if (cb != null) {
                    cb.onSuccess(finalBuckets);
                }
            });
        });
    }

    /** 将小时计数映射为连续整点桶，确保超出默认工作时段的外呼也能出现在图表里。 */
    public static List<HourBucket> buildHourBuckets(Map<Integer, int[]> counts, int defaultStart, int defaultEnd) {
        int start = defaultStart;
        int end = defaultEnd;
        if (counts != null) {
            for (Integer hour : counts.keySet()) {
                if (hour != null) {
                    start = Math.min(start, Math.max(0, hour));
                    end = Math.max(end, Math.min(23, hour));
                }
            }
        }
        List<HourBucket> buckets = new ArrayList<>();
        for (int hour = start; hour <= end; hour++) {
            int[] pair = counts == null ? null : counts.get(hour);
            buckets.add(new HourBucket(hour, pair == null ? 0 : pair[0], pair == null ? 0 : pair[1]));
        }
        return buckets;
    }

    /** 找出外呼量最高的小时桶；全部为 0 时返回 null。 */
    public static HourBucket findPeakHour(List<HourBucket> buckets) {
        if (buckets == null) {
            return null;
        }
        HourBucket peak = null;
        for (HourBucket bucket : buckets) {
            if (bucket != null && bucket.total > 0 && (peak == null || bucket.total > peak.total)) {
                peak = bucket;
            }
        }
        return peak;
    }

    /** 读取指定时间窗口内的全量统计快照（汇总 KPI、意向分布、时段趋势与智能体排行）。 */
    public static void loadStatistics(Context context, long rangeStart, long rangeEnd,
                                      RepositoryCallback<StatisticsSnapshot> cb) {
        AppExecutors.io().execute(() -> {
            int totalCalls = 0;
            int connectedCalls = 0;
            int highIntentCalls = 0;
            int totalDurationSec = 0;
            int effectiveCommCalls = 0;
            int totalBargeIns = 0;
            int totalSilenceProbes = 0;
            int totalSilenceRecoveries = 0;
            long totalEstimatedCostMilliYuan = 0L;
            Map<String, Integer> gradeCounts = new HashMap<>();
            Map<Integer, int[]> hourCounts = new HashMap<>();
            Map<Long, int[]> agentAcc = new HashMap<>();
            Map<Long, String> agentNames = new HashMap<>();
            Map<Long, String> agentAvatars = new HashMap<>();
            try {
                AppDatabase db = AppDatabase.get(context.getApplicationContext());
                Cursor cursor = db.query(
                        "SELECT a.calledAt, a.status, a.durationSec, a.intentGrade, "
                                + "COALESCE(a.bargeInCount, 0), COALESCE(a.silenceProbeCount, 0), "
                                + "COALESCE(a.silenceRecoveredCount, 0), COALESCE(a.customerTurnCount, 0), "
                                + "COALESCE(a.estimatedCostMilliYuan, 0), "
                                + "COALESCE(r.agentId, 0), COALESCE(g.shortName, COALESCE(g.name, '')), COALESCE(g.avatarUri, '') "
                                + "FROM call_attempts a "
                                + "LEFT JOIN call_records r ON a.recordId = r.id "
                                + "LEFT JOIN agents g ON r.agentId = g.id "
                                + "WHERE a.calledAt >= ? AND a.calledAt < ?",
                        new Object[]{rangeStart, rangeEnd});
                if (cursor != null) {
                    ZoneId zone = ZoneId.systemDefault();
                    try {
                        while (cursor.moveToNext()) {
                            long calledAt = cursor.getLong(0);
                            String status = cursor.getString(1);
                            int durationSec = Math.max(0, cursor.getInt(2));
                            String grade = IntentGradeChip.normalize(cursor.getString(3));
                            int bargeIns = Math.max(0, cursor.getInt(4));
                            int probes = Math.max(0, cursor.getInt(5));
                            int recoveries = Math.max(0, cursor.getInt(6));
                            int customerTurns = Math.max(0, cursor.getInt(7));
                            int costMilli = Math.max(0, cursor.getInt(8));
                            long agentId = cursor.getLong(9);
                            String agentName = cursor.getString(10);
                            String agentAvatar = cursor.getString(11);

                            boolean connected = CallAttemptEntity.STATUS_CONNECTED.equals(status);
                            boolean highIntent = IntentGradeChip.GRADE_A.equals(grade)
                                    || IntentGradeChip.GRADE_B.equals(grade);
                            totalCalls++;
                            totalBargeIns += bargeIns;
                            totalSilenceProbes += probes;
                            totalSilenceRecoveries += recoveries;
                            totalEstimatedCostMilliYuan += costMilli;
                            if (connected) {
                                connectedCalls++;
                                totalDurationSec += durationSec;
                                if (customerTurns >= 2 || durationSec >= 25) {
                                    effectiveCommCalls++;
                                }
                            }
                            if (highIntent) {
                                highIntentCalls++;
                            }
                            if (!grade.isEmpty()) {
                                Integer cur = gradeCounts.get(grade);
                                gradeCounts.put(grade, cur == null ? 1 : cur + 1);
                            }

                            int hour = Instant.ofEpochMilli(calledAt).atZone(zone).getHour();
                            int[] pair = hourCounts.get(hour);
                            if (pair == null) {
                                pair = new int[2];
                                hourCounts.put(hour, pair);
                            }
                            pair[0]++;
                            if (connected) {
                                pair[1]++;
                            }

                            if (agentId > 0) {
                                int[] acc = agentAcc.get(agentId);
                                if (acc == null) {
                                    acc = new int[4];
                                    agentAcc.put(agentId, acc);
                                }
                                acc[0]++;
                                if (connected) {
                                    acc[1]++;
                                    acc[3] += durationSec;
                                }
                                if (highIntent) {
                                    acc[2]++;
                                }
                                agentNames.put(agentId, TextUtils.isEmpty(agentName) ? "智能体#" + agentId : agentName);
                                agentAvatars.put(agentId, agentAvatar == null ? "" : agentAvatar);
                            }
                        }
                    } finally {
                        cursor.close();
                    }
                }
            } catch (Throwable error) {
                Logger.w(TAG, "加载外呼统计失败", error);
            }
            int avgDuration = connectedCalls <= 0 ? 0 : Math.round(totalDurationSec / (float) connectedCalls);
            List<HourBucket> buckets = buildHourBuckets(hourCounts, TREND_START_HOUR, TREND_END_HOUR);
            List<AgentStat> agents = new ArrayList<>();
            for (Map.Entry<Long, int[]> entry : agentAcc.entrySet()) {
                long id = entry.getKey();
                int[] acc = entry.getValue();
                int avg = acc[1] <= 0 ? 0 : Math.round(acc[3] / (float) acc[1]);
                agents.add(new AgentStat(id, agentNames.get(id), agentAvatars.get(id),
                        acc[0], acc[1], acc[2], avg));
            }
            Collections.sort(agents, (left, right) -> Integer.compare(right.total, left.total));
            int avgCostMilliYuan = totalCalls <= 0
                    ? 0 : Math.round(totalEstimatedCostMilliYuan / (float) totalCalls);
            StatisticsSnapshot snapshot = new StatisticsSnapshot(
                    totalCalls, connectedCalls, highIntentCalls, avgDuration, totalDurationSec,
                    effectiveCommCalls, totalBargeIns, totalSilenceProbes, totalSilenceRecoveries,
                    totalEstimatedCostMilliYuan, avgCostMilliYuan,
                    gradeCounts, buckets, agents);
            AppExecutors.runOnMain(() -> {
                if (cb != null) {
                    cb.onSuccess(snapshot);
                }
            });
        });
    }

    /**
     * 批量读取通话主记录的摘要（最近一次已接通明细）与执行智能体头像。
     */
    public static void recordBriefs(Context context, List<Long> recordIds,
                                    RepositoryCallback<Map<Long, RecordBrief>> cb) {
        AppExecutors.io().execute(() -> {
            Map<Long, RecordBrief> result = new LinkedHashMap<>();
            try {
                AppDatabase db = AppDatabase.get(context.getApplicationContext());
                Map<Long, String> avatarByAgent = new HashMap<>();
                for (Long recordId : recordIds) {
                    if (recordId == null || recordId <= 0) {
                        continue;
                    }
                    Cursor cursor = db.query(
                            "SELECT a.summary, a.durationSec, a.status, r.agentId "
                                    + "FROM call_attempts a JOIN call_records r ON a.recordId = r.id "
                                    + "WHERE a.recordId = ? ORDER BY a.seqNo ASC",
                            new Object[]{recordId});
                    if (cursor == null) {
                        continue;
                    }
                    try {
                        String summary = "";
                        int durationSec = 0;
                        long agentId = 0L;
                        boolean found = false;
                        while (cursor.moveToNext()) {
                            boolean connected = CallAttemptEntity.STATUS_CONNECTED.equals(cursor.getString(2));
                            agentId = cursor.getLong(3);
                            if (!connected) {
                                continue;
                            }
                            summary = cursor.getString(0);
                            durationSec = cursor.getInt(1);
                            found = true;
                        }
                        if (!found && agentId <= 0) {
                            continue;
                        }
                        result.put(recordId, new RecordBrief(summary, durationSec,
                                avatarByAgent(db, avatarByAgent, agentId)));
                    } finally {
                        cursor.close();
                    }
                }
            } catch (Throwable error) {
                Logger.w(TAG, "查询通话摘要失败", error);
            }
            AppExecutors.runOnMain(() -> {
                if (cb != null) {
                    cb.onSuccess(result);
                }
            });
        });
    }

    private static String avatarByAgent(AppDatabase db, Map<Long, String> cache, long agentId) {
        if (agentId <= 0) {
            return "";
        }
        if (cache.containsKey(agentId)) {
            return cache.get(agentId);
        }
        String avatar = "";
        Cursor cursor = db.query("SELECT avatarUri FROM agents WHERE id = ? LIMIT 1", new Object[]{agentId});
        if (cursor != null) {
            try {
                if (cursor.moveToFirst()) {
                    avatar = cursor.getString(0);
                }
            } finally {
                cursor.close();
            }
        }
        cache.put(agentId, avatar);
        return avatar;
    }

    /**
     * 今日各智能体的外呼量与接通量。
     */
    public static void agentTodayStats(Context context, long dayStart, long dayEnd,
                                       RepositoryCallback<Map<Long, AgentTodayStats>> cb) {
        AppExecutors.io().execute(() -> {
            Map<Long, AgentTodayStats> result = new LinkedHashMap<>();
            try {
                Map<Long, int[]> counts = new HashMap<>();
                Cursor cursor = AppDatabase.get(context.getApplicationContext()).query(
                        "SELECT r.agentId, a.status FROM call_attempts a "
                                + "JOIN call_records r ON a.recordId = r.id "
                                + "WHERE a.calledAt >= ? AND a.calledAt < ?",
                        new Object[]{dayStart, dayEnd});
                if (cursor != null) {
                    try {
                        while (cursor.moveToNext()) {
                            long agentId = cursor.getLong(0);
                            if (agentId <= 0) {
                                continue;
                            }
                            int[] pair = counts.containsKey(agentId) ? counts.get(agentId) : new int[2];
                            pair[0]++;
                            if (CallAttemptEntity.STATUS_CONNECTED.equals(cursor.getString(1))) {
                                pair[1]++;
                            }
                            counts.put(agentId, pair);
                        }
                    } finally {
                        cursor.close();
                    }
                }
                for (Map.Entry<Long, int[]> entry : counts.entrySet()) {
                    result.put(entry.getKey(), new AgentTodayStats(entry.getValue()[0], entry.getValue()[1]));
                }
            } catch (Throwable error) {
                Logger.w(TAG, "查询智能体当日统计失败", error);
            }
            AppExecutors.runOnMain(() -> {
                if (cb != null) {
                    cb.onSuccess(result);
                }
            });
        });
    }
}
