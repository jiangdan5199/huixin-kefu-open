package com.huixin.outbound.service.ai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.hardware.hfp.AmbientNoiseMixer;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

import okhttp3.OkHttpClient;

/**
 * 覆盖降低机械感与抢话/漏拦截的关键修复单测。
 */
public class CallNaturalnessFixesTest {

    @Test
    public void speechGateFlushesFirstShortCommaClauseEarlyThenWaitsForSentence() {
        BailianConfig config = BailianConfig.createForTest("", "cn-beijing", "asr", "llm", "tts");
        BailianTtsClient tts = new BailianTtsClient(config, new OkHttpClient(), null);
        BargeInSpeechTracker tracker = new BargeInSpeechTracker();
        List<String> spoken = new ArrayList<>();
        SpeechOutputGate gate = new SpeechOutputGate(tts, tracker, new SpeechOutputGate.Sink() {
            @Override
            public void onSpeakableSentence(String sentence) {
                spoken.add(sentence);
            }

            @Override
            public void onUngroundedTriggered() {}

            @Override
            public void notifySpeechStart() {}
        });

        try {
            gate.startReplyRound();
            // 总长 >= 12 字且首逗号下标 >= 6（< 26）：应在逗号处立刻切首块送 TTS，降低首字等待
            gate.consumeDelta("王哥您看我这边，老客续费");
            Assert.assertEquals(Collections.singletonList("王哥您看我这边，"), spoken);

            // 首句之后，短逗号不再提前切片，直到完整句末
            gate.consumeDelta("，");
            Assert.assertEquals(1, spoken.size());
            gate.consumeDelta("有八折优惠。");
            Assert.assertEquals(2, spoken.size());
            Assert.assertEquals("老客续费，有八折优惠。", spoken.get(1));
        } finally {
            tts.close();
        }
    }

    @Test
    public void prefilterMatchesSystemEndCallIntentForPoliteGoodbye() {
        AiRuntimeConfig aiConfig = AiRuntimeConfig.forTest(Collections.singletonList(
                new AiRuntimeConfig.SystemIntent(
                        "sys_end_call",
                        "明确挂断",
                        "别打了,我要挂了,先挂了,再见,拜拜,不用了谢谢",
                        StageIntentOrchestrator.ACTION_END_CALL
                )
        ));
        AgentGlobalIntentEntity hit = IntentRoutingHelper.prefilter(
                "嗯，不需要，好，再见啊。", Collections.emptyList(), aiConfig);
        Assert.assertNotNull(hit);
        Assert.assertEquals("明确挂断", hit.intentName);
        Assert.assertEquals(StageIntentOrchestrator.ACTION_END_CALL, hit.actionType);
    }

    @Test
    public void gatingSkippedForClearSubstantiveCustomerReplies() {
        Assert.assertFalse(IntentRoutingHelper.shouldGateForClassification(
                "我最近用下来整体还挺顺手的，暂时没遇到啥问题"));
        Assert.assertFalse(IntentRoutingHelper.shouldGateForClassification(
                "你们这个老客续费到底是怎么算的"));
        Assert.assertTrue(IntentRoutingHelper.shouldGateForClassification("还行"));
        Assert.assertTrue(IntentRoutingHelper.shouldGateForClassification("先不用了吧，再见"));
        Assert.assertTrue(IntentRoutingHelper.shouldGateForClassification("太贵了点吧"));
    }

