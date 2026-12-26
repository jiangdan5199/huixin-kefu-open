package com.huixin.outbound.service.ai;

/**
 * 本地能量 VAD：用于「AI 播报期间客户是否有效插话」的毫秒级判定。
 *
 * <p>按 16-bit 单声道 PCM 帧计算 RMS，连续超过阈值的时长累计达到灵敏度阈值即判定为有效语音。
 * 判定门槛 = 固定下限 + 线路底噪 × 增益：AI 未播报时通过 {@link #onIdleFrame} 以「滑动窗口最小值」
 * 持续跟踪线路底噪（最小统计法，人声不会抬高底噪），底噪升高时自动抬高门槛，
 * 避免环境噪声、线路嘶声被误判为客户插话。
 */
public final class AudioEnergyVad {

    /** 打断灵敏度对应连续有效语音时长（毫秒）。 */
    public static final int HIGH_SENSITIVITY_MS = 180;
    public static final int MEDIUM_SENSITIVITY_MS = 280;
    /** 低灵敏度：要求更长的连续语音，原则上等待 ASR 文本确认（超长持续语音除外）。 */
    public static final int LOW_SENSITIVITY_MS = 400;

    /** 固定门槛下限（16-bit PCM RMS）。 */
    private static final double DEFAULT_THRESHOLD = 480.0d;
    /** 底噪增益：有效门槛 = 固定下限 + 底噪 × 该系数。 */
    private static final double NOISE_GAIN = 1.6d;
    /** 底噪估计上限，避免异常帧把门槛抬到无法打断。 */
    private static final double MAX_NOISE_FLOOR = 700.0d;
    /** 高于该 RMS 的帧视为人声，不参与底噪估计。 */
    private static final double SPEECH_GUARD_RMS = 1500.0d;
    /** 底噪滑动窗口时长（毫秒）。 */
    private static final long NOISE_WINDOW_MS = 1500L;

    private final int sampleRate;
    private final double baseThreshold;
    private volatile double noiseFloor;
    private double windowMinRms = Double.MAX_VALUE;
    private long windowStartMs;
    private int consecutiveVoicedMs;
    private int peakBurstVoicedMs;
    private long lastFrameAtMs;
    private long lastVoicedAtMs;

    public AudioEnergyVad(int sampleRate) {
        this(sampleRate, DEFAULT_THRESHOLD);
    }

    public AudioEnergyVad(int sampleRate, double threshold) {
        this.sampleRate = sampleRate <= 0 ? 8000 : sampleRate;
        this.baseThreshold = threshold;
    }

    /** 把「高/中/低」打断档位映射为连续有效语音毫秒阈值。 */
    public static int thresholdMsOf(String interruptLevel) {
        if (interruptLevel == null) {
            return MEDIUM_SENSITIVITY_MS;
        }
        if (interruptLevel.startsWith("高")) {
            return HIGH_SENSITIVITY_MS;
        }
        if (interruptLevel.startsWith("低")) {
            return LOW_SENSITIVITY_MS;
        }
        return MEDIUM_SENSITIVITY_MS;
    }

    /**
     * AI 未播报时送入一帧，用于跟踪线路底噪（最小统计法）。
     *
     * <p>窗口内只取最小 RMS：客户说话期间底噪不会被人声抬高，而持续的线路噪声会被跟踪到。
     */
    public void onIdleFrame(byte[] pcm16) {
        double rms = rmsOf(pcm16);
        if (rms <= 0.0d || rms > SPEECH_GUARD_RMS) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - windowStartMs > NOISE_WINDOW_MS) {
            windowStartMs = now;
            windowMinRms = rms;
        } else if (rms < windowMinRms) {
            windowMinRms = rms;
        }
        noiseFloor = Math.min(windowMinRms, MAX_NOISE_FLOOR);
    }

    /**
     * 送入一帧 PCM。
     *
     * @return 若累计有效语音时长已达到 {@code requiredMs} 则返回 true（仅触发一次，需调用 {@link #reset()}）
     */
    public boolean onFrame(byte[] pcm16, int requiredMs) {
        if (requiredMs <= 0 || pcm16 == null || pcm16.length < 2) {
            return false;
        }
        double rms = rmsOf(pcm16);
        int frameMs = (int) Math.round((pcm16.length / 2) * 1000.0d / sampleRate);
        long now = System.currentTimeMillis();
        if (rms >= effectiveThreshold()) {
            consecutiveVoicedMs += frameMs;
            peakBurstVoicedMs = Math.max(peakBurstVoicedMs, consecutiveVoicedMs);
            lastVoicedAtMs = now;
        } else {
            consecutiveVoicedMs = 0;
        }
        lastFrameAtMs = now;
        return consecutiveVoicedMs >= requiredMs;
    }

    /** ASR 未及吐字超时时，判断近几百毫秒内是否仍存在连续人声（用于低档位兜底防无法打断）。 */
    public boolean isActivelyVoicedRecently(long maxSilenceGapMs) {
        return lastVoicedAtMs > 0L
                && (System.currentTimeMillis() - lastVoicedAtMs) <= Math.max(0L, maxSilenceGapMs)
                && (consecutiveVoicedMs >= HIGH_SENSITIVITY_MS || peakBurstVoicedMs >= LOW_SENSITIVITY_MS);
    }

    /** 当前有效门槛（固定下限 + 底噪增益）。 */
    public double effectiveThreshold() {
        return baseThreshold + noiseFloor * NOISE_GAIN;
    }

    public double getNoiseFloor() {
        return noiseFloor;
    }

    public void reset() {
        consecutiveVoicedMs = 0;
        peakBurstVoicedMs = 0;
    }

    public int getConsecutiveVoicedMs() {
        return consecutiveVoicedMs;
    }

    public long getLastFrameAtMs() {
        return lastFrameAtMs;
    }

    private static double rmsOf(byte[] pcm16) {
        if (pcm16 == null || pcm16.length < 2) {
            return 0.0d;
        }
        int sampleCount = pcm16.length / 2;
        double sum = 0.0d;
        for (int i = 0; i + 1 < pcm16.length; i += 2) {
            int low = pcm16[i] & 0xFF;
            int high = pcm16[i + 1];
            short sample = (short) ((high << 8) | low);
            sum += (double) sample * sample;
        }
        return Math.sqrt(sum / sampleCount);
    }
}
