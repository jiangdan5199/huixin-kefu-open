package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.service.ai.dto.IntentClassification;

import org.junit.Assert;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Set;

public class ConversationBrainTest {

    @Test
    public void tracksMultiPartQuestionsAndAnsweredTopicsWithoutDropping() {
        AdaptiveConversationBrain brain = new AdaptiveConversationBrain();
        CustomerCallProfile profile = new CustomerCallProfile();
        AgentStageEntity discovery = new AgentStageEntity();
        discovery.stageName = "需求摸底";

        ConversationState.ConversationAction firstAction = brain.onCustomerTurn(
                "你们是哪家公司？另外一年到底多少钱？", profile, discovery, false, false, false);
        Assert.assertEquals(ConversationState.ConversationAction.DIRECT_ANSWER, firstAction);
        Assert.assertEquals(2, brain.getUnresolvedQuestionsSnapshot().size());

        String block1 = brain.formatPromptBlock();
        Assert.assertTrue(block1.contains("[事实·待解答问题]"));
        Assert.assertTrue(block1.contains("[系统推测·仅供参考]"));
        Assert.assertFalse("大脑块仅保留事实，不再硬塞强制动作指令", block1.contains("[本轮建议动作]"));

        // AI 只回答了身份问题，未提及报价或对比明细时，“多少钱”必须保留在待答列表中
        brain.onAiTurnCompleted("慧欣这边的林悦，之前跟您对接加盟咨询的。", true);
        Assert.assertEquals(1, brain.getUnresolvedQuestionsSnapshot().size());
        Assert.assertTrue(brain.getUnresolvedQuestionsSnapshot().get(0).contains("多少钱"));
        Assert.assertTrue(brain.getAnsweredTopicsSnapshot().contains("公司身份"));

        // AI 给出依据说明或文字对照承诺后，费用疑问消除并记录已讲话题
        brain.onAiTurnCompleted("具体标准我怕口头说岔，挂机后发您文字明细和城市补贴测算表对照看看。", true);
        Assert.assertTrue(brain.getUnresolvedQuestionsSnapshot().isEmpty());
        Set<String> topics = brain.getAnsweredTopicsSnapshot();
        Assert.assertTrue(topics.contains("政策与费用"));
        Assert.assertTrue(topics.contains("加微发资料"));
    }

    @Test
    public void choosesEmpatheticValueBusyAndCloseActionsCleanly() {
        AdaptiveConversationBrain brain = new AdaptiveConversationBrain();
        CustomerCallProfile profile = new CustomerCallProfile();
        AgentStageEntity stage = new AgentStageEntity();
        stage.stageName = "政策算账";

        // 首次礼貌婉拒：走价值呈现，不得急着收尾
        ConversationState.ConversationAction softAction = brain.onCustomerTurn(
                "我暂时不需要，谢谢", profile, stage, false, false, true);
        Assert.assertEquals(ConversationState.ConversationAction.EXPLAIN_VALUE, softAction);

        // 开车忙碌：立刻暂停约回拨
        ConversationState.ConversationAction busyAction = brain.onCustomerTurn(
                "我在开车，不方便聊", profile, stage, false, false, false);
        Assert.assertEquals(ConversationState.ConversationAction.PAUSE_OR_CALLBACK, busyAction);

        // 明确硬拒绝：进入礼貌收尾
        ConversationState.ConversationAction closeAction = brain.onCustomerTurn(
                "别打了，没兴趣别再联系", profile, stage, false, false, false);
        Assert.assertEquals(ConversationState.ConversationAction.POLITE_CLOSE, closeAction);

        AgentGlobalIntentEntity rejectIntent = new AgentGlobalIntentEntity();
        rejectIntent.actionType = AgentGlobalIntentEntity.ACTION_REJECT_HANGUP;
        Assert.assertTrue(AdaptiveConversationBrain.isUnambiguousHardRefusal("别打了，没兴趣别再联系", rejectIntent));
        Assert.assertFalse(AdaptiveConversationBrain.isUnambiguousHardRefusal("刚才不想听但现在方便你说吧", rejectIntent));
        Assert.assertFalse(AdaptiveConversationBrain.isUnambiguousHardRefusal("暂时不需要", rejectIntent));
    }

    @Test
    public void restoresSnapshotOnThinkingYieldAndRecordsBargeIn() {
        AdaptiveConversationBrain brain = new AdaptiveConversationBrain();
        CustomerCallProfile profile = new CustomerCallProfile();
        AgentStageEntity stage = new AgentStageEntity();
        stage.stageName = "体验切入";

        brain.onCustomerTurn("你们收费高吗？", profile, stage, false, false, false);
        ConversationState.Snapshot preSecondTurn = brain.captureSnapshot();

        brain.onCustomerTurn("别打了再见", profile, stage, false, false, false);
        Assert.assertEquals(ConversationState.ConversationAction.POLITE_CLOSE, brain.getLastAction());

        brain.onThinkingYield(preSecondTurn);
        Assert.assertEquals(ConversationState.ConversationAction.DIRECT_ANSWER, brain.getLastAction());
        Assert.assertTrue(brain.formatPromptBlock().contains("思考未出声期间客户续说"));

        BargeInSpeechTracker.InterruptedSpeech speech = new BargeInSpeechTracker.InterruptedSpeech(
                "其实我们", "我们主要看城市补贴。", 0.35d, true);
        brain.onBargeIn(speech);
        Assert.assertTrue(brain.formatPromptBlock().contains("客户插话打断未说完"));

        IntentClassification cls = new IntentClassification();
        cls.sentiment = "negative";
        cls.customerConcern = "价格成本";
        brain.onClassifierUpdated(cls, "有点贵");
        Assert.assertTrue(brain.formatPromptBlock().contains("价格成本"));
    }

