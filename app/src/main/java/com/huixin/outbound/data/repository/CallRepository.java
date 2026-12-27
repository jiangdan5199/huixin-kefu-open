package com.huixin.outbound.data.repository;

import android.content.Context;

import androidx.lifecycle.LiveData;

import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.dao.CallDao;
import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 通话聚合仓储：通话主记录 + 多次呼叫明细 + 当日统计。
 */
public final class CallRepository {

    private static final String EVOLUTION_SEPARATOR = " → ";
    private static final String ENTRY_MISSED = "未接通";

    private static volatile CallRepository instance;

    private final AppDatabase db;
    private final CallDao callDao;

    private CallRepository(Context context) {
        this.db = AppDatabase.get(context.getApplicationContext());
        this.callDao = db.callDao();
    }

    public static CallRepository get(Context context) {
        if (instance == null) {
            synchronized (CallRepository.class) {
                if (instance == null) {
                    instance = new CallRepository(context);
                }
            }
        }
        return instance;
    }

    public LiveData<List<CallRecordEntity>> observeAllRecords() {
        return callDao.observeAllRecords();
    }

    public void loadRecord(long recordId, RepositoryCallback<CallRecordEntity> cb) {
        Repositories.exec(() -> callDao.loadRecordById(recordId), cb);
    }

    public LiveData<CallRecordEntity> observeRecordById(long recordId) {
        return callDao.observeRecordById(recordId);
    }

    public void loadRecordByPhone(String phone, RepositoryCallback<CallRecordEntity> cb) {
        final String key = phoneKey(phone);
        Repositories.exec(() -> callDao.loadRecordByPhone(key), cb);
    }

    public LiveData<List<CallAttemptEntity>> observeAttempts(long recordId) {
        return callDao.observeAttempts(recordId);
    }

    public void loadAttempts(long recordId, RepositoryCallback<List<CallAttemptEntity>> cb) {
        Repositories.exec(() -> callDao.loadAttempts(recordId), cb);
    }

    public void loadAttempt(long attemptId, RepositoryCallback<CallAttemptEntity> cb) {
        Repositories.exec(() -> callDao.loadAttemptById(attemptId), cb);
    }

    /**
     * 开始一次呼叫：按号码查找或创建通话主记录，并插入一条待回填的呼叫明细。
     *
     * @return 本次呼叫的记录句柄
     */
    public void beginAttempt(long agentId, long customerId, String customerName, String phone,
                             RepositoryCallback<AttemptHandle> cb) {
        beginAttempt(agentId, customerId, customerName, phone, "", cb);
    }

    /** 发起一次呼叫并落库（含人工备注）。 */
    public void beginAttempt(long agentId, long customerId, String customerName, String phone,
                             String note, RepositoryCallback<AttemptHandle> cb) {
        Repositories.exec(() -> {
            String key = phoneKey(phone);
            if (key.isEmpty()) {
                throw new IllegalArgumentException("号码不能为空");
            }
            long now = TimeUtil.now();
            AttemptHandle handle = new AttemptHandle();
            db.runInTransaction(() -> {
                CallRecordEntity record = callDao.loadRecordByPhone(key);
                if (record == null) {
                    record = new CallRecordEntity();
                    record.customerId = customerId;
                    record.customerName = customerName == null ? "" : customerName;
                    record.phone = key;
                    record.agentId = agentId;
                    record.latestIntent = "";
                    record.latestScore = 0;
                    record.attemptCount = 0;
                    record.connectedCount = 0;
                    record.intentEvolution = "";
                    record.updatedAt = now;
                    record.id = callDao.insertRecord(record);
                } else {
                    if (customerId > 0) {
                        record.customerId = customerId;
                    }
                    if (customerName != null && !customerName.isEmpty()) {
                        record.customerName = customerName;
                    }
                    if (agentId > 0) {
                        record.agentId = agentId;
                    }
                }
                int seqNo = callDao.maxSeqNo(record.id) + 1;
                CallAttemptEntity attempt = new CallAttemptEntity();
                attempt.recordId = record.id;
                attempt.seqNo = seqNo;
                attempt.calledAt = now;
                attempt.status = CallAttemptEntity.STATUS_MISSED;
                attempt.durationSec = 0;
                attempt.recordingPath = "";
                attempt.note = note == null ? "" : note;
                attempt.intentGrade = "";
                attempt.intentScore = 0;
                attempt.scoreDelta = 0;
                attempt.intentReason = "";
                attempt.dimsJson = "[]";
                attempt.slotsJson = "{}";
                attempt.transcriptJson = "[]";
                attempt.missReason = "";
                attempt.summary = "";
                long attemptId = callDao.insertAttempt(attempt);

                record.attemptCount = seqNo;
                record.updatedAt = now;
                callDao.updateRecord(record);

                handle.recordId = record.id;
                handle.attemptId = attemptId;
                handle.seqNo = seqNo;
                handle.attemptCount = seqNo;
            });
            return handle;
        }, cb);
    }

