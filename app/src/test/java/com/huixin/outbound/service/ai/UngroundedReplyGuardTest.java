package com.huixin.outbound.service.ai;

import org.junit.Assert;
import org.junit.Test;

public class UngroundedReplyGuardTest {

    @Test
    public void blocksInventedPricesRatesDurationsAndGuarantees() {
        Assert.assertTrue(UngroundedReplyGuard.containsUngroundedCommitment("我们的加盟费大概是3.98万元"));
        Assert.assertTrue(UngroundedReplyGuard.containsUngroundedCommitment("最低给您打8折优惠"));
        Assert.assertTrue(UngroundedReplyGuard.containsUngroundedCommitment("一般两万块左右就能启动"));
        Assert.assertTrue(UngroundedReplyGuard.containsUngroundedCommitment("我们百分百保本不亏的"));
        Assert.assertTrue(UngroundedReplyGuard.containsUngroundedCommitment("通常6个月就能回本"));
    }

    @Test
    public void allowsNeutralQuestionsAndHandoffFallback() {
        Assert.assertFalse(UngroundedReplyGuard.containsUngroundedCommitment(
                UngroundedReplyGuard.SAFE_FALLBACK));
        Assert.assertFalse(UngroundedReplyGuard.containsUngroundedCommitment(
                "今天天气确实暖和，不过话说回来，您这边预算大概怎么考虑呀？"));
        Assert.assertFalse(UngroundedReplyGuard.containsUngroundedCommitment(
                "具体细节我记下来，挂机后专员发文字给您核对，您看可以吗？"));
    }
}
