package com.huixin.outbound.hardware.hfp;

import org.junit.Assert;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 校验 {@link ScoAudioRouter} 在开启通话前/中配置背景环境音后的上行底噪生效行为。
 */
public class ScoAmbientConfigTest {

    @Test
    public void configureAmbientBeforeStartEmitsNonZeroAmbientFrames() throws Exception {
        ScoAudioRouter router = new ScoAudioRouter();
        CountDownLatch gotNonZero = new CountDownLatch(3);
        AtomicInteger maxAbs = new AtomicInteger();

        router.setUplinkWriter(pcm -> {
            if (pcm == null || pcm.length < 2) {
                return;
            }
            int localMax = 0;
            for (int i = 0; i + 1 < pcm.length; i += 2) {
                short sample = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
                localMax = Math.max(localMax, Math.abs((int) sample));
            }
            if (localMax > 0) {
                maxAbs.accumulateAndGet(localMax, Math::max);
                gotNonZero.countDown();
            }
        });

        try {
            router.configureAmbientAudio("客服中心轻人声", 15);
            router.startCallAudio(8000);
            Assert.assertTrue("应在开启通话后持续向外发非零环境底噪帧",
                    gotNonZero.await(1500, TimeUnit.MILLISECONDS));
            Assert.assertTrue("低音量底噪应存在可测振幅且不爆音: " + maxAbs.get(),
                    maxAbs.get() > 10 && maxAbs.get() < 3000);
        } finally {
            router.stopCallAudio();
        }
    }

    @Test
    public void noAmbientConfiguredDoesNotEmitIdleFrames() throws Exception {
        ScoAudioRouter router = new ScoAudioRouter();
        AtomicInteger idleFrames = new AtomicInteger();
        router.setUplinkWriter(pcm -> idleFrames.incrementAndGet());

        try {
            router.configureAmbientAudio("无", 0);
            router.startCallAudio(8000);
            Thread.sleep(160);
            Assert.assertEquals(0, idleFrames.get());
        } finally {
            router.stopCallAudio();
        }
    }
}
