package com.huixin.outbound.ui.tasks;

import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.db.entity.TaskQueueItemEntity;

import org.junit.Assert;
import org.junit.Test;

/** 校验任务详情队列成员的状态文案与录音入口显示条件。 */
public class TaskMemberStatusTest {

    @Test
    public void statusLabelMatchesQueueSheetVocabulary() {
        Assert.assertEquals("待拨打", TaskMemberAdapter.statusLabel(TaskQueueItemEntity.STATUS_PENDING));
        Assert.assertEquals("拨号中", TaskMemberAdapter.statusLabel(TaskQueueItemEntity.STATUS_DIALING));
        Assert.assertEquals("已接通", TaskMemberAdapter.statusLabel(TaskQueueItemEntity.STATUS_CONNECTED));
        Assert.assertEquals("未接通", TaskMemberAdapter.statusLabel(TaskQueueItemEntity.STATUS_MISSED));
        Assert.assertEquals("已跳过", TaskMemberAdapter.statusLabel(TaskQueueItemEntity.STATUS_SKIPPED));
        Assert.assertEquals("待拨打", TaskMemberAdapter.statusLabel(null));
    }

    @Test
    public void skippedAndMissedItemsAreAttemptedButNotConnected() {
        TaskQueueItemEntity skipped = new TaskQueueItemEntity();
        skipped.callStatus = TaskQueueItemEntity.STATUS_SKIPPED;
        TaskMemberAdapter.Row skippedRow = new TaskMemberAdapter.Row(skipped, new CustomerEntity());
        Assert.assertTrue(skippedRow.attempted());
        Assert.assertFalse(skippedRow.connected());

        TaskQueueItemEntity missed = new TaskQueueItemEntity();
        missed.callStatus = TaskQueueItemEntity.STATUS_MISSED;
        TaskMemberAdapter.Row missedRow = new TaskMemberAdapter.Row(missed, new CustomerEntity());
        Assert.assertTrue(missedRow.attempted());
        Assert.assertFalse(missedRow.connected());

        TaskQueueItemEntity pending = new TaskQueueItemEntity();
        pending.callStatus = TaskQueueItemEntity.STATUS_PENDING;
        TaskMemberAdapter.Row pendingRow = new TaskMemberAdapter.Row(pending, new CustomerEntity());
        Assert.assertFalse(pendingRow.attempted());
        Assert.assertFalse(pendingRow.connected());

        TaskQueueItemEntity connected = new TaskQueueItemEntity();
        connected.callStatus = TaskQueueItemEntity.STATUS_CONNECTED;
        TaskMemberAdapter.Row connectedRow = new TaskMemberAdapter.Row(connected, new CustomerEntity());
        Assert.assertTrue(connectedRow.attempted());
        Assert.assertTrue(connectedRow.connected());
    }
}
