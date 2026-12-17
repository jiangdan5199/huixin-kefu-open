package com.huixin.outbound.service.call;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;

import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.service.ai.BailianDuplexVoiceEngine;
import com.huixin.outbound.service.ai.PostCallIntentAnalyzer;
import com.huixin.outbound.service.ai.dto.PostCallAnalysis;
import com.huixin.outbound.util.Logger;

import java.util.List;

/**
 * 通话结束后的归档收尾：刷新客户最近联系时间并触发意向摘要分析。
 */
final class CallPostProcessor {

    private static final String TAG = "CallSession";

    private CallPostProcessor() {
    }

    static void finishCall(Context appContext, SecurePrefsManager prefs, BailianDuplexVoiceEngine engineForAnalysis,
                           long recordId, long attemptId, long customerId, String customerName, String phone,
                           boolean wasConnected, int durationSec, String recordingPath, String missReason,
                           List<TranscriptLine> lines) {
        String transcriptJson = PostCallIntentAnalyzer.buildTranscriptJson(lines);
        String transcriptText = PostCallIntentAnalyzer.buildTranscriptText(lines);
        if (attemptId > 0L) {
            CallRepository.get(appContext).finishAttempt(recordId, attemptId, wasConnected, durationSec,
                    recordingPath, missReason == null ? "" : missReason, transcriptJson,
                    new RepositoryCallback<Boolean>() {
                        @Override
                        public void onSuccess(Boolean result) {
                            runPostAnalysis(appContext, prefs, engineForAnalysis,
                                    recordId, attemptId, customerId, customerName,
                                    phone, transcriptText, wasConnected);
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
                                String phone, String transcriptText, boolean connected) {
        if (!prefs.isAutoGenerateSummaryEnabled()) {
            Logger.i(TAG, "auto summary disabled by user");
            return;
        }
        if (!connected || transcriptText.trim().isEmpty()) {
            Logger.i(TAG, "skip post analysis: connected=" + connected);
            return;
        }
        if (engine == null) {
            return;
        }
        PostCallIntentAnalyzer analyzer = new PostCallIntentAnalyzer(appContext, engine);
        analyzeWithRetry(analyzer, transcriptText, recordId, attemptId, customerId, customerName, phone, 0);
    }

    private static void analyzeWithRetry(PostCallIntentAnalyzer analyzer, String transcriptText,
                                         long recordId, long attemptId, long customerId,
                                         String customerName, String phone, int retryCount) {
        analyzer.analyze(transcriptText, recordId, attemptId, customerId, customerName, phone,
                new PostCallIntentAnalyzer.Callback() {
                    @Override
                    public void onResult(PostCallAnalysis analysis) {
                        Logger.i(TAG, "post analysis done: " + analysis.intentGrade + " " + analysis.intentScore);
                    }

                    @Override
                    public void onError(Throwable error) {
                        if (retryCount < 1) {
                            Logger.w(TAG, "post analysis failed, retry once in 2500ms", error);
                            new Handler(Looper.getMainLooper()).postDelayed(
                                    () -> analyzeWithRetry(analyzer, transcriptText, recordId,
                                            attemptId, customerId, customerName, phone, retryCount + 1),
                                    2500L);
                            return;
                        }
                        Logger.w(TAG, "post analysis failed after retry", error);
                    }
                });
    }
}
