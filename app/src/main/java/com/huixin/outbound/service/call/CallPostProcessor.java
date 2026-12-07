package com.huixin.outbound.service.call;

import android.content.Context;

import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.service.ai.BailianDuplexVoiceEngine;
import com.huixin.outbound.service.ai.PostCallIntentAnalyzer;
import com.huixin.outbound.service.ai.dto.PostCallAnalysis;
import com.huixin.outbound.util.Logger;

/**
 * 通话结束后的归档收尾：刷新客户最近联系时间并触发意向摘要分析。
 */
final class CallPostProcessor {

    private static final String TAG = "CallSession";

    private CallPostProcessor() {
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
        analyzer.analyze(transcriptText, recordId, attemptId, customerId, customerName, phone,
                new PostCallIntentAnalyzer.Callback() {
                    @Override
                    public void onResult(PostCallAnalysis analysis) {
                        Logger.i(TAG, "post analysis done: " + analysis.intentGrade + " " + analysis.intentScore);
                    }

                    @Override
                    public void onError(Throwable error) {
                        Logger.w(TAG, "post analysis failed", error);
                    }
                });
    }
}
