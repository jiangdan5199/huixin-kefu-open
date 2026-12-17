package com.huixin.outbound.hardware.hfp;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class AmbientNoiseMixerTest {

    @Test
    public void noneOrZeroVolumeDisablesAmbientNoise() {
        AmbientNoiseMixer mixer = new AmbientNoiseMixer();
        mixer.configure("无背景音", 20, 8000);
        assertFalse(mixer.isEnabled());
        assertNull(mixer.nextFrame(320));

        mixer.configure("轻柔办公室白噪音", 0, 8000);
        assertFalse(mixer.isEnabled());
    }

    @Test
    public void callCenterAndOfficeGenerateSoftBalancedPcmFrames() {
        AmbientNoiseMixer mixer = new AmbientNoiseMixer();
        mixer.configure("客服中心轻人声", 20, 8000);
        assertTrue(mixer.isEnabled());

        byte[] frame = mixer.nextFrame(320);
        assertNotNull(frame);
        assertEquals(320, frame.length);

        long energy = 0L;
        long sumSq = 0L;
        int peak = 0;
        ByteBuffer buf = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 160; i++) {
            int s = buf.getShort();
            int abs = Math.abs(s);
            energy += abs;
            sumSq += (long) s * s;
            if (abs > peak) {
                peak = abs;
            }
        }
        double rms = Math.sqrt(sumSq / 160.0d);
        assertTrue("ambient must be clearly audible, rms=" + rms, rms >= 40.0d && energy > 0L);
        assertTrue("ambient must remain soft background, peak=" + peak, peak < 1500);
    }

    @Test
    public void mixIntoFrameSaturatesCleanlyWithoutOverflow() {
        AmbientNoiseMixer mixer = new AmbientNoiseMixer();
        mixer.configure("轻柔办公室白噪音", 50, 8000);
        byte[] speech = new byte[4];
        ByteBuffer.wrap(speech).order(ByteOrder.LITTLE_ENDIAN).putShort((short) 32760).putShort((short) -32760);

        mixer.mixIntoFrame(speech);
        ByteBuffer out = ByteBuffer.wrap(speech).order(ByteOrder.LITTLE_ENDIAN);
        int first = out.getShort();
        int second = out.getShort();
        assertTrue(first <= 32767 && first >= 30000);
        assertTrue(second >= -32768 && second <= -30000);
    }
}
