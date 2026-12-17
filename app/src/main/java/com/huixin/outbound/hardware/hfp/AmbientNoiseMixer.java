package com.huixin.outbound.hardware.hfp;

import java.util.Random;

/**
 * 通话上行背景环境音生成器与 PCM 混音器：
 * 在无外部音频文件依赖下，根据智能体配置的 {@code bgAudio} 与 {@code bgVolume}，
 * 预生成可无缝循环的 8kHz 16-bit 舒适底噪缓冲，并混入 SCO 上行帧（AI 说话与停顿均持续平滑保留）。
 */
public final class AmbientNoiseMixer {

    /** 质数秒数循环长度，削弱长时间通话下的底噪周期感。 */
    private static final int LOOP_SECONDS = 19;
    private static final double MAX_AMP_SCALE = 2000.0d;
    /** AI 说话时将环境音自动压低约 9dB，保证人声清晰度。 */
    private static final double SPEECH_DUCK_FACTOR = 0.35d;

    enum Profile {
        NONE,
        OFFICE_WHITE,
        CALL_CENTER,
        CAFE,
        OUTDOOR_WIND
    }

    private final Object lock = new Object();
    private short[] loopSamples;
    private int cursor;
    private boolean enabled;

    public void configure(String bgAudio, int bgVolume, int sampleRate) {
        Profile profile = parseProfile(bgAudio);
        int vol = Math.max(0, Math.min(100, bgVolume));
        if (profile == Profile.NONE || vol <= 0) {
            synchronized (lock) {
                enabled = false;
                loopSamples = null;
                cursor = 0;
            }
            return;
        }
        int rate = sampleRate > 0 ? sampleRate : 8000;
        double gain = Math.pow(vol / 100.0d, 0.85d) * MAX_AMP_SCALE;
        short[] samples = synthesizeLoop(profile, rate, gain);
        synchronized (lock) {
            loopSamples = samples;
            cursor = 0;
            enabled = true;
        }
    }

    public boolean isEnabled() {
        synchronized (lock) {
            return enabled && loopSamples != null && loopSamples.length > 0;
        }
    }

    public void resetCursor() {
        synchronized (lock) {
            cursor = 0;
        }
    }

    /** 取出下一段仅包含背景环境音的 16-bit LE 单声道 PCM 帧（用于 AI 停顿时保持自然线路环境音）。 */
    public byte[] nextFrame(int byteCount) {
        if (byteCount < 2) {
            return null;
        }
        int sampleCount = byteCount / 2;
        byte[] out = new byte[sampleCount * 2];
        synchronized (lock) {
            if (!enabled || loopSamples == null || loopSamples.length == 0) {
                return null;
            }
            int len = loopSamples.length;
            for (int i = 0; i < sampleCount; i++) {
                short sample = loopSamples[cursor];
                cursor = (cursor + 1) % len;
                out[i * 2] = (byte) (sample & 0xFF);
                out[i * 2 + 1] = (byte) ((sample >> 8) & 0xFF);
            }
        }
        return out;
    }

    /** 将环境音温和混音进已有 AI 上行语音帧（原址修改并防溢出限幅）。 */
    public void mixIntoFrame(byte[] frame) {
        if (frame == null || frame.length < 2) {
            return;
        }
        int sampleCount = frame.length / 2;
        synchronized (lock) {
            if (!enabled || loopSamples == null || loopSamples.length == 0) {
                return;
            }
            int len = loopSamples.length;
            for (int i = 0; i < sampleCount; i++) {
                int lo = frame[i * 2] & 0xFF;
                int hi = frame[i * 2 + 1];
                int speech = (hi << 8) | lo;
                int mixed = speech + (int) Math.round(loopSamples[cursor] * SPEECH_DUCK_FACTOR);
                cursor = (cursor + 1) % len;
                if (mixed > 32767) {
                    mixed = 32767;
                } else if (mixed < -32768) {
                    mixed = -32768;
                }
                frame[i * 2] = (byte) (mixed & 0xFF);
                frame[i * 2 + 1] = (byte) ((mixed >> 8) & 0xFF);
            }
        }
    }