    @Test
    public void listenerBackchannelSuppressesConfusionGoodbyeAndAllowsRealBargeInAck() {
        BailianConfig config = BailianConfig.createForTest("k", "cn-beijing", "asr", "llm", "tts");
        ListenerBackchannelController controller =
                new ListenerBackchannelController(config, new OkHttpClient());
        byte[] ackClip = new byte[]{12, 0, -12, 0};
        byte[] umClip = new byte[]{5, 0, -5, 0};
        controller.setClipForTest("ack", ackClip);
        controller.setClipForTest("bc_0", umClip);

        List<byte[]> injected = new ArrayList<>();
        BailianDuplexVoiceEngine.AudioFlushControl control = new BailianDuplexVoiceEngine.AudioFlushControl() {
            @Override
            public void flushAiPlayback() {}

            @Override
            public void injectListenerClip(byte[] pcm16Mono, int sampleRate) {
                injected.add(Arrays.copyOf(pcm16Mono, pcm16Mono.length));
            }
        };

        // “什么？”、“喂”、告别或太短不插“您说”
        controller.onAudibleBargeIn(control, "什么？");
        controller.onAudibleBargeIn(control, "喂");
        controller.onAudibleBargeIn(control, "不用了谢谢拜拜");
        Assert.assertTrue(injected.isEmpty());

        // 客户明确打断提问且非告别/困惑词，应播放“您说”让位提示
        controller.onAudibleBargeIn(control, "等等我问一下价格");
        Assert.assertEquals(1, injected.size());
        Assert.assertArrayEquals(ackClip, injected.get(0));

        // 测试环境音：开启“客服中心轻人声”音量15时平稳无周期尖峰
        AmbientNoiseMixer mixer = new AmbientNoiseMixer();
        mixer.configure("客服中心轻人声", 15, 8000);
        Assert.assertTrue(mixer.isEnabled());
        byte[] frame = mixer.nextFrame(320);
        Assert.assertNotNull(frame);
        Assert.assertEquals(320, frame.length);
    }

    @Test
    public void ttsClientLocksCallSeedAndEnforcesBailianInstructionUnitLimit() {
        BailianConfig config = BailianConfig.createForTest("", "cn-beijing",
                "fun-asr-flash-8k-realtime", "deepseek-v4.1-flash-1017", "qwen-audio-3.1-tts-flash");
        BailianTtsClient tts = new BailianTtsClient(config, new OkHttpClient(), null);
        try {
            tts.setVoiceProfile("longanlingxin_v3.1",
                    TtsVoiceCatalog.buildPersonaInstruction("亲切客服·周晴", "四川话"));
            int callSeed = tts.resetCallSeed();
            Assert.assertTrue(callSeed >= 1 && callSeed <= 65535);

            tts.setRoundProsody(0.98f, 0.98f, "日常温暖平稳通话。");
            JsonObject firstParams = JsonParser.parseString(tts.buildRunTaskJsonForTest())
                    .getAsJsonObject().getAsJsonObject("payload").getAsJsonObject("parameters");
            Assert.assertEquals(callSeed, firstParams.get("seed").getAsInt());

            // 同一通电话切到下一轮场景后 seed 保持一致
            tts.setRoundProsody(0.96f, 0.98f, "语气笃定实在把账算清。");
            JsonObject secondParams = JsonParser.parseString(tts.buildRunTaskJsonForTest())
                    .getAsJsonObject().getAsJsonObject("payload").getAsJsonObject("parameters");
            Assert.assertEquals(callSeed, secondParams.get("seed").getAsInt());

            String longMerged = BailianTtsClient.combineInstructions(
                    "请用非常自然温暖饱满而且接地气的四川话口吻日常通话聊天不要播音腔不要生硬念稿",
                    "声音轻缓诚恳，干脆礼貌结束。");
            Assert.assertTrue("combined=" + longMerged,
                    BailianTtsClient.weightedInstructionUnits(longMerged) <= BailianTtsClient.MAX_INSTRUCTION_UNITS);
            Assert.assertTrue("scene cue should survive budget trim: " + longMerged,
                    longMerged.contains("干脆礼貌结束"));
        } finally {
            tts.close();
        }
    }

