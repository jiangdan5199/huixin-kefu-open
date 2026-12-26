package com.huixin.outbound.service.call;

import android.content.Context;

import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.data.db.entity.TaskQueueItemEntity;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.data.repository.TaskRepository;
import com.huixin.outbound.util.Logger;

/**
 * 批量任务队列结果写回与重呼退避辅助，减少 {@link OutboundCallService} 的数据落库样板代码。
 */
final class TaskQueueOutcomeHelper {

    private static final String TAG = "CallService";

    private TaskQueueOutcomeHelper() {
    }

    static boolean isEnvironmentFailure(String message) {
        if (message == null) {
            return false;
        }
        return message.contains("HFP") || message.contains("USB") || message.contains("API Key")
                || message.contains("通话进行中") || message.contains("通话档案创建失败")
                || message.contains("正在通话") || message.contains("释放上一通")
                || message.contains("鉴权") || message.contains("额度") || message.contains("欠费");
    }

    static void settleAttempt(Context context, OutboundTaskEntity task, TaskQueueItemEntity item,
                              boolean connected, int defaultMaxRetry, Runnable afterCounters) {
        if (item == null) {
            refreshCounters(context, task, afterCounters);
            return;
        }
        int maxRetry = TaskRetryPolicy.maxRetriesFor(task, defaultMaxRetry);
        item.callStatus = connected
                ? TaskQueueItemEntity.STATUS_CONNECTED : TaskQueueItemEntity.STATUS_MISSED;
        if (!connected && item.retryCount < maxRetry) {
            item.retryCount++;
            item.callStatus = TaskQueueItemEntity.STATUS_PENDING;
            item.nextRetryAt = TaskRetryPolicy.computeNextRetryAtMs(task, System.currentTimeMillis());
            item.sortOrder = item.sortOrder + 1000;
        }
        TaskRepository.get(context).updateQueueItem(item, new RepositoryCallback<Boolean>() {
            @Override
            public void onSuccess(Boolean result) {
                refreshCounters(context, task, afterCounters);
            }

            @Override
            public void onError(Throwable error) {
                Logger.w(TAG, "update queue item failed", error);
                refreshCounters(context, task, afterCounters);
            }
        });
    }

    static void skipItem(Context context, OutboundTaskEntity task, TaskQueueItemEntity item,
                         String reason, Runnable afterCounters) {
        Logger.w(TAG, "skip queue item: " + reason);
        item.callStatus = TaskQueueItemEntity.STATUS_SKIPPED;
        TaskRepository.get(context).updateQueueItem(item, new RepositoryCallback<Boolean>() {
            @Override
            public void onSuccess(Boolean result) {
                refreshCounters(context, task, afterCounters);
            }

            @Override
            public void onError(Throwable error) {
                refreshCounters(context, task, afterCounters);
            }
        });
    }

    static void refreshCounters(Context context, OutboundTaskEntity task, Runnable afterCounters) {
        if (task == null) {
            afterCounters.run();
            return;
        }
        TaskRepository.get(context).refreshCounters(task.id, new RepositoryCallback<Boolean>() {
            @Override
            public void onSuccess(Boolean result) {
                afterCounters.run();
            }

            @Override
            public void onError(Throwable error) {
                afterCounters.run();
            }
        });
    }

    static void updateTaskStatus(Context context, long taskId, String status,
                                 Runnable onSuccess, Runnable onError) {
        TaskRepository.get(context).setStatus(taskId, status, new RepositoryCallback<Boolean>() {
            @Override
            public void onSuccess(Boolean result) {
                onSuccess.run();
            }

            @Override
            public void onError(Throwable error) {
                onError.run();
            }
        });
    }
}
