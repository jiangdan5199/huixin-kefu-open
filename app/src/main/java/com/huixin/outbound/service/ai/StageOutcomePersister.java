package com.huixin.outbound.service.ai;

import android.content.Context;

import com.huixin.outbound.data.db.entity.CallbackReminderEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.repository.CallbackRepository;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.util.Logger;

/**
 * 挂断意向结果写回：保存回拨提醒或更新客户等级，保持 {@link StageIntentOrchestrator} 专注于对话状态机。
 */
final class StageOutcomePersister {

    private static final String TAG = "StageOrchestrator";

    private StageOutcomePersister() {
    }

    static void dispatchHangupOutcome(Context appContext, AiRuntimeConfig aiConfig, String reason,
                                      long customerId, String customerName, String phone,
                                      String callbackTimeText, StageIntentOrchestrator.Callback callback) {
        if ("CALLBACK".equals(reason)) {
            recordCallbackReminder(appContext, aiConfig, customerId, customerName, phone, callbackTimeText, callback);
        } else if ("WRONG_NUMBER".equals(reason)) {
            String wrongStatus = aiConfig.instruction("wrongNumberFollowStatus", "错号/非本人");
            markCustomerGrade(appContext, customerId, "D", wrongStatus, true, wrongStatus, callback);
        } else if ("REJECT".equals(reason)) {
            String rejectStatus = aiConfig.instruction("rejectFollowStatus", "拒绝联系");
            markCustomerGrade(appContext, customerId, "D", rejectStatus, true, "客户明确拒绝/要求不再联系", callback);
        }
        if (callback != null) {
            callback.onHangupAfterSpeech(reason);
        }
    }

    static void recordCallbackReminder(Context appContext, AiRuntimeConfig aiConfig,
                                       long customerId, String customerName, String phone,
                                       String callbackTimeText, StageIntentOrchestrator.Callback callback) {
        if (!CallbackTimeParser.hasExplicitTime(callbackTimeText)) {
            Logger.i(TAG, "skip unconfirmed callback reminder: empty or vague time=" + callbackTimeText);
            return;
        }
        long remindAt = CallbackTimeParser.parse(callbackTimeText, System.currentTimeMillis());
        String reasonText = CallbackTimeParser.describe(callbackTimeText);
        CallbackReminderEntity reminder = new CallbackReminderEntity();
        reminder.customerId = customerId;
        reminder.customerName = customerName;
        reminder.phone = phone == null ? "" : phone;
        reminder.remindAt = remindAt;
        reminder.reason = aiConfig.instruction("callbackReasonPrefix", "通话中约定回拨（")
                + reasonText
                + aiConfig.instruction("callbackReasonSuffix", "）");
        reminder.isDone = false;
        CallbackRepository.get(appContext).insert(reminder, new RepositoryCallback<Long>() {
            @Override
            public void onSuccess(Long result) {
                if (callback != null) {
                    callback.onCallbackReminderCreated(remindAt, reasonText);
                }
            }

            @Override
            public void onError(Throwable error) {
                Logger.w(TAG, "insert callback reminder failed", error);
            }
        });
    }

    static void markCustomerGrade(Context appContext, AiRuntimeConfig aiConfig,
                                  long customerId, String grade,
                                  StageIntentOrchestrator.Callback callback) {
        String followStatus = aiConfig.instruction("rejectFollowStatus", "拒绝联系");
        markCustomerGrade(appContext, customerId, grade, followStatus, true, followStatus, callback);
    }

    static void markCustomerGrade(Context appContext, long customerId, String grade,
                                  String followStatus, boolean doNotCall, String dncReason,
                                  StageIntentOrchestrator.Callback callback) {
        CustomerRepository.get(appContext).updateIntentGradeAndDnc(customerId, grade, followStatus,
                doNotCall, dncReason,
                new RepositoryCallback<Boolean>() {
                    @Override
                    public void onSuccess(Boolean result) {
                        if (callback != null) {
                            callback.onMarkCustomerGrade(grade);
                        }
                    }

                    @Override
                    public void onError(Throwable error) {
                        Logger.w(TAG, "mark customer grade failed", error);
                    }
                });
    }
}
