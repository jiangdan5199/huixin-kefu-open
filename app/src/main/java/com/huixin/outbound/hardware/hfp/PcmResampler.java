package com.huixin.outbound.hardware.hfp;

/**
 * 16-bit 单声道 PCM 工具：8kHz↔16kHz 线性插值 / 邻点平均重采样、字节序互转、RMS 与增益。
 *
 * <p>刻意只做采样率转换与电平计算，不做任何音色修饰（不加高通、不加限幅）：
 * 声音像不像人由模型与蓝牙链路决定。
 *
 * <p>所有方法均为无状态静态方法，热循环内除输出数组外不产生任何分配。
 */
public final class PcmResampler {

    private PcmResampler() {
    }

    /** 创建 16kHz→8kHz 多分片平滑降采样的滤波器状态（6 个前置历史样本 + 1 个已初始化标志）。 */
    public static short[] createDownsampleState() {
        return new short[7];
    }

    /** 创建 8kHz→16kHz 多分片连续上采样的滤波器状态（[上一帧末样本, 已初始化标志]）。 */
    public static short[] createUpsampleState() {
        return new short[2];
    }

    /** 8kHz → 16kHz：2 倍线性插值，输出长度 = 2 × 输入长度。 */
    public static short[] upsample8kTo16k(short[] src) {
        return upsample8kTo16k(src, null);
    }

    /** 带跨分片状态的多段 8kHz → 16kHz 上采样，消除分片边界重复采样台阶失真。 */
    public static short[] upsample8kTo16k(short[] src, short[] state) {
        if (src == null || src.length == 0) {
            return new short[0];
        }
        int count = src.length;
        short[] out = new short[count * 2];
        if (state != null && state.length >= 2) {
            int prev = state[1] != 0 ? state[0] : src[0];
            for (int i = 0; i < count; i++) {
                int curr = src[i];
                out[2 * i] = (short) ((prev + curr) >> 1);
                out[2 * i + 1] = (short) curr;
                prev = curr;
            }
            state[0] = src[count - 1];
            state[1] = 1;
            return out;
        }
        for (int i = 0; i < count; i++) {
            int current = src[i];
            int next = i + 1 < count ? src[i + 1] : current;
            out[2 * i] = (short) current;
            out[2 * i + 1] = (short) ((current + next) >> 1);
        }
        if (state != null && state.length >= 1) {
            state[0] = src[count - 1];
        }
        return out;
    }

    /** 16kHz → 8kHz：7-tap 半带低通滤波抗混叠后 2 倍抽取，输出长度 = 输入长度 / 2。 */
    public static short[] downsample16kTo8k(short[] src) {
        return downsample16kTo8k(src, null);
    }

    /** 带跨分片历史状态的 7-tap 线性相位半带低通 FIR（[-1, 0, 9, 16, 9, 0, -1] / 32）降采样。 */
    public static short[] downsample16kTo8k(short[] src, short[] state) {
        if (src == null || src.length < 2) {
            return new short[0];
        }
        int pairs = src.length / 2;
        short[] out = new short[pairs];
        int usableLen = pairs * 2;
        boolean primed = state != null && state.length >= 7 && state[6] != 0;
        for (int i = 0; i < pairs; i++) {
            int center = 2 * i;
            int m3 = sampleWithHistory(src, state, primed, center - 3, usableLen);
            int m1 = sampleWithHistory(src, state, primed, center - 1, usableLen);
            int p0 = src[center];
            int p1 = sampleWithHistory(src, state, primed, center + 1, usableLen);
            int p3 = sampleWithHistory(src, state, primed, center + 3, usableLen);
            int filtered = (-m3 + 9 * m1 + 16 * p0 + 9 * p1 - p3 + 16) >> 5;
            out[i] = clampToShort(filtered);
        }
        if (state != null && state.length >= 7) {
            int start = usableLen - 6;
            for (int k = 0; k < 6; k++) {
                int idx = start + k;
                state[k] = idx >= 0 ? src[idx] : (primed ? state[6 + idx] : src[0]);
            }
            state[6] = 1;
        }
        return out;
    }

    private static int sampleWithHistory(short[] src, short[] state, boolean primed, int index, int length) {
        if (index < 0) {
            if (primed) {
                int stateIdx = 6 + index;
                return stateIdx >= 0 ? state[stateIdx] : state[0];
            }
            return src[0];
        }
        if (index >= length) {
            return src[length - 1];
        }
        return src[index];
    }

