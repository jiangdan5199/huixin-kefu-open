package com.huixin.outbound.hardware.hfp;

import org.junit.Assert;
import org.junit.Test;

public class PcmResamplerTest {

    @Test
    public void upsample8kTo16k_doublesSampleCountAndInterpolates() {
        short[] input = new short[]{100, 300, -100};
        short[] output = PcmResampler.upsample8kTo16k(input);
        Assert.assertArrayEquals(new short[]{100, 200, 300, 100, -100, -100}, output);
    }

    @Test
    public void downsample16kTo8k_handlesStatefulChunksSmoothly() {
        short[] full = new short[40];
        for (int i = 0; i < full.length; i++) {
            full[i] = 1000;
        }
        short[] outFull = PcmResampler.downsample16kTo8k(full, PcmResampler.createDownsampleState());
        Assert.assertEquals(20, outFull.length);
        // 直流信号经过对称归一化 7-tap FIR (-1+9+16+9-1)/32 == 1 应保持恒定
        for (short s : outFull) {
            Assert.assertEquals(1000, s);
        }

        byte[] firstHalf = PcmResampler.toBytes(java.util.Arrays.copyOfRange(full, 0, 20));
        byte[] secondHalf = PcmResampler.toBytes(java.util.Arrays.copyOfRange(full, 20, 40));
        short[] state = PcmResampler.createDownsampleState();
        short[] part1 = PcmResampler.toShorts(PcmResampler.resampleToStateful(firstHalf, 16000, 8000, state));
        short[] part2 = PcmResampler.toShorts(PcmResampler.resampleToStateful(secondHalf, 16000, 8000, state));
        Assert.assertEquals(10, part1.length);
        Assert.assertEquals(10, part2.length);
        Assert.assertEquals(1000, part2[0]);
    }

    @Test
    public void emptyOrShortInputs_returnEmptySafely() {
        Assert.assertEquals(0, PcmResampler.downsample16kTo8k(new short[]{42}).length);
        Assert.assertEquals(0, PcmResampler.upsample8kTo16k(new short[0]).length);
        Assert.assertEquals(0, PcmResampler.resampleTo(null, 16000, 8000).length);
    }
}