    static Profile parseProfile(String bgAudio) {
        if (bgAudio == null) {
            return Profile.NONE;
        }
        String text = bgAudio.trim();
        if (text.isEmpty() || text.contains("无")) {
            return Profile.NONE;
        }
        if (text.contains("客服")) {
            return Profile.CALL_CENTER;
        }
        if (text.contains("咖啡")) {
            return Profile.CAFE;
        }
        if (text.contains("风") || text.contains("户外")) {
            return Profile.OUTDOOR_WIND;
        }
        return Profile.OFFICE_WHITE;
    }

    /** 生成 6 秒无缝首尾渐变循环的温润电话底噪，避免刺耳高频白噪或循环接缝爆音。 */
    private static short[] synthesizeLoop(Profile profile, int rate, double baseAmp) {
        int count = rate * LOOP_SECONDS;
        double[] raw = new double[count];
        Random rng = new Random(0x5F3759DFL ^ profile.ordinal());
        double lp1 = 0.0d;
        double lp2 = 0.0d;
        double pink = 0.0d;

        for (int i = 0; i < count; i++) {
            double t = (double) i / rate;
            double white = rng.nextGaussian();
            pink = 0.94d * pink + 0.06d * white;
            lp1 = 0.85d * lp1 + 0.15d * white;
            lp2 = 0.72d * lp2 + 0.28d * lp1;

            double v;
            switch (profile) {
                case CALL_CENTER:
                    // 温暖办公室底噪 + 极低电平远景交谈起伏 + 极轻键盘微响
                    double swell = 0.55d + 0.45d * Math.sin(2.0d * Math.PI * 0.45d * t)
                            * Math.cos(2.0d * Math.PI * 0.17d * t);
                    double chatter = lp1 * swell * 0.85d
                            + Math.sin(2.0d * Math.PI * 195.0d * t) * 0.04d * swell;
                    double keyTap = (i % (rate * 2 / 3) < 24) ? lp2 * 0.35d : 0.0d;
                    v = pink * 0.75d + chatter * 0.55d + keyTap;
                    break;
                case CAFE:
                    double cafeSwell = 0.6d + 0.4d * Math.sin(2.0d * Math.PI * 0.33d * t + 0.7d);
                    v = pink * 0.7d + lp2 * cafeSwell * 0.8d
                            + Math.sin(2.0d * Math.PI * 140.0d * t) * 0.03d * cafeSwell;
                    break;
                case OUTDOOR_WIND:
                    double gust = 0.35d + 0.65d * (0.5d + 0.5d * Math.sin(2.0d * Math.PI * 0.22d * t));
                    v = pink * gust * 1.15d + lp2 * (0.4d * gust);
                    break;
                case OFFICE_WHITE:
                default:
                    double acHum = Math.sin(2.0d * Math.PI * 50.0d * t) * 0.04d
                            + Math.sin(2.0d * Math.PI * 100.0d * t) * 0.02d;
                    v = pink * 0.75d + lp2 * 0.35d + acHum;
                    break;
            }
            raw[i] = v * baseAmp;
        }

        // 首尾 40ms 交叉淡化，彻底消除循环边界喀哒声
        int fadeSamples = Math.min(count / 4, (rate * 40) / 1000);
        short[] result = new short[count];
        for (int i = 0; i < count; i++) {
            double sample = raw[i];
            if (i < fadeSamples) {
                double w = (double) i / fadeSamples;
                sample = sample * w + raw[count - fadeSamples + i] * (1.0d - w);
            }
            long rounded = Math.round(sample);
            if (rounded > 32767L) {
                rounded = 32767L;
            } else if (rounded < -32768L) {
                rounded = -32768L;
            }
            result[i] = (short) rounded;
        }
        return result;
    }
}