    /**
     * 结束一次呼叫：回填明细并重算主记录的接通数、最新意向与意向演变。
     */
    public void finishAttempt(long recordId, long attemptId, boolean connected, int durationSec,
                              String recordingPath, String missReason, String transcriptJson,
                              RepositoryCallback<Boolean> cb) {
        finishAttempt(recordId, attemptId, connected, durationSec, recordingPath, missReason,
                transcriptJson, 0, 0, 0, 0, 0, cb);
    }

    /**
     * 结束一次呼叫（含单通质量与成本估算指标）。
     */
    public void finishAttempt(long recordId, long attemptId, boolean connected, int durationSec,
                              String recordingPath, String missReason, String transcriptJson,
                              int bargeInCount, int silenceProbeCount, int silenceRecoveredCount,
                              int customerTurnCount, int estimatedCostMilliYuan,
                              RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> db.runInTransaction(() -> {
            CallAttemptEntity attempt = callDao.loadAttemptById(attemptId);
            if (attempt == null) {
                throw new IllegalStateException("呼叫明细不存在: " + attemptId);
            }
            attempt.status = connected ? CallAttemptEntity.STATUS_CONNECTED : CallAttemptEntity.STATUS_MISSED;
            attempt.durationSec = Math.max(0, durationSec);
            attempt.recordingPath = recordingPath == null ? "" : recordingPath;
            attempt.missReason = missReason == null ? "" : missReason;
            attempt.bargeInCount = Math.max(0, bargeInCount);
            attempt.silenceProbeCount = Math.max(0, silenceProbeCount);
            attempt.silenceRecoveredCount = Math.max(0, silenceRecoveredCount);
            attempt.customerTurnCount = Math.max(0, customerTurnCount);
            attempt.estimatedCostMilliYuan = Math.max(0, estimatedCostMilliYuan);
            if (transcriptJson != null && !transcriptJson.isEmpty()) {
                attempt.transcriptJson = transcriptJson;
            }
            callDao.updateAttempt(attempt);
            recomputeRecord(recordId);
        }), cb);
    }

    /**
     * 写入挂断后的意向分析结果，并同步主记录的最新意向与意向演变。
     */
    public void saveIntentResult(long recordId, long attemptId, String grade, int score, String reason,
                                 String summary, String dimsJson, String slotsJson, int scoreDelta,
                                 RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> db.runInTransaction(() -> {
            CallAttemptEntity attempt = callDao.loadAttemptById(attemptId);
            if (attempt == null) {
                throw new IllegalStateException("呼叫明细不存在: " + attemptId);
            }
            attempt.intentGrade = grade == null ? "" : grade;
            attempt.intentScore = score;
            attempt.intentReason = reason == null ? "" : reason;
            attempt.summary = summary == null ? "" : summary;
            attempt.dimsJson = dimsJson == null || dimsJson.isEmpty() ? "[]" : dimsJson;
            attempt.slotsJson = slotsJson == null || slotsJson.isEmpty() ? "{}" : slotsJson;
            attempt.scoreDelta = scoreDelta;
            callDao.updateAttempt(attempt);
            recomputeRecord(recordId);
        }), cb);
    }

    public void todayStats(RepositoryCallback<TodayStats> cb) {
        Repositories.exec(() -> {
            long start = TimeUtil.startOfToday();
            long end = TimeUtil.endOfToday();
            TodayStats stats = new TodayStats();
            stats.totalCalls = callDao.countAttemptsInRange(start, end);
            stats.connectedCalls = callDao.countConnectedInRange(start, end);
            stats.highIntentCalls = callDao.countHighIntentInRange(start, end);
            stats.avgDurationSec = (int) Math.round(callDao.avgDurationInRange(start, end));
            List<CallDao.GradeCount> distribution = callDao.gradeDistribution(start, end);
            stats.gradeDistribution = distribution == null ? new ArrayList<CallDao.GradeCount>() : distribution;
            return stats;
        }, cb);
    }

    public void loadRecentRecords(int limit, RepositoryCallback<List<CallRecordEntity>> cb) {
        final int size = limit <= 0 ? 20 : limit;
        Repositories.exec(() -> callDao.loadRecentRecords(size), cb);
    }

    /**
     * 重算主记录：接通次数、最新意向/评分（取最新一条已接通明细）与意向演变文本。
     */
    private void recomputeRecord(long recordId) {
        CallRecordEntity record = callDao.loadRecordById(recordId);
        if (record == null) {
            return;
        }
        List<CallAttemptEntity> attempts = callDao.loadAttempts(recordId);
        applyAttempts(record, attempts);
        record.updatedAt = TimeUtil.now();
        callDao.updateRecord(record);
    }

    /**
     * 依据呼叫明细列表重算主记录的接通数、最新意向与意向演变（不改动 {@code updatedAt}）。
     *
     * <p>通话写回与演示数据写入共用同一套聚合规则，保证两处口径完全一致。
     */
    public static void applyAttempts(CallRecordEntity record, List<CallAttemptEntity> attempts) {
        if (record == null) {
            return;
        }
        List<CallAttemptEntity> source = attempts == null ? new ArrayList<CallAttemptEntity>() : attempts;
        int connected = 0;
        CallAttemptEntity newestConnected = null;
        CallAttemptEntity newestGradedConnected = null;
        StringBuilder evolution = new StringBuilder();
        String lastEntry = null;
        for (CallAttemptEntity attempt : source) {
            boolean isConnected = CallAttemptEntity.STATUS_CONNECTED.equals(attempt.status);
            if (isConnected) {
                connected++;
                if (newestConnected == null || attempt.seqNo > newestConnected.seqNo) {
                    newestConnected = attempt;
                }
                if (attempt.intentGrade != null && !attempt.intentGrade.trim().isEmpty()
                        && (newestGradedConnected == null || attempt.seqNo > newestGradedConnected.seqNo)) {
                    newestGradedConnected = attempt;
                }
            }
            String entry = evolutionEntry(attempt);
            if (entry.isEmpty() || entry.equals(lastEntry)) {
                continue;
            }
            if (evolution.length() > 0) {
                evolution.append(EVOLUTION_SEPARATOR);
            }
            evolution.append(entry);
            lastEntry = entry;
        }
        record.attemptCount = source.size();
        record.connectedCount = connected;
        CallAttemptEntity intentSource = newestGradedConnected != null ? newestGradedConnected : newestConnected;
        if (intentSource != null) {
            record.latestIntent = intentSource.intentGrade;
            record.latestScore = intentSource.intentScore;
        }
        record.intentEvolution = evolution.toString();
    }

    private static String evolutionEntry(CallAttemptEntity attempt) {
        if (!CallAttemptEntity.STATUS_CONNECTED.equals(attempt.status)) {
            return ENTRY_MISSED;
        }
        if (attempt.intentGrade == null || attempt.intentGrade.trim().isEmpty()) {
            return "";
        }
        String grade = attempt.intentGrade.trim();
        if (!grade.endsWith("类")) {
            grade = grade + "类";
        }
        return grade + "(" + attempt.intentScore + "分)";
    }

    private static String phoneKey(String phone) {
        String normalized = PhoneUtil.normalize(phone);
        return normalized.isEmpty() ? (phone == null ? "" : phone.trim()) : normalized;
    }

    /** 一次呼叫的记录句柄。 */
    public static final class AttemptHandle {
        public long recordId;
        public long attemptId;
        public int seqNo;
        public int attemptCount;
    }

    /** 当日通话统计。 */
    public static final class TodayStats {
        public int totalCalls;
        public int connectedCalls;
        public int highIntentCalls;
        public int avgDurationSec;
        public List<CallDao.GradeCount> gradeDistribution = new ArrayList<>();
    }
}
