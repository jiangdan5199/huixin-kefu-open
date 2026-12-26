package com.huixin.outbound.service.ai;

import com.huixin.outbound.service.ai.dto.IntentClassification;
import com.huixin.outbound.util.Logger;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class IntentRoutingHelperTest {

    @Before
    public void setUp() {
        Logger.setEnabled(false);
    }

    @After
    public void tearDown() {
        Logger.setEnabled(true);
    }

    @Test
    public void parseClassificationExtractsAdvanceStage() {
        String raw = "```json\n"
                + "{\"matched\": false, \"intentId\": null, \"actionType\": \"NONE\", "
                + "\"extractedCallbackTime\": null, \"confidence\": 0.12, \"advanceStage\": true}\n"
                + "```";
        IntentClassification parsed = IntentRoutingHelper.parseClassification(raw);
        assertNotNull(parsed);
        assertFalse(parsed.matched);
        assertTrue(parsed.advanceStage);
        assertFalse(IntentRoutingHelper.shouldIntercept(parsed));
    }

    @Test
    public void hangupRequiresHighConfidence() {
        IntentClassification ambiguousReject = new IntentClassification();
        ambiguousReject.matched = true;
        ambiguousReject.actionType = "REJECT_HANGUP";
        ambiguousReject.confidence = 0.65d;
        assertFalse(IntentRoutingHelper.shouldIntercept(ambiguousReject));

        IntentClassification zeroConfHangup = new IntentClassification();
        zeroConfHangup.matched = true;
        zeroConfHangup.actionType = "END_CALL";
        zeroConfHangup.confidence = 0.0d;
        assertFalse(IntentRoutingHelper.shouldIntercept(zeroConfHangup));

        IntentClassification firmReject = new IntentClassification();
        firmReject.matched = true;
        firmReject.actionType = "REJECT_HANGUP";
        firmReject.confidence = 0.85d;
        assertTrue(IntentRoutingHelper.shouldIntercept(firmReject));
    }

    @Test
    public void jumpStageUsesStandardThreshold() {
        IntentClassification jump = new IntentClassification();
        jump.matched = true;
        jump.actionType = "JUMP_STAGE";
        jump.confidence = 0.62d;
        assertTrue(IntentRoutingHelper.shouldIntercept(jump));

        jump.confidence = 0.45d;
        assertFalse(IntentRoutingHelper.shouldIntercept(jump));
    }

    @Test
    public void parsesSmallTalkUtteranceAndBlocksAdvanceStage() {
        String raw = "{\"matched\": false, \"intentId\": null, \"actionType\": \"NONE\", "
                + "\"confidence\": 0.91, \"utteranceType\": \"SMALL_TALK\", \"advanceStage\": true}";
        IntentClassification parsed = IntentRoutingHelper.parseClassification(raw);
        assertNotNull(parsed);
        assertTrue(parsed.isSmallTalk());
        assertFalse(parsed.isFiller());
        assertFalse(IntentRoutingHelper.shouldAdvanceStage(parsed));

        String onTopicRaw = "{\"matched\": false, \"intentId\": null, \"actionType\": \"NONE\", "
                + "\"confidence\": 0.88, \"utteranceType\": \"ON_TOPIC\", \"advanceStage\": true}";
        IntentClassification onTopic = IntentRoutingHelper.parseClassification(onTopicRaw);
        assertNotNull(onTopic);
        assertTrue(IntentRoutingHelper.shouldAdvanceStage(onTopic));
    }

    @Test
    public void closingFarewellDetectsExplicitGoodbyesAndRespectsQuestions() {
        assertTrue(IntentRoutingHelper.isClosingFarewell(
                "好的王先生，挂机后我加您微信把资料发您，祝您工作顺利，再见！", false));
        assertTrue(IntentRoutingHelper.isClosingFarewell("好的，先挂了，拜拜！", false));
        assertTrue(IntentRoutingHelper.isClosingFarewell("好的，祝您生活愉快，不打扰您了！", false));
        assertTrue(IntentRoutingHelper.isClosingFarewell(
                "挂机后我加您微信把试用链接发过去，有问题随时联系。", true));

        assertTrue(IntentRoutingHelper.isClosingFarewell(
                "好嘞，那就不打扰您了，感谢您的配合，祝您生活愉快！", false));
        assertTrue(IntentRoutingHelper.isClosingFarewell(
                "好嘞，那我记下了。您先忙，后续有需要我再跟您联系。", false));
        assertTrue(IntentRoutingHelper.isClosingFarewell("好，那微信上见，您先忙。", true));
        assertTrue(IntentRoutingHelper.isClosingFarewell("先这样，微信上见！", false));
        assertFalse(IntentRoutingHelper.isClosingFarewell("您先忙，晚点联系方便吗？", true));
        assertFalse(IntentRoutingHelper.isClosingFarewell(
                "您微信号就是您这个手机号吧？我这就加您，备注写周晴，您通过一下就行。", true));

        assertFalse(IntentRoutingHelper.isClosingFarewell(
                "挂机后我加您微信把试用链接发过去，您看方便吗？", true));
        assertFalse(IntentRoutingHelper.isClosingFarewell("您看这个方案怎么样。", true));
        assertFalse(IntentRoutingHelper.isClosingFarewell("理解。", true));
        assertFalse(IntentRoutingHelper.isClosingFarewell("好的。", true));
        assertFalse(IntentRoutingHelper.isClosingFarewell("理解您的意思，我记下了。", true));
        assertFalse(IntentRoutingHelper.isClosingFarewell("没问题，我们支持7天试用。", false));
        assertFalse(IntentRoutingHelper.isClosingFarewell("", true));
        assertFalse(IntentRoutingHelper.isClosingFarewell(null, true));
    }

    @Test
    public void evaluateStageTransitionClosesLastStageWithoutCuttingOffQuestions() {
        assertEquals(IntentRoutingHelper.StageTransitionAction.CLOSE_CALL,
                IntentRoutingHelper.evaluateStageTransition(
                        true, "", true, true, 1, 3, "好的，挂机后我把资料发您微信，再见！"));
        assertEquals(IntentRoutingHelper.StageTransitionAction.STAY,
                IntentRoutingHelper.evaluateStageTransition(
                        true, "", true, true, 1, 3, "理解。"));
        assertEquals(IntentRoutingHelper.StageTransitionAction.STAY,
                IntentRoutingHelper.evaluateStageTransition(
                        true, "预约时间", true, true, 1, 3, "理解您的顾虑。"));
        assertEquals(IntentRoutingHelper.StageTransitionAction.STAY,
                IntentRoutingHelper.evaluateStageTransition(
                        true, "", true, true, 1, 3, "请问您现在方便加微信吗？"));
        assertEquals(IntentRoutingHelper.StageTransitionAction.STAY,
                IntentRoutingHelper.evaluateStageTransition(
                        true, "", true, false, 1, 3, "好的，我先为您介绍一下。"));
        assertEquals(IntentRoutingHelper.StageTransitionAction.CLOSE_CALL,
                IntentRoutingHelper.evaluateStageTransition(
                        true, "预约时间", true, false, 1, 3, "收到，周三下午三点按时联系您，祝您工作顺利！"));
        assertEquals(IntentRoutingHelper.StageTransitionAction.STAY,
                IntentRoutingHelper.evaluateStageTransition(
                        true, "预约时间", true, true, 0, 3, "接下来和您确认回访时间，再见。"));

        assertEquals(IntentRoutingHelper.StageTransitionAction.ADVANCE_NEXT,
                IntentRoutingHelper.evaluateStageTransition(
                        false, "城市", false, true, 1, 3, "明白。"));
        assertEquals(IntentRoutingHelper.StageTransitionAction.ADVANCE_NEXT,
                IntentRoutingHelper.evaluateStageTransition(
                        false, "城市", false, false, 3, 3, "明白。"));
        assertEquals(IntentRoutingHelper.StageTransitionAction.STAY,
                IntentRoutingHelper.evaluateStageTransition(
                        false, "城市", false, false, 1, 3, "明白。"));
    }

    @Test
    public void malformedJsonReturnsNullSafely() {
        assertNull(IntentRoutingHelper.parseClassification("{bad json"));
        assertNull(IntentRoutingHelper.parseClassification("no braces here"));
        assertEquals("a\\\"b", IntentRoutingHelper.escape("a\"b"));
    }

    @Test
    public void whQuestionClauseWithoutQuestionMarkBlocksPrematureHangup() {
        assertTrue(IntentRoutingHelper.endsWithQuestion("那您什么时候方便接，我就按您说的时间打。"));
        assertTrue(IntentRoutingHelper.endsWithQuestion("那您哪天方便，我到时联系您。"));
        assertFalse(IntentRoutingHelper.isClosingFarewell("那您什么时候方便接，我就按您说的时间打。", true));
        assertTrue(IntentRoutingHelper.isClosingFarewell("好的，您先忙。", false));
        assertFalse(IntentRoutingHelper.isClosingFarewell("好的，您先忙，您什么时候方便再联系。", false));
    }
}