    @Test
    public void naturalSpeechControllerKeepsBoundedWarmProsodyAndSteadyImpatientRate() {
        TtsVoiceCatalog.VoiceProfile zhouQing = TtsVoiceCatalog.resolveVoiceProfile(
                "亲切客服·周晴", "qwen-audio-3.1-tts-flash");
        NaturalSpeechController.ProsodyPlan opening = NaturalSpeechController.planForOpening(zhouQing);
        Assert.assertEquals(NaturalSpeechController.SpeechMode.OPENING_GREET, opening.mode);
        Assert.assertTrue(opening.rate >= 0.99f && opening.rate <= 1.05f);
        Assert.assertEquals(0.99f, opening.pitch, 0.001f);
        Assert.assertFalse(opening.sceneCue.contains("播音") && !opening.sceneCue.contains("别播音"));

        NaturalSpeechController.ProsodyPlan normalT0 = NaturalSpeechController.planForTurn(
                null, "体验切入", new CustomerCallProfile(), new AdaptiveConversationBrain(), zhouQing, 0);
        NaturalSpeechController.ProsodyPlan normalT1 = NaturalSpeechController.planForTurn(
                null, "体验切入", new CustomerCallProfile(), new AdaptiveConversationBrain(), zhouQing, 1);
        Assert.assertTrue(normalT0.rate >= 1.00f && normalT0.rate <= 1.05f);
        Assert.assertNotEquals("不同轮次音高应有轻微自然浮动", normalT0.pitch, normalT1.pitch, 0.001f);

        CustomerCallProfile impatientProfile = new CustomerCallProfile();
        impatientProfile.updateMoodSignal("negative", "快点说吧我很忙");
        AdaptiveConversationBrain brain = new AdaptiveConversationBrain();
        NaturalSpeechController.ProsodyPlan impatient = NaturalSpeechController.planForTurn(
                null, "需求摸底", impatientProfile, brain, zhouQing);
        Assert.assertEquals(NaturalSpeechController.SpeechMode.IMPATIENT_CONCISE, impatient.mode);
        Assert.assertTrue("客户急躁时不得加速超过常态", impatient.rate <= normalT0.rate);

        NaturalSpeechController.ProsodyPlan warmCompare =
                NaturalSpeechController.planForAuditionPreset(NaturalSpeechController.AuditionPreset.WARM_STEADY, zhouQing);
        Assert.assertEquals(0.96f, warmCompare.rate, 0.001f);
        Assert.assertEquals(0.97f, warmCompare.pitch, 0.001f);
    }

    @Test
    public void gatedDraftCancelledBeforeOpenDoesNotPolluteTranscriptOrDispatchedSnapshot() {
        BailianConfig config = BailianConfig.createForTest("", "cn-beijing", "asr", "llm", "tts");
        BailianTtsClient tts = new BailianTtsClient(config, new OkHttpClient(), null);
        BargeInSpeechTracker tracker = new BargeInSpeechTracker();
        List<String> transcript = new ArrayList<>();
        SpeechOutputGate gate = new SpeechOutputGate(tts, tracker, new SpeechOutputGate.Sink() {
            @Override
            public void onSpeakableSentence(String sentence) {
                transcript.add(sentence);
            }

            @Override
            public void onUngroundedTriggered() {}

            @Override
            public void notifySpeechStart() {}
        });

        try {
            gate.setSpeechGate(false);
            gate.startReplyRound();
            gate.consumeDelta("您这阵子用得还顺手吧？");
            Assert.assertTrue("未放行前严禁外发转写污染 UI", transcript.isEmpty());
            Assert.assertEquals("", gate.getDispatchedTextSnapshot());

            gate.cancelAndClear();
            gate.setSpeechGate(true);
            Assert.assertTrue("取消后放行也不得泄露出旧草稿", transcript.isEmpty());

            // 正向放行时：先缓冲，确认放行后再外发一次转写
            gate.setSpeechGate(false);
            gate.startReplyRound();
            gate.consumeDelta("不好意思改天再联系您。");
            Assert.assertTrue(transcript.isEmpty());
            gate.setSpeechGate(true);
            Assert.assertEquals(Collections.singletonList("不好意思改天再联系您。"), transcript);
            Assert.assertEquals("不好意思改天再联系您。", gate.getDispatchedTextSnapshot());
        } finally {
            tts.close();
        }
    }

