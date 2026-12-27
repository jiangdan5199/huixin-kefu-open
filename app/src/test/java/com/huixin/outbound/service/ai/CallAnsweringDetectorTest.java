package com.huixin.outbound.service.ai;

import org.junit.Assert;
import org.junit.Test;

/** 校验运营商无效/忙线提示、语音信箱及电话助手代接的识别与防误杀边界。 */
public class CallAnsweringDetectorTest {

    @Test
    public void detectsCarrierInvalidNumbersAndUnreachableIvr() {
        CallAnsweringDetector.Detection emptyNum = CallAnsweringDetector.detectInitial(
                "对不起，您拨打的号码是空号，请核对后再拨", 0, 2000L, false);
        Assert.assertEquals(CallAnsweringDetector.Kind.CARRIER_INVALID_NUMBER, emptyNum.kind);
        Assert.assertTrue(emptyNum.isNonHumanTermination());

        CallAnsweringDetector.Detection suspended = CallAnsweringDetector.detectInitial(
                "您拨打的用户已停机，请勿再次拨打", 0, 3000L, true);
        Assert.assertEquals(CallAnsweringDetector.Kind.CARRIER_INVALID_NUMBER, suspended.kind);

        CallAnsweringDetector.Detection busy = CallAnsweringDetector.detectInitial(
                "您拨打的电话正在通话中，请稍后再拨", 0, 1500L, false);
        Assert.assertEquals(CallAnsweringDetector.Kind.CARRIER_BUSY_OR_UNREACHABLE, busy.kind);
        Assert.assertTrue(busy.isCarrierOrVoicemail());

        CallAnsweringDetector.Detection rejected = CallAnsweringDetector.detectInitial(
                "对不起，您拨打的用户已拒接", 0, 2500L, true);
        Assert.assertEquals(CallAnsweringDetector.Kind.CARRIER_BUSY_OR_UNREACHABLE, rejected.kind);

        CallAnsweringDetector.Detection poweredOff = CallAnsweringDetector.detectInitial(
                "您拨打的电话已关机，请稍后再拨", 0, 4000L, false);
        Assert.assertEquals(CallAnsweringDetector.Kind.CARRIER_BUSY_OR_UNREACHABLE, poweredOff.kind);
    }

    @Test
    public void detectsVoicemailPromptsEvenOnPartial() {
        CallAnsweringDetector.Detection vm1 = CallAnsweringDetector.detectInitial(
                "您好，我现在不方便接听电话，请在滴声后留言", 0, 2200L, false);
        Assert.assertEquals(CallAnsweringDetector.Kind.VOICEMAIL, vm1.kind);
        Assert.assertTrue(vm1.isCarrierOrVoicemail());

        CallAnsweringDetector.Detection vm2 = CallAnsweringDetector.detectInitial(
                "您拨打的电话已转入语音信箱", 0, 1200L, true);
        Assert.assertEquals(CallAnsweringDetector.Kind.VOICEMAIL, vm2.kind);
    }

    @Test
    public void detectsPhoneAssistantPickupAndEndVsHumanTakeover() {
        Assert.assertTrue(CallAnsweringDetector.looksLikeAssistantPartial(
                "您好，我是主人的小布通话助手", 0, 1200L));

        CallAnsweringDetector.Detection pickup = CallAnsweringDetector.detectInitial(
                "您好，这里是机主的通话助手，请问找哪位，我可以帮您转告", 0, 2600L, true);
        Assert.assertEquals(CallAnsweringDetector.Kind.PHONE_ASSISTANT_PICKUP, pickup.kind);
        Assert.assertFalse(pickup.isNonHumanTermination());

        // 助手回复“已记录/拒接”判定为代接结束
        CallAnsweringDetector.Detection end = CallAnsweringDetector.detectFollowUpInAssistantMode(
                "好的，已为您记录并转告机主，再见");
        Assert.assertEquals(CallAnsweringDetector.Kind.PHONE_ASSISTANT_END, end.kind);

        CallAnsweringDetector.Detection rejectEnd = CallAnsweringDetector.detectFollowUpInAssistantMode(
                "主人说现在在开会不方便接听，已帮您挂断");
        Assert.assertEquals(CallAnsweringDetector.Kind.PHONE_ASSISTANT_END, rejectEnd.kind);

        // 机主中途手动接起，回复 HUMAN，无缝切回真人对话
        CallAnsweringDetector.Detection humanTakeover = CallAnsweringDetector.detectFollowUpInAssistantMode(
                "喂你好，刚才助手在听，你说什么事？");
        Assert.assertEquals(CallAnsweringDetector.Kind.HUMAN, humanTakeover.kind);
    }

    @Test
    public void neverMisclassifiesNormalHumanConversationAfterFirstTurn() {
        CallAnsweringDetector.Detection normalFirst = CallAnsweringDetector.detectInitial(
                "我目前不需要，别打过来了", 0, 3000L, true);
        Assert.assertEquals(CallAnsweringDetector.Kind.HUMAN, normalFirst.kind);

        // 已进入真人对话轮次后，即使客户提到相关字眼也不再触发运营商/信箱拦截
        CallAnsweringDetector.Detection midCall = CallAnsweringDetector.detectInitial(
                "我刚才语音信箱好像也有人给我留言，现在正在通话中刚挂掉", 2, 35_000L, true);
        Assert.assertEquals(CallAnsweringDetector.Kind.HUMAN, midCall.kind);
    }

    @Test
    public void distinguishesEnterpriseRbtFromConversationalPleaseWait() {
        CallAnsweringDetector.Detection politeWait = CallAnsweringDetector.detectInitial(
                "请稍候", 0, 2000L, true);
        Assert.assertEquals(CallAnsweringDetector.Kind.HUMAN, politeWait.kind);

        CallAnsweringDetector.Detection moment = CallAnsweringDetector.detectInitial(
                "稍等片刻，我拿一下本子", 0, 2500L, true);
        Assert.assertEquals(CallAnsweringDetector.Kind.HUMAN, moment.kind);

        CallAnsweringDetector.Detection telecomRbt = CallAnsweringDetector.detectInitial(
                "正在为您转接，请稍候", 0, 2000L, true);
        Assert.assertEquals(CallAnsweringDetector.Kind.CARRIER_RBT_WAIT, telecomRbt.kind);
    }
}
