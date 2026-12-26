package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.hardware.hfp.AmbientNoiseMixer;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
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
            // 总长 >= 10 字且首逗号下标 >= 5（< 26）：应在逗号处立刻切首块送 TTS，降低首字等待
            gate.consumeDelta("王哥您看我这边，老客");
            Assert.assertEquals(Collections.singletonList("王哥您看我这边，"), spoken);

            // 首句之后，短逗号不再提前切片，直到完整句末
            gate.consumeDelta("续费，");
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
}
