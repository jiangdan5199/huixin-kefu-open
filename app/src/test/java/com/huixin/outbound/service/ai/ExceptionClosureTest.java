package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.service.ai.dto.IntentClassification;
import com.huixin.outbound.util.Logger;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/**
 * 覆盖异常闭环与业务边界的单元测试：
 * 1) 客户重复追问同一话题（强制换种说法解释）与辱骂秒退；
 * 2) HUMAN_HANDOFF（转人工不挂断且不误进 END_CALL）与 WRONG_NUMBER（打错了）；
 * 3) 合成卡死解卡看门狗，避免静默计时被永远饿死。
 */
public class ExceptionClosureTest {

    @Before
    public void setUp() {
        Logger.setEnabled(false);
    }

    @After
    public void tearDown() {
        Logger.setEnabled(true);
    }

    @Test
    public void brainDetectsRepeatedQuestionAndSevereAbuse() {
        AdaptiveConversationBrain brain = new AdaptiveConversationBrain();
        CustomerCallProfile profile = new CustomerCallProfile();
        AgentStageEntity stage = new AgentStageEntity();
        stage.stageName = "政策算账";

        // AI 已经解释过价格/优惠，客户又重复追问价格时，Prompt 必须明确要求“换一种更通俗直观的说法”
        brain.onCustomerTurn("一年多少钱？", profile, stage, false, false, false);
        brain.onAiTurnCompleted("老客这月直接八折还送一次免费上门巡检，算下来很划算。", true);
        Assert.assertTrue(brain.getAnsweredTopicsSnapshot().contains("政策与费用"));

        ConversationState.ConversationAction repeatAction = brain.onCustomerTurn(
                "到底多少钱啊我没听懂怎么收费？", profile, stage, false, false, false);
        Assert.assertEquals(ConversationState.ConversationAction.DIRECT_ANSWER, repeatAction);
        String promptBlock = brain.formatPromptBlock();
        Assert.assertTrue(promptBlock.contains("[事实·客户重复追问]"));
        Assert.assertTrue(promptBlock.contains("政策与费用"));
        Assert.assertTrue(promptBlock.contains("严禁一字不差复读原话"));

        // 遇到极端辱骂立刻判定 UNWILLING -> POLITE_CLOSE，并支持无反转词硬拦截
        ConversationState.ConversationAction abuseAction = brain.onCustomerTurn(
                "神经病骗子骚扰电话滚！", profile, stage, false, false, false);
        Assert.assertEquals(ConversationState.ConversationAction.POLITE_CLOSE, abuseAction);

        AgentGlobalIntentEntity rejectIntent = new AgentGlobalIntentEntity();
        rejectIntent.actionType = AgentGlobalIntentEntity.ACTION_REJECT_HANGUP;
        Assert.assertTrue(AdaptiveConversationBrain.isUnambiguousHardRefusal("骗子骚扰电话别打了", rejectIntent));
    }

    @Test
    public void routingDistinguishesHumanHandoffAndWrongNumberFromEndCall() {
        IntentClassification handoff = new IntentClassification();
        handoff.matched = true;
        handoff.intentId = "sys_human_handoff";
        handoff.actionType = StageIntentOrchestrator.ACTION_HUMAN_HANDOFF;
        handoff.confidence = 0.95d;

        Assert.assertTrue(IntentRoutingHelper.isHumanHandoffClassification(handoff));
        Assert.assertFalse(IntentRoutingHelper.isEndCallClassification(null, handoff));
        Assert.assertFalse(IntentRoutingHelper.isHangupAction(handoff.actionType));

        IntentClassification wrong = new IntentClassification();
        wrong.matched = true;
        wrong.intentId = "sys_wrong_number";
        wrong.actionType = StageIntentOrchestrator.ACTION_WRONG_NUMBER;
        wrong.confidence = 0.92d;

        Assert.assertTrue(IntentRoutingHelper.isWrongNumberClassification(wrong));
        Assert.assertFalse(IntentRoutingHelper.isEndCallClassification(null, wrong));
        Assert.assertTrue(IntentRoutingHelper.isHangupAction(wrong.actionType));

        IntentClassification end = new IntentClassification();
        end.matched = true;
        end.intentId = "sys_end_call";
        end.actionType = StageIntentOrchestrator.ACTION_END_CALL;
        end.confidence = 0.90d;
        Assert.assertTrue(IntentRoutingHelper.isEndCallClassification(null, end));
    }

    @Test
    public void stalledSynthesisWatchdogClearsHungGateSoSilenceDetectionCanRun() {
        BailianConfig cfg = BailianConfig.createForTest("sk-test", "cn-beijing",
                "fun-asr-flash-8k-realtime", "deepseek-v4.1-flash-1017", "qwen-audio-3.1-tts-flash");
        BargeInSpeechTracker.BackchannelWordLists bc = new BargeInSpeechTracker.BackchannelWordLists(
                Arrays.asList("嗯", "哦"), Arrays.asList("好", "行"));
        BailianDuplexVoiceEngine engine = new BailianDuplexVoiceEngine(cfg, new BailianDuplexVoiceEngine.Listener() {
            @Override public void onAsrStarted() {}
            @Override public void onAsrPartial(String text) {}
            @Override public void onAsrFinal(String text, long beginMs, long endMs) {}
            @Override public void onAiSentence(String sentence) {}
            @Override public void onAiAudio(byte[] pcm) {}
            @Override public void onAiRoundFinished() {}
            @Override public void onBargeIn(BargeInSpeechTracker.InterruptedSpeech speech) {}
            @Override public void onError(String message) {}
            @Override public void onMetrics(BailianDuplexVoiceEngine.Metrics metrics) {}
        }, bc, Collections.emptyList(), new BailianDuplexVoiceEngine.UiScheduler() {
            @Override public void postDelayed(Runnable r, long delayMs) {}
            @Override public void removeCallbacks(Runnable r) {}
            @Override public void clearAll() {}
        });

        engine.setAudioFlushControl(new BailianDuplexVoiceEngine.AudioFlushControl() {
            @Override public void flushAiPlayback() {}
            @Override public boolean isAiPlaybackActive() { return false; }
        });

        engine.requestReply(Collections.emptyList(), null);
        Assert.assertTrue(engine.isSpeaking());

        // 未超阈值的正常等待期绝不能误杀进行中的合成
        Assert.assertFalse(engine.recoverStalledSynthesisIfNeeded(60_000L));
        Assert.assertTrue(engine.isSpeaking());

        // 触发卡死阈值的无进展挂起必须被强制释放，恢复静默检测通路
        Assert.assertTrue(engine.recoverStalledSynthesisIfNeeded(0L));
        Assert.assertFalse(engine.isSpeaking());
    }
}
