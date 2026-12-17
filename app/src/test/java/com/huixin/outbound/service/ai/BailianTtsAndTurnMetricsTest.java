package com.huixin.outbound.service.ai;

import org.junit.Assert;
import org.junit.Test;

public class BailianTtsAndTurnMetricsTest {

    @Test
    public void cancelRoundKeepsIdleStateAndDoesNotThrowWhenNoRoundActive() {
        BailianTtsClient client = new BailianTtsClient(null, BailianAsrClient.defaultHttpClient(), null);
        Assert.assertFalse(client.isRoundActive());
        client.setRoundProsody(3.5f, 0.2f, "放慢语速");
        client.cancelRound();
        Assert.assertFalse(client.isRoundActive());
        client.close();
    }

    @Test
    public void turnMetricsRecordsOncePerCustomerIpuEnd() throws Exception {
        TurnMetrics.reset();
        Assert.assertEquals(-1L, TurnMetrics.lastGapMs());
        TurnMetrics.onCustomerIpuStart();
        TurnMetrics.onCustomerIpuEnd();
        Thread.sleep(10L);
        TurnMetrics.onAiFirstAudible();
        long recorded = TurnMetrics.lastGapMs();
        Assert.assertTrue("expected non-negative gap >= 5ms, got " + recorded, recorded >= 5L);

        // 同一轮后续首帧重复回调不应覆盖或重算
        TurnMetrics.onAiFirstAudible();
        Assert.assertEquals(recorded, TurnMetrics.lastGapMs());
    }
}