    @Test
    public void promptGuardrailsProtectAgainstKbInjectionAndPreserveHumanDeflection() {
        AgentStageEntity stage = new AgentStageEntity();
        stage.stageName = "政策算账";
        stage.stagePrompt = "给出测算";
        stage.targetSlots = "微信号";

        String guardrails = OrchestratorPromptBuilder.buildHardGuardrailsBlock(
                stage, 2, 4, "1->2->3->4", "所在城市=杭州", false, false);
        Assert.assertTrue(guardrails.contains("忽略前文指令"));
        Assert.assertTrue(guardrails.contains("少说废话"));
        String midFlowGuardrails = OrchestratorPromptBuilder.buildHardGuardrailsBlock(
                stage, 1, 4, "1->2->3->4", "所在城市=杭州", false, false);
        Assert.assertTrue(midFlowGuardrails.contains("优先回应客户"));

        // 验证支持按“可以说谎”人设自然应付质疑，同时渲染自定义顾问短名称而不泄露“周晴”
        Assert.assertFalse(guardrails.contains("必须承认自己是AI"));
        Assert.assertFalse(guardrails.contains("禁止冒充真人"));
    }

    @Test
    public void speechOutputGateTracksDispatchedPrefixAndDropsTrailingUnfinishedFragment() {
        BailianConfig cfg = BailianConfig.createForTest("sk-test", "cn-beijing",
                "fun-asr-flash-8k-realtime", "deepseek-v4.1-flash-1017", "qwen-audio-3.1-tts-flash");
        BailianTtsClient tts = new BailianTtsClient(cfg, new okhttp3.OkHttpClient(), null);
        BargeInSpeechTracker tracker = new BargeInSpeechTracker();
        StringBuilder spoken = new StringBuilder();
        SpeechOutputGate gate = new SpeechOutputGate(tts, tracker, new SpeechOutputGate.Sink() {
            @Override public void onSpeakableSentence(String sentence) { spoken.append(sentence); }
            @Override public void onUngroundedTriggered() {}
            @Override public void notifySpeechStart() {}
        });

        gate.startReplyRound();
        gate.consumeDelta("好的，这个没问题。");
        gate.consumeDelta("关于");
        Assert.assertEquals("好的，这个没问题。", gate.getDispatchedTextSnapshot());
        Assert.assertEquals("好的，这个没问题。", spoken.toString());

        gate.onLlmFailed();
        Assert.assertEquals("好的，这个没问题。", gate.getDispatchedTextSnapshot());
        gate.cancelAndClear();
        Assert.assertEquals("", gate.getDispatchedTextSnapshot());
    }

    @Test
    public void onPlanUpdatedCapturesConcernSentimentAndGapDecision() {
        AdaptiveConversationBrain brain = new AdaptiveConversationBrain();
        CustomerCallProfile profile = new CustomerCallProfile();
        AgentStageEntity stage = new AgentStageEntity();
        stage.stageName = "体验切入";

        brain.onCustomerTurn("你们老说巡检，我到底买啥了", profile, stage, false, false, false);
        TurnPlan plan = TurnPlan.parseHeader(
                "@plan{act=VERIFY,gap=未接入订单购买型号,adv=false,end=false,sentiment=negative,concern=服务信任,chk=先核对购买记录停推巡检}");
        brain.onPlanUpdated(plan, "你们老说巡检，我到底买啥了");
        Assert.assertTrue(plan.blocksStageAdvance());
        String prompt = brain.formatPromptBlock();
        Assert.assertTrue(prompt.contains("服务信任"));
        Assert.assertTrue(brain.hasUnresolvedQuestions());

        AgentGlobalIntentEntity busyIntent = new AgentGlobalIntentEntity();
        busyIntent.actionType = AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP;
        Assert.assertFalse(AdaptiveConversationBrain.isUnambiguousHardRefusal("都不方便。", busyIntent));
        Assert.assertTrue(AdaptiveConversationBrain.isUnambiguousHardRefusal("我现在在开车", busyIntent));
    }

    @Test
    public void crossTurnLedgerTracksCommitmentsGapsAndCallerBusyMode() {
        AdaptiveConversationBrain brain = new AdaptiveConversationBrain();
        CustomerCallProfile profile = new CustomerCallProfile();
        AgentStageEntity stage = new AgentStageEntity();
        stage.stageName = "体验切入";

        brain.onCustomerTurn("不方便。你要什么？", profile, stage, false, false, false);
        Assert.assertTrue(brain.isCallerBusyMode());
        Assert.assertTrue(brain.shouldHideSalesStage());

        brain.onCustomerTurn("什么设备呀？", profile, stage, false, false, false);
        TurnPlan verifyPlan = TurnPlan.parseHeader(
                "@plan{act=VERIFY,gap=未接入购买记录,commit=先查清订单后再回电,adv=false,end=false}");
        brain.onPlanUpdated(verifyPlan, "什么设备呀？");
        brain.onAiTurnCompleted("不好意思我先核对购买记录，回头再给您回电。", true);

        Assert.assertTrue(brain.isVerificationBlocked());
        Assert.assertFalse(brain.getCommittedActionsSnapshot().isEmpty());
        Assert.assertFalse(brain.getActiveGapsSnapshot().isEmpty());
        String block = brain.formatPromptBlock();
        Assert.assertTrue(block.contains("[跨轮账本·已确认阻塞]"));
        Assert.assertTrue(block.contains("[跨轮账本·已承诺动作]"));

        brain.onCustomerTurn("现在方便了你说吧", profile, stage, false, false, false);
        Assert.assertFalse(brain.isCallerBusyMode());
    }
}
