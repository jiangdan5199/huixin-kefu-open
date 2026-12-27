package com.huixin.outbound.service.call;

import android.content.Context;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;

import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.service.ai.BailianConfig;
import com.huixin.outbound.service.ai.BailianDuplexVoiceEngine;
import com.huixin.outbound.service.ai.PostCallIntentAnalyzer;
import com.huixin.outbound.service.ai.dto.PostCallAnalysis;
import com.huixin.outbound.ui.workbench.CallJsonParser;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 通话结束后的归档收尾：刷新客户最近联系时间、执行指数退避意向分析，并支持启动/详情页自动补算未完成分析。
 */
public final class CallPostProcessor {

    private static final String TAG = "CallSession";
    private static final long[] RETRY_DELAYS_MS = {2500L, 6000L};
    private static final Set<Long> IN_FLIGHT_ATTEMPTS = ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.ScheduledExecutorService RETRY_SCHEDULER =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "hx-postcall-retry");
                thread.setDaemon(true);
                return thread;
            });

    private CallPostProcessor() {
    }

    static void finishCall(Context appContext, SecurePrefsManager prefs, BailianDuplexVoiceEngine engineForAnalysis,
                           long recordId, long attemptId, long customerId, String customerName, String phone,
                           boolean wasConnected, int durationSec, String recordingPath, String missReason,
                           List<TranscriptLine> lines,
                           int bargeInCount, int silenceProbeCount, int silenceRecoveredCount,
                           int customerTurnCount, int estimatedCostMilliYuan, String pendingTodoNote) {
        String transcriptJson = PostCallIntentAnalyzer.buildTranscriptJson(lines);
        String transcriptText = PostCallIntentAnalyzer.buildTranscriptText(lines);
        if (attemptId > 0L) {
            CallRepository.get(appContext).finishAttempt(recordId, attemptId, wasConnected, durationSec,
                    recordingPath, missReason == null ? "" : missReason, transcriptJson,
                    bargeInCount, silenceProbeCount, silenceRecoveredCount, customerTurnCount,
                    estimatedCostMilliYuan,
                    new RepositoryCallback<Boolean>() {
                        @Override
                        public void onSuccess(Boolean result) {
                            runPostAnalysis(appContext, prefs, engineForAnalysis,
                                    recordId, attemptId, customerId, customerName,
                                    phone, transcriptText, wasConnected, pendingTodoNote);
                        }

                        @Override
                        public void onError(Throwable error) {
                            Logger.e(TAG, "finish attempt failed", error);
                        }
                    });
        } else {
            Logger.e(TAG, "skip finishAttempt: invalid attemptId=0 record=" + recordId);
        }
        touchCustomerLastCall(appContext, customerId);
        RecordingStorageCleaner.pruneInBackground(appContext, recordingPath);
    }

    static boolean checkSensitiveAndAlert(Context appContext, SecurePrefsManager prefs,
                                          SensitiveWordFilter filter, CallSessionManager.Listener listener,
                                          String text) {
        if (filter == null || !prefs.isSensitiveWordAlertEnabled()) return false;
        String word = filter.firstMatch(text);
        if (word == null) return false;
        Logger.w(TAG, "sensitive word hit: " + word);
        if (listener != null) listener.onSensitiveWord(word);
        if (prefs.isVibrateOnSensitiveWord()) {
            try {
                Vibrator vibrator = (Vibrator) appContext.getSystemService(Context.VIBRATOR_SERVICE);
                if (vibrator != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vibrator.vibrate(VibrationEffect.createOneShot(200L, VibrationEffect.DEFAULT_AMPLITUDE));
                    } else {
                        vibrator.vibrate(200L);
                    }
                }
            } catch (SecurityException error) {
                Logger.w(TAG, "vibrate permission denied", error);
            }
        }
        return true;
    }

    static void touchCustomerLastCall(Context appContext, long customerId) {
        if (customerId <= 0) {
            return;
        }
        CustomerRepository.get(appContext).updateLastCallAt(customerId, System.currentTimeMillis(),
                new RepositoryCallback<Boolean>() {
                    @Override public void onSuccess(Boolean result) {}
                    @Override public void onError(Throwable error) {
                        Logger.w(TAG, "update lastCallAt failed", error);
                    }
                });
    }

    static void runPostAnalysis(Context appContext, SecurePrefsManager prefs,
                                BailianDuplexVoiceEngine engine, long recordId, long attemptId,
                                long customerId, String customerName,
                                String phone, String transcriptText, boolean connected,
                                String pendingTodoNote) {
        if (!prefs.isAutoGenerateSummaryEnabled()) {
            Logger.i(TAG, "auto summary disabled by user");
            return;
        }
        if (!connected || transcriptText == null || transcriptText.trim().isEmpty()) {
            Logger.i(TAG, "skip post analysis: connected=" + connected);
            return;
        }
        if (attemptId > 0L && !IN_FLIGHT_ATTEMPTS.add(attemptId)) {
            return;
        }
        PostCallIntentAnalyzer analyzer = new PostCallIntentAnalyzer(appContext, engine);
        analyzeWithRetry(analyzer, transcriptText, recordId, attemptId, customerId, customerName,
                phone, pendingTodoNote, 0, null);
    }

    /**
     * 冷启动或网络恢复后，扫描并补算最近因进程终止/弱网而缺失意向分析的已接通记录。
     */
    public static void recoverPendingAnalyses(Context context) {
        if (context == null) {
            return;
        }
        Context appContext = context.getApplicationContext();
        AppExecutors.io().execute(() -> {
            try {
                SecurePrefsManager prefs = SecurePrefsManager.get(appContext);
                if (!prefs.isAutoGenerateSummaryEnabled() || !BailianConfig.from(prefs).isConfigured()) {
                    return;
                }
                AppDatabase db = AppDatabase.get(appContext);
                List<CallAttemptEntity> pending = db.callDao().loadPendingAnalysisAttempts(20);
                if (pending == null || pending.isEmpty()) {
                    return;
                }
                int recovered = 0;
                for (CallAttemptEntity attempt : pending) {
                    if (attempt == null) {
                        continue;
                    }
                    CallRecordEntity record = db.callDao().loadRecordById(attempt.recordId);
                    if (recoverAttemptInternal(appContext, prefs, record, attempt, null)) {
                        recovered++;
                        if (recovered >= 5) {
                            break;
                        }
                    }
                }
                if (recovered > 0) {
                    Logger.i(TAG, "recover pending post-call analyses count=" + recovered);
                }
            } catch (Throwable error) {
                Logger.w(TAG, "recover pending analyses failed", error);
            }
        });
    }

    /** 手动/详情页按单条明细异步补算意向分析。 */
    public static void recoverAttemptAsync(Context context, CallRecordEntity record,
                                           CallAttemptEntity attempt, Runnable onUpdated) {
        if (context == null || attempt == null) {
            return;
        }
        Context appContext = context.getApplicationContext();
        AppExecutors.io().execute(() -> recoverAttemptInternal(
                appContext, SecurePrefsManager.get(appContext), record, attempt, onUpdated));
    }

    private static boolean recoverAttemptInternal(Context appContext, SecurePrefsManager prefs,
                                                  CallRecordEntity record, CallAttemptEntity attempt,
                                                  Runnable onUpdated) {
        if (!prefs.isAutoGenerateSummaryEnabled() || !BailianConfig.from(prefs).isConfigured()) {
            return false;
        }
        if (attempt.id <= 0L || !isAnalysisPending(attempt)) {
            return false;
        }
        String transcriptText = PostCallIntentAnalyzer.buildTranscriptText(
                CallJsonParser.parseTranscript(attempt.transcriptJson));
        if (transcriptText.trim().isEmpty()) {
            return false;
        }
        if (!IN_FLIGHT_ATTEMPTS.add(attempt.id)) {
            return false;
        }
        if (record == null && attempt.recordId > 0L) {
            record = AppDatabase.get(appContext).callDao().loadRecordById(attempt.recordId);
        }
        long customerId = record == null ? 0L : record.customerId;
        String customerName = record == null ? "" : record.customerName;
        String phone = record == null ? "" : record.phone;
        PostCallIntentAnalyzer analyzer = new PostCallIntentAnalyzer(appContext);
        analyzeWithRetry(analyzer, transcriptText, attempt.recordId, attempt.id,
                customerId, customerName, phone, "", 0, onUpdated);
        return true;
    }

    public static boolean isAnalysisPending(CallAttemptEntity attempt) {
        if (attempt == null || !CallAttemptEntity.STATUS_CONNECTED.equals(attempt.status)) {
            return false;
        }
        boolean emptyGrade = attempt.intentGrade == null || attempt.intentGrade.trim().isEmpty();
        boolean emptySummary = attempt.summary == null || attempt.summary.trim().isEmpty();
        boolean hasTranscript = attempt.transcriptJson != null
                && !attempt.transcriptJson.trim().isEmpty()
                && !"[]".equals(attempt.transcriptJson.trim());
        return emptyGrade && emptySummary && hasTranscript;
    }

    private static void analyzeWithRetry(PostCallIntentAnalyzer analyzer, String transcriptText,
                                         long recordId, long attemptId, long customerId,
                                         String customerName, String phone, String pendingTodoNote,
                                         int retryCount, Runnable onUpdated) {
        analyzer.analyze(transcriptText, recordId, attemptId, customerId, customerName, phone, pendingTodoNote,
                new PostCallIntentAnalyzer.Callback() {
                    @Override
                    public void onResult(PostCallAnalysis analysis) {
                        if (attemptId > 0L) {
                            IN_FLIGHT_ATTEMPTS.remove(attemptId);
                        }
                        Logger.i(TAG, "post analysis done: " + analysis.intentGrade + " " + analysis.intentScore);
                        if (onUpdated != null) {
                            AppExecutors.runOnMain(onUpdated);
                        }
                    }

                    @Override
                    public void onError(Throwable error) {
                        if (retryCount < RETRY_DELAYS_MS.length) {
                            long delay = RETRY_DELAYS_MS[retryCount];
                            Logger.w(TAG, "post analysis failed, retry #" + (retryCount + 1)
                                    + " in " + delay + "ms", error);
                            RETRY_SCHEDULER.schedule(() -> analyzeWithRetry(
                                    analyzer, transcriptText, recordId, attemptId, customerId,
                                    customerName, phone, pendingTodoNote, retryCount + 1, onUpdated),
                                    delay, java.util.concurrent.TimeUnit.MILLISECONDS);
                            return;
                        }
                        if (attemptId > 0L) {
                            IN_FLIGHT_ATTEMPTS.remove(attemptId);
                        }
                        Logger.w(TAG, "post analysis failed after retries", error);
                    }
                });
    }
}
