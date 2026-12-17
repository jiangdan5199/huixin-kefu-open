package com.huixin.outbound.service.ai;

import org.junit.Assert;
import org.junit.Test;

public class TurnCoalescerTest {

    @Test
    public void hesitationAndShortFragmentsCoalesceBeforeDispatch() {
        TurnCoalescer coalescer = new TurnCoalescer();

        long firstDelay = coalescer.appendFinal("嗯，呃", 1200L, 1700L);
        Assert.assertEquals(TurnCoalescer.HESITATION_DELAY_MS, firstDelay);
        Assert.assertTrue(coalescer.hasPending());

        long mergedDelay = coalescer.appendFinal("方便，我姓李。", 1900L, 2800L);
        Assert.assertTrue(mergedDelay <= TurnCoalescer.SHORT_HOLD_DELAY_MS);

        TurnCoalescer.CoalescedTurn dispatched = coalescer.consumePendingForDispatch();
        Assert.assertNotNull(dispatched);
        Assert.assertEquals("嗯，呃，方便，我姓李。", dispatched.text);
        Assert.assertEquals(1200L, dispatched.beginMs);
        Assert.assertEquals(2800L, dispatched.endMs);
        Assert.assertFalse(coalescer.hasPending());
    }

    @Test
    public void explicitGoodbyeUsesFastWindowWhilePartialExtendsHold() {
        Assert.assertEquals(TurnCoalescer.FAST_GOODBYE_DELAY_MS,
                TurnCoalescer.computeHoldDelayMs("别打了，再见", false));
        Assert.assertEquals(TurnCoalescer.PARTIAL_EXTEND_DELAY_MS,
                TurnCoalescer.computeHoldDelayMs("嗯，我用着还行", true));
        Assert.assertEquals(TurnCoalescer.COMPLETE_HOLD_DELAY_MS,
                TurnCoalescer.computeHoldDelayMs("我目前在杭州开店，想看下测算表。", false));
    }

    @Test
    public void reclaimUnplayedDispatchedSupportsThinkingYieldAndStopsOnceSpoken() {
        TurnCoalescer coalescer = new TurnCoalescer();
        Assert.assertFalse(coalescer.hasReclaimableDispatched());
        coalescer.appendFinal("10元。", 12480L, 12900L);
        coalescer.consumePendingForDispatch();
        Assert.assertTrue(coalescer.hasReclaimableDispatched());

        // AI 尚未发出声音前客户继续说话，允许静默收回并与后续内容合并
        Assert.assertTrue(coalescer.reclaimDispatchedForContinuation());
        Assert.assertFalse(coalescer.hasReclaimableDispatched());
        Assert.assertTrue(coalescer.hasPending());
        coalescer.appendFinal("嗯，呃，方便。", 14600L, 15200L);

        TurnCoalescer.CoalescedTurn merged = coalescer.consumePendingForDispatch();
        Assert.assertNotNull(merged);
        Assert.assertEquals("10元。嗯，呃，方便。", merged.text);

        // AI 已播放有声语音后清空可收回草稿，不能回滚历史
        coalescer.clearReclaimableDispatched();
        Assert.assertFalse(coalescer.hasReclaimableDispatched());
        Assert.assertFalse(coalescer.reclaimDispatchedForContinuation());
    }
}
