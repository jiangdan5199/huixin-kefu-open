package com.huixin.outbound.service.call;

import com.huixin.outbound.data.db.entity.OutboundTaskEntity;

import org.junit.Assert;
import org.junit.Test;

public class TaskRetryPolicyTest {

    @Test
    public void resolvesRetryCountFromTaskPolicy() {
        OutboundTaskEntity task = new OutboundTaskEntity();
        task.retryPolicy = "不重呼";
        Assert.assertEquals(0, TaskRetryPolicy.maxRetriesFor(task, 3));

        task.retryPolicy = "未接通 1 小时后重呼 1 次";
        Assert.assertEquals(1, TaskRetryPolicy.maxRetriesFor(task, 3));
        Assert.assertEquals(3_600_000L, TaskRetryPolicy.retryDelayMs(task));

        task.retryPolicy = "未接通 2 小时后重呼 1 次";
        Assert.assertEquals(2L * 3_600_000L, TaskRetryPolicy.retryDelayMs(task));

        task.retryPolicy = "未接通次日重呼 1 次";
        Assert.assertEquals(24L * 3_600_000L, TaskRetryPolicy.retryDelayMs(task));

        task.retryPolicy = "";
        Assert.assertEquals(2, TaskRetryPolicy.maxRetriesFor(task, 2));
        Assert.assertEquals(1, TaskRetryPolicy.maxRetriesFor(null, 1));
    }

    @Test
    public void normalizesCooldownRange() {
        OutboundTaskEntity task = new OutboundTaskEntity();
        task.intervalMinSec = 30;
        task.intervalMaxSec = 10;
        int[] range = TaskRetryPolicy.cooldownRangeSec(task, 5, 15);
        Assert.assertEquals(30, range[0]);
        Assert.assertEquals(30, range[1]);

        task.intervalMinSec = 0;
        task.intervalMaxSec = 0;
        int[] fallback = TaskRetryPolicy.cooldownRangeSec(task, 25, 12);
        Assert.assertEquals(25, fallback[0]);
        Assert.assertEquals(25, fallback[1]);
    }
}