    /** 多分片带状态采样率转换（目前 16k↔8k 走跨分片抗混叠路径）。 */
    public static byte[] resampleToStateful(byte[] pcm, int fromRate, int toRate, short[] state) {
        if (pcm == null || pcm.length == 0 || fromRate <= 0 || toRate <= 0 || fromRate == toRate) {
            return pcm == null ? new byte[0] : pcm;
        }
        if (fromRate == toRate * 2) {
            return toBytes(downsample16kTo8k(toShorts(pcm), state));
        }
        if (toRate == fromRate * 2) {
            return toBytes(upsample8kTo16k(toShorts(pcm), state));
        }
        return resampleTo(pcm, fromRate, toRate);
    }

    /** short[] → 小端 s16le 字节数组。 */
    public static byte[] toBytes(short[] pcm) {
        if (pcm == null || pcm.length == 0) {
            return new byte[0];
        }
        byte[] out = new byte[pcm.length * 2];
        for (int i = 0; i < pcm.length; i++) {
            int sample = pcm[i];
            out[2 * i] = (byte) (sample & 0xFF);
            out[2 * i + 1] = (byte) ((sample >> 8) & 0xFF);
        }
        return out;
    }

    /** 小端 s16le 字节数组 → short[]（奇数尾部字节丢弃）。 */
    public static short[] toShorts(byte[] pcm) {
        if (pcm == null || pcm.length < 2) {
            return new short[0];
        }
        int count = pcm.length / 2;
        short[] out = new short[count];
        for (int i = 0; i < count; i++) {
            int low = pcm[2 * i] & 0xFF;
            int high = pcm[2 * i + 1];
            out[i] = (short) ((high << 8) | low);
        }
        return out;
    }

    /**
     * 采样率转换便捷方法：同速率直接原样返回（零重采样、零拷贝），
     * 2 倍关系走 {@link #upsample8kTo16k} / {@link #downsample16kTo8k}，其余比例走通用线性插值。
     */
    public static byte[] resampleTo(byte[] pcm, int fromRate, int toRate) {
        if (pcm == null || pcm.length == 0) {
            return new byte[0];
        }
        if (fromRate <= 0 || toRate <= 0 || fromRate == toRate) {
            return pcm;
        }
        if (toRate == fromRate * 2) {
            return toBytes(upsample8kTo16k(toShorts(pcm)));
        }
        if (fromRate == toRate * 2) {
            return toBytes(downsample16kTo8k(toShorts(pcm)));
        }

        short[] src = toShorts(pcm);
        if (src.length == 0) {
            return new byte[0];
        }
        int outCount = (int) ((long) src.length * toRate / fromRate);
        if (outCount <= 0) {
            return new byte[0];
        }
        short[] out = new short[outCount];
        double ratio = (double) fromRate / (double) toRate;
        int lastIndex = src.length - 1;
        for (int i = 0; i < outCount; i++) {
            double position = i * ratio;
            int index = (int) position;
            double fraction = position - index;
            int a = src[index > lastIndex ? lastIndex : index];
            int b = src[index + 1 > lastIndex ? lastIndex : index + 1];
            out[i] = clampToShort(Math.round(a + (b - a) * fraction));
        }
        return toBytes(out);
    }

    /** 16-bit PCM 的 RMS（0 表示静音；空输入返回 0）。 */
    public static double rms(byte[] pcm16) {
        if (pcm16 == null || pcm16.length < 2) {
            return 0d;
        }
        int samples = pcm16.length / 2;
        double sum = 0d;
        for (int i = 0; i < samples; i++) {
            int low = pcm16[2 * i] & 0xFF;
            int high = pcm16[2 * i + 1];
            int sample = (high << 8) | low;
            sum += (double) sample * (double) sample;
        }
        return Math.sqrt(sum / samples);
    }

    /** 线性增益（超出 int16 时饱和截断），返回新数组。 */
    public static byte[] applyGain(byte[] pcm16, float gain) {
        if (pcm16 == null || pcm16.length == 0) {
            return new byte[0];
        }
        byte[] out = new byte[pcm16.length];
        int pairs = pcm16.length / 2;
        for (int i = 0; i < pairs; i++) {
            int offset = 2 * i;
            int sample = ((pcm16[offset + 1] << 8) | (pcm16[offset] & 0xFF));
            int scaled = clampToShort(Math.round(sample * gain));
            out[offset] = (byte) (scaled & 0xFF);
            out[offset + 1] = (byte) ((scaled >> 8) & 0xFF);
        }
        if ((pcm16.length & 1) == 1) {
            out[pcm16.length - 1] = pcm16[pcm16.length - 1];
        }
        return out;
    }

    private static short clampToShort(long value) {
        if (value > Short.MAX_VALUE) {
            return Short.MAX_VALUE;
        }
        if (value < Short.MIN_VALUE) {
            return Short.MIN_VALUE;
        }
        return (short) value;
    }
}
