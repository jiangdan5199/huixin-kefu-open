package com.huixin.outbound.hardware.hfp;

import com.huixin.outbound.service.ai.TurnMetrics;

import org.junit.Assert;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicInteger;

public class ScoAudioRouterTest {

    @Test
    public void onlyRealAiSpeechTriggersTurnMetricsWhileAmbientAndFadeDoNot() {
        TurnMetrics.reset();
        ScoAudioRouter router = new ScoAudioRouter();
        AtomicInteger writtenFrames = new AtomicInteger();
        router.setUplinkWriter(pcm -> writtenFrames.incrementAndGet());

        byte[] frame320 = new byte[320];
        ByteBuffer.wrap(frame320).order(ByteOrder.LITTLE_ENDIAN).putShort(159, (short) 1200);

        // 环境音 / 淡出帧不得触发 TurnMetrics 也不得计入 playedAiMs
        TurnMetrics.onCustomerIpuEnd();
        router.beginReplyRound();
        router.processUplinkChunkForTest(frame320, 8000, ScoAudioRouter.ChunkKind.FADE);
        Assert.assertEquals(-1L, TurnMetrics.lastGapMs());
        Assert.assertEquals(0L, router.getPlayedAiMs());
        Assert.assertFalse(router.isAiAudibleNow());

        // 听众短反馈也不得消耗 TurnMetrics
        router.processUplinkChunkForTest(frame320, 8000, ScoAudioRouter.ChunkKind.LISTENER_CLIP);
        Assert.assertEquals(-1L, TurnMetrics.lastGapMs());
        Assert.assertEquals(0L, router.getPlayedAiMs());

        // 只有真实 AI_SPEECH 才会触发 TurnMetrics 且仅记录一次
        router.processUplinkChunkForTest(frame320, 8000, ScoAudioRouter.ChunkKind.AI_SPEECH);
        Assert.assertTrue(TurnMetrics.lastGapMs() >= 0L);
        Assert.assertEquals(20L, router.getPlayedAiMs());
        Assert.assertTrue(router.isAiAudibleNow());

        // flushAiPlayback 必须彻底复位已播时长与尾音活跃态
        router.flushAiPlayback();
        Assert.assertEquals(0L, router.getPlayedAiMs());
        Assert.assertEquals(0L, router.pendingUplinkMs());
        Assert.assertFalse(router.isAiPlaybackActive());
        Assert.assertFalse(router.isAiAudibleNow());
    }

    @Test
    public void freezesDualProgressAndDropsStaleRoundGenFramesOnBargeIn() {
        ScoAudioRouter router = new ScoAudioRouter();
        router.setUplinkWriter(pcm -> {});
        router.startCallAudio(8000);
        try {
            byte[] frame320 = new byte[320];
            ByteBuffer.wrap(frame320).order(ByteOrder.LITTLE_ENDIAN).putShort(159, (short) 800);

            router.beginReplyRound(10L);
            // 旧轮次 roundGen=9 迟到音频必须被彻底拦截
            router.onAiAudio(frame320, 8000, 9L);
            Assert.assertEquals(0L, router.getSubmittedAiMs());
            Assert.assertEquals(0L, router.pendingUplinkMs());

            // 当前轮次 roundGen=10 正常入队并累计 submittedMs
            router.onAiAudio(frame320, 8000, 10L);
            router.onAiAudio(frame320, 8000, 10L);
            Assert.assertEquals(40L, router.getSubmittedAiMs());

            // Stage 1 暂歇暂停
            router.setSoftBargeInPause(true);
            Assert.assertTrue(router.isSoftBargeInPausedForTest());
            router.setSoftBargeInPause(false);
            Assert.assertFalse(router.isSoftBargeInPausedForTest());

            // 打断瞬间冻结双进度并清零队列
            com.huixin.outbound.service.ai.BailianDuplexVoiceEngine.PlaybackSnapshot frozen =
                    router.freezeAndFlushAiPlayback();
            Assert.assertEquals(10L, frozen.roundGen);
            Assert.assertEquals(40L, frozen.submittedMs);
            Assert.assertEquals(0L, router.getPlayedAiMs());
            Assert.assertEquals(0L, router.getSubmittedAiMs());
            Assert.assertEquals(0L, router.pendingUplinkMs());
        } finally {
            router.stopCallAudio();
        }
    }
}