    @Test
    public void unambiguousBusyCallbackAndOneShotPostOpeningAckPreventDoubleReply() {
        AgentGlobalIntentEntity busyIntent = new AgentGlobalIntentEntity();
        busyIntent.intentName = "开车/开会";
        busyIntent.actionType = AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP;
        busyIntent.triggerExamples = "在开车,不方便,在开会,稍后再说";

        Assert.assertTrue(AdaptiveConversationBrain.isUnambiguousHardRefusal("不方便。", busyIntent));
        Assert.assertTrue(AdaptiveConversationBrain.isUnambiguousHardRefusal("我现在在开车呢", busyIntent));
        Assert.assertFalse(AdaptiveConversationBrain.isUnambiguousHardRefusal("用起来不太方便", busyIntent));
        Assert.assertFalse(AdaptiveConversationBrain.isUnambiguousHardRefusal("刚才不方便但现在方便你讲", busyIntent));

        CustomerCallProfile profile = new CustomerCallProfile();
        profile.onOpeningSpoken();
        Assert.assertTrue(profile.isPostOpeningGreetingOnly("嗯。"));
        profile.onCustomerSentence("嗯。", "客户称呼,是否方便通话", new LinkedHashMap<>());
        Assert.assertFalse("首轮接通应声仅消费一次，禁止第二轮继续当作刚接通",
                profile.isPostOpeningGreetingOnly("嗯。"));
    }

    @Test
    public void unconfirmedCallbackSkipsReminderCreationAndMaxTokensDefaultsCompact() {
        BailianConfig cfg = BailianConfig.createForTest("", "cn-beijing", "asr", "llm", "tts");
        Assert.assertEquals(90, cfg.getLlmMaxTokens());

        final List<String> hangups = new ArrayList<>();
        final List<String> callbacks = new ArrayList<>();
        StageIntentOrchestrator.Callback cb = new StageIntentOrchestrator.Callback() {
            @Override public void onStageChanged(int index, int total, String stageName) {}
            @Override public void onIntentBanner(String text) {}
            @Override public void onHangupAfterSpeech(String reason) { hangups.add(reason); }
            @Override public void onMarkCustomerGrade(String grade) {}
            @Override public void onCallbackReminderCreated(long remindAtMs, String reason) { callbacks.add(reason); }
            @Override public void onError(String message) {}
        };

        StageOutcomePersister.dispatchHangupOutcome(null, AiRuntimeConfig.forTest(Collections.emptyList()),
                "CALLBACK", 0L, "", "18700000000", null, cb);
        StageOutcomePersister.dispatchHangupOutcome(null, AiRuntimeConfig.forTest(Collections.emptyList()),
                "CALLBACK", 0L, "", "18700000000", "改天再说", cb);
        Assert.assertTrue("未确认具体回拨时间严禁写入回拨提醒", callbacks.isEmpty());
        Assert.assertEquals(Arrays.asList("CALLBACK", "CALLBACK"), hangups);
    }

    @Test
    public void call43DialogueAndFillerFixesVerifyMinimalFillerAndUnknownDeviceGuard() {
        Assert.assertTrue(CustomerCallProfile.isPureMinimalFiller("嗯。"));
        Assert.assertTrue(CustomerCallProfile.isPureMinimalFiller("哦"));
        Assert.assertFalse(CustomerCallProfile.isPureMinimalFiller("好的"));
        Assert.assertFalse(CustomerCallProfile.isPureMinimalFiller("嗯可以"));
        Assert.assertFalse(CustomerCallProfile.isPureMinimalFiller(""));

        AdaptiveConversationBrain brain = new AdaptiveConversationBrain();
        CustomerCallProfile profile = new CustomerCallProfile();
        profile.onOpeningSpoken();
        brain.onAiTurnCompleted("这个我一时没法给您说准，得对着您的购买记录核实一下。", true);
        brain.onCustomerTurn("什么设备呀？", profile, null, false, false, false);
        String unknownBlock = brain.formatPromptBlock();
        Assert.assertTrue("已承认不知产品型号时应禁止继续强推免费体检/巡检",
                unknownBlock.contains("严禁再推“免费体检/上门巡检”"));

        brain.onCustomerTurn("一年多少钱？", profile, null, false, false, false);
        brain.onAiTurnCompleted("老客八折优惠，算下来很划算。", true);
        brain.onCustomerTurn("到底多少钱我没听明白？", profile, null, false, false, false);
        String repeatBlock = brain.formatPromptBlock();
        Assert.assertTrue("禁止复读原话", repeatBlock.contains("严禁一字不差复读原话"));
        Assert.assertTrue("禁止提示词反向诱导模型说“那我换个说法”",
                repeatBlock.contains("严禁说“那我换个说法”"));
        Assert.assertFalse(repeatBlock.contains("换一种更通俗直观的说法"));
    }
}
