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
}
