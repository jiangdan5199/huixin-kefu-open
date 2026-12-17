package com.huixin.outbound.hardware.hfp;

import com.huixin.outbound.service.ai.BailianDuplexVoiceEngine;
import com.huixin.outbound.service.ai.TurnMetrics;
import com.huixin.outbound.service.call.WavRecorder;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 一通电话的双向音频桥：SCO 下行（客户声音）→ ASR / 录音左声道；AI 语音上行 → SCO / 录音右声道。
 *
 * <p>8kHz 直通链路下完全不做重采样；只有当 ASR 采样率与 SCO 不一致（或 TTS 输出 16kHz）时，
 * 才调用 {@link PcmResampler} 做线性插值 / 邻点平均。
 *
 * <p>下行与上行各有有界队列（满则丢最旧），慢消费者不可能把内存撑爆；
 * 入队只做内存操作，重采样、录音落盘、本地播放与 SCO 写入全部在 {@link AppExecutors#audio()} 上执行。
 */
public class ScoAudioRouter implements HfpBridgeController.ScoAudioBridge,
        BailianDuplexVoiceEngine.AudioFlushControl {

    private static final String TAG = "ScoAudioRouter";

    private static final int DEFAULT_SCO_SAMPLE_RATE = 8000;
    private static final int FRAME_MS = 20;
    private static final long FRAME_DURATION_NS = FRAME_MS * 1_000_000L;
    private static final long UPLINK_IDLE_RESET_NS = 60_000_000L;
    private static final int DOWNLINK_QUEUE_CAPACITY = 1024;
    private static final int UPLINK_QUEUE_CAPACITY = 256;

    /** 下行 PCM 消费者（通常是 ASR 客户端）。 */
    public interface DownlinkSink {
        void onDownlinkPcm(byte[] pcm16Mono, int sampleRate);
    }

    /** 上行 PCM 写入者（通常是 SCO 出站）。 */
    public interface UplinkWriter {
        void writeUplinkPcm(byte[] pcm16Mono);
    }

    private static volatile ScoAudioRouter instance;

    private final Object downlinkLock = new Object();
    private final Object uplinkLock = new Object();
    private final ArrayDeque<byte[]> downlinkQueue = new ArrayDeque<>();
    private final ArrayDeque<UplinkChunk> uplinkQueue = new ArrayDeque<>();

    private volatile DownlinkSink downlinkSink;
    private volatile UplinkWriter uplinkWriter;
    private volatile WavRecorder recorder;
    private volatile boolean callActive;
    private volatile boolean workerRunning;
    private volatile boolean muted;
    private volatile boolean humanTakeover;
    private volatile int scoSampleRate = DEFAULT_SCO_SAMPLE_RATE;
    private volatile int asrSampleRate = DEFAULT_SCO_SAMPLE_RATE;
    private volatile int frameBytes = 320;
    private volatile long uplinkFlushGeneration;

    private byte[] downlinkTail = new byte[0];
    private byte[] uplinkTail = new byte[0];
    private short[] downlinkResampleState = PcmResampler.createUpsampleState();
    private short[] uplinkResampleState = PcmResampler.createDownsampleState();
    private long nextUplinkDeadlineNs;
    private long downlinkDropped;
    private long uplinkDropped;
    private long pendingAiMs;
    private long roundPlayedAiMs;
    private volatile short lastUplinkSample;
    private volatile boolean roundAudible;
    private Thread downlinkThread;
    private Thread uplinkThread;
    private final ScoTakeoverAudio takeoverAudio = new ScoTakeoverAudio(this::onLocalMicFrame);
    private final AmbientNoiseMixer ambientMixer = new AmbientNoiseMixer();

    private ScoAudioRouter() {
    }

    public static ScoAudioRouter get() {
        if (instance == null) {
            synchronized (ScoAudioRouter.class) {
                if (instance == null) {
                    instance = new ScoAudioRouter();
                }
            }
        }
        return instance;
    }

    public void setDownlinkSink(DownlinkSink sink) {
        this.downlinkSink = sink;
    }

    public void setUplinkWriter(UplinkWriter writer) {
        this.uplinkWriter = writer;
    }

    public void setRecorder(WavRecorder recorder) {
        this.recorder = recorder;
    }

    /** ASR 目标采样率；与 SCO 采样率一致时下行零重采样。 */
    public void setAsrSampleRate(int sampleRate) {
        this.asrSampleRate = sampleRate > 0 ? sampleRate : scoSampleRate;
        Logger.i(TAG, "asr sample rate=" + this.asrSampleRate);
    }

    public boolean isHumanTakeover() {
        return humanTakeover;
    }

    /** 启动通话音频：重置缓冲并拉起独立的下行/上行处理线程。 */
    public void startCallAudio(int scoRate) {
        synchronized (this) {
            if (callActive) {
                Logger.i(TAG, "call audio already active");
                return;
            }
            scoSampleRate = scoRate > 0 ? scoRate : DEFAULT_SCO_SAMPLE_RATE;
            if (asrSampleRate <= 0) {
                asrSampleRate = scoSampleRate;
            }
            frameBytes = (scoSampleRate * FRAME_MS / 1000) * 2;
            takeoverAudio.configure(scoSampleRate, frameBytes);
            synchronized (downlinkLock) {
                downlinkTail = new byte[0];
                downlinkQueue.clear();
                downlinkResampleState = asrSampleRate > scoSampleRate
                        ? PcmResampler.createUpsampleState() : PcmResampler.createDownsampleState();
            }
            synchronized (uplinkLock) {
                uplinkTail = new byte[0];
                uplinkQueue.clear();
                uplinkResampleState = PcmResampler.createDownsampleState();
                nextUplinkDeadlineNs = 0L;
                pendingAiMs = 0L;
                roundPlayedAiMs = 0L;
                lastUplinkSample = 0;
                roundAudible = false;
                uplinkFlushGeneration++;
            }
            ambientMixer.resetCursor();
            callActive = true;
            workerRunning = true;
            downlinkThread = new Thread(this::runDownlinkLoop, "hx-sco-downlink");
            downlinkThread.setPriority(Thread.NORM_PRIORITY);
            downlinkThread.start();
            uplinkThread = new Thread(this::runUplinkLoop, "hx-sco-uplink");
            uplinkThread.setPriority(Thread.NORM_PRIORITY);
            uplinkThread.start();
        }
        Logger.i(TAG, "start call audio scoRate=" + scoSampleRate + " asrRate=" + asrSampleRate
                + " frameBytes=" + frameBytes);
    }

    /** 停止通话音频：清空队列、停止本地采集/播放并释放音频焦点。 */
    public void stopCallAudio() {
        Thread downThread;
        Thread upThread;
        synchronized (this) {
            if (!callActive && !workerRunning) {
                return;
            }
            callActive = false;
            workerRunning = false;
            downThread = downlinkThread;
            downlinkThread = null;
            upThread = uplinkThread;
            uplinkThread = null;
        }
        synchronized (downlinkLock) {
            downlinkQueue.clear();
            downlinkTail = new byte[0];
            downlinkLock.notifyAll();
        }
        synchronized (uplinkLock) {
            uplinkQueue.clear();
            uplinkTail = new byte[0];
            nextUplinkDeadlineNs = 0L;
            pendingAiMs = 0L;
            uplinkFlushGeneration++;
            uplinkLock.notifyAll();
        }
        if (downThread != null) {
            downThread.interrupt();
        }
        if (upThread != null) {
            upThread.interrupt();
        }
        boolean wasTakeover = humanTakeover;
        humanTakeover = false;
        takeoverAudio.stopAll(wasTakeover);
        ambientMixer.configure("", 0, scoSampleRate);
        Logger.i(TAG, "stop call audio");
    }

    /** 下行：客户声音（SCO 8kHz PCM 负载，可能不是整帧）。 */
    @Override
    public void onScoPacket(byte[] payload) {
        if (payload == null || payload.length == 0 || !callActive) {
            return;
        }
        synchronized (downlinkLock) {
            while (downlinkQueue.size() >= DOWNLINK_QUEUE_CAPACITY) {
                downlinkQueue.pollFirst();
                downlinkDropped += 1;
                if (downlinkDropped % 100 == 1) {
                    Logger.w(TAG, "downlink queue full, drop oldest total=" + downlinkDropped);
                }
            }
            downlinkQueue.addLast(payload);
            downlinkLock.notifyAll();
        }
    }

    /** 上行：AI 语音（8kHz 零重采样；16kHz 先降到 SCO 采样率）。 */
    public void onAiAudio(byte[] pcm16Mono, int sampleRate) {
        if (pcm16Mono == null || pcm16Mono.length == 0 || !callActive) {
            return;
        }
        int rate = sampleRate > 0 ? sampleRate : scoSampleRate;
        long chunkMs = pcmDurationMs(pcm16Mono.length, rate);
        synchronized (uplinkLock) {
            while (uplinkQueue.size() >= UPLINK_QUEUE_CAPACITY) {
                UplinkChunk dropped = uplinkQueue.pollFirst();
                uplinkDropped += 1;
                if (dropped != null && !dropped.fromMic) {
                    pendingAiMs = Math.max(0L, pendingAiMs - pcmDurationMs(dropped.pcm.length, dropped.sampleRate));
                }
                if (uplinkDropped % 100 == 1) {
                    Logger.w(TAG, "uplink queue full, drop oldest total=" + uplinkDropped);
                }
            }
            uplinkQueue.addLast(new UplinkChunk(pcm16Mono, rate, false));
            pendingAiMs += chunkMs;
            uplinkLock.notifyAll();
        }
    }

    @Override
    public void setMuted(boolean value) {
        this.muted = value;
        Logger.i(TAG, "uplink muted=" + value);
    }

    @Override
    public void setHumanTakeover(boolean takeover) {
        if (humanTakeover == takeover) {
            return;
        }
        humanTakeover = takeover;
        Logger.i(TAG, "human takeover=" + takeover);
        AppExecutors.audio().execute(() -> takeoverAudio.applyTakeoverAudio(takeover));
    }

    /** 打断：立即暂停并清空本地播放，同时追加一帧 20ms 线性淡出避免非零点硬切爆音。 */
    @Override
    public void flushAiPlayback() {
        short tail = lastUplinkSample;
        synchronized (uplinkLock) {
            uplinkQueue.clear();
            uplinkTail = new byte[0];
            if (tail != 0 && frameBytes > 0) {
                byte[] fade = new byte[frameBytes];
                int samples = frameBytes / 2;
                int denom = Math.max(1, samples - 1);
                for (int i = 0; i < samples; i++) {
                    double gain = 1.0d - (double) i / denom;
                    short value = (short) Math.round(tail * gain);
                    fade[i * 2] = (byte) (value & 0xFF);
                    fade[i * 2 + 1] = (byte) ((value >> 8) & 0xFF);
                }
                uplinkQueue.addLast(new UplinkChunk(fade, scoSampleRate, false));
                pendingAiMs = FRAME_MS;
            } else {
                pendingAiMs = 0L;
            }
            nextUplinkDeadlineNs = 0L;
            uplinkFlushGeneration++;
            uplinkLock.notifyAll();
        }
        lastUplinkSample = 0;
        takeoverAudio.flushPlayback();
        Logger.i(TAG, "flush ai playback (with 20ms fade)");
    }

    @Override
    public void configureAmbientAudio(String bgAudio, int bgVolume) {
        int rate = scoSampleRate > 0 ? scoSampleRate : DEFAULT_SCO_SAMPLE_RATE;
        ambientMixer.configure(bgAudio, bgVolume, rate);
        synchronized (uplinkLock) {
            uplinkLock.notifyAll();
        }
        Logger.i(TAG, "ambient audio configured: " + bgAudio + " vol=" + bgVolume
                + " enabled=" + ambientMixer.isEnabled());
    }

    @Override
    public void resetAiRoundPlayback() {
        synchronized (uplinkLock) {
            roundAudible = false;
            roundPlayedAiMs = 0L;
        }
    }

    @Override
    public boolean isAiPlaybackActive() {
        synchronized (uplinkLock) {
            return pendingAiMs > 0L;
        }
    }

    @Override
    public long getPlayedAiMs() {
        synchronized (uplinkLock) {
            return roundPlayedAiMs;
        }
    }

    /** 当前尚在队列中等待发往 SCO 的 AI 播报尾音时长（毫秒）。 */
    public long pendingUplinkMs() {
        synchronized (uplinkLock) {
            if (pendingAiMs > 0L) {
                return pendingAiMs;
            }
            return uplinkQueue.size() * (long) FRAME_MS;
        }
    }

    private static long pcmDurationMs(int byteCount, int sampleRate) {
        if (byteCount <= 0 || sampleRate <= 0) {
            return 0L;
        }
        return (byteCount * 1000L) / (sampleRate * 2L);
    }

    // ---------------- 音频线程处理 ----------------

    private void runDownlinkLoop() {
        AppExecutors.boostThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO, Thread.MAX_PRIORITY);
        while (workerRunning && !Thread.currentThread().isInterrupted()) {
            byte[] downlinkChunk;
            synchronized (downlinkLock) {
                while (workerRunning && downlinkQueue.isEmpty()) {
                    try {
                        downlinkLock.wait(200L);
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if (!workerRunning) {
                    break;
                }
                downlinkChunk = downlinkQueue.pollFirst();
            }
            if (downlinkChunk != null) {
                handleDownlinkChunk(downlinkChunk);
            }
        }
        Logger.i(TAG, "downlink audio worker exit");
    }

    private boolean shouldEmitAmbientLocked() {
        return callActive && !humanTakeover && !muted && ambientMixer.isEnabled();
    }

    private void runUplinkLoop() {
        AppExecutors.boostThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO, Thread.MAX_PRIORITY);
        while (workerRunning && !Thread.currentThread().isInterrupted()) {
            UplinkChunk uplinkChunk;
            long flushGenSnapshot;
            boolean emitAmbient;
            synchronized (uplinkLock) {
                while (workerRunning && uplinkQueue.isEmpty() && !shouldEmitAmbientLocked()) {
                    try {
                        uplinkLock.wait(200L);
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if (!workerRunning) {
                    break;
                }
                uplinkChunk = uplinkQueue.pollFirst();
                flushGenSnapshot = uplinkFlushGeneration;
                emitAmbient = uplinkChunk == null && shouldEmitAmbientLocked();
            }
            if (uplinkChunk != null) {
                handleUplinkChunk(uplinkChunk, flushGenSnapshot);
            } else if (emitAmbient && waitForNextUplinkSlot(flushGenSnapshot)) {
                byte[] ambient = ambientMixer.nextFrame(frameBytes);
                if (ambient != null) {
                    sendUplinkFrame(ambient, false, false);
                }
            }
        }
        Logger.i(TAG, "uplink audio worker exit");
    }

    private void handleDownlinkChunk(byte[] chunk) {
        for (byte[] frame : cutFrames(chunk, true)) {
            dispatchDownlinkFrame(frame);
        }
    }

    private void handleUplinkChunk(UplinkChunk chunk, long flushGenSnapshot) {
        byte[] pcm = chunk.sampleRate == scoSampleRate
                ? chunk.pcm
                : PcmResampler.resampleToStateful(
                        chunk.pcm, chunk.sampleRate, scoSampleRate, uplinkResampleState);
        if (pcm.length == 0) {
            return;
        }
        for (byte[] frame : cutFrames(pcm, false)) {
            if (!workerRunning || uplinkFlushGeneration != flushGenSnapshot) {
                return;
            }
            if (!chunk.fromMic && !waitForNextUplinkSlot(flushGenSnapshot)) {
                return;
            }
            dispatchUplinkFrame(frame, chunk.fromMic);
            if (!chunk.fromMic) {
                synchronized (uplinkLock) {
                    if (uplinkFlushGeneration == flushGenSnapshot) {
                        pendingAiMs = Math.max(0L, pendingAiMs - FRAME_MS);
                        roundPlayedAiMs += FRAME_MS;
                    }
                }
            }
        }
        if (!chunk.fromMic) {
            synchronized (uplinkLock) {
                if (uplinkFlushGeneration == flushGenSnapshot
                        && uplinkQueue.isEmpty() && uplinkTail.length < frameBytes) {
                    pendingAiMs = 0L;
                }
            }
        }
    }

    private boolean waitForNextUplinkSlot(long flushGenSnapshot) {
        long nowNs = System.nanoTime();
        if (nextUplinkDeadlineNs == 0L || nowNs - nextUplinkDeadlineNs > UPLINK_IDLE_RESET_NS) {
            nextUplinkDeadlineNs = nowNs + FRAME_DURATION_NS;
            return true;
        }
        long waitNs = nextUplinkDeadlineNs - nowNs;
        if (waitNs > 0L) {
            synchronized (uplinkLock) {
                while (workerRunning && uplinkFlushGeneration == flushGenSnapshot) {
                    long remainingNs = nextUplinkDeadlineNs - System.nanoTime();
                    if (remainingNs <= 0L) {
                        break;
                    }
                    long waitMs = remainingNs / 1_000_000L;
                    int extraNs = (int) (remainingNs % 1_000_000L);
                    try {
                        uplinkLock.wait(waitMs, extraNs);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
            }
        }
        if (!workerRunning || uplinkFlushGeneration != flushGenSnapshot) {
            return false;
        }
        nextUplinkDeadlineNs += FRAME_DURATION_NS;
        return true;
    }

    /** 把分块拼到尾部缓存上并切成 20ms 帧；尾部残留留到下一块。 */
    private List<byte[]> cutFrames(byte[] chunk, boolean downlink) {
        List<byte[]> frames = new ArrayList<>();
        int frame = frameBytes;
        if (frame <= 0 || chunk.length == 0) {
            return frames;
        }
        Object lockObj = downlink ? downlinkLock : uplinkLock;
        synchronized (lockObj) {
            byte[] tail = downlink ? downlinkTail : uplinkTail;
            byte[] merged = new byte[tail.length + chunk.length];
            System.arraycopy(tail, 0, merged, 0, tail.length);
            System.arraycopy(chunk, 0, merged, tail.length, chunk.length);

            int offset = 0;
            while (offset + frame <= merged.length) {
                frames.add(Arrays.copyOfRange(merged, offset, offset + frame));
                offset += frame;
            }
            byte[] remain = offset < merged.length
                    ? Arrays.copyOfRange(merged, offset, merged.length) : new byte[0];
            if (downlink) {
                downlinkTail = remain;
            } else {
                uplinkTail = remain;
            }
        }
        return frames;
    }

    private void dispatchDownlinkFrame(byte[] frame) {
        WavRecorder rec = recorder;
        if (rec != null) {
            rec.writeLeft(frame);
        }
        if (humanTakeover) {
            // 接管期间客户声音只进本地回放，不再送 ASR。
            takeoverAudio.playLocally(frame);
            return;
        }
        DownlinkSink sink = downlinkSink;
        if (sink == null) {
            return;
        }
        int targetRate = asrSampleRate > 0 ? asrSampleRate : scoSampleRate;
        byte[] pcm = targetRate == scoSampleRate
                ? frame
                : PcmResampler.resampleToStateful(
                        frame, scoSampleRate, targetRate, downlinkResampleState);
        if (pcm.length == 0) {
            return;
        }
        try {
            sink.onDownlinkPcm(pcm, targetRate);
        } catch (Throwable error) {
            Logger.w(TAG, "downlink sink failed", error);
        }
    }

    private void dispatchUplinkFrame(byte[] frame, boolean fromMic) {
        sendUplinkFrame(frame, fromMic, true);
    }

    private void sendUplinkFrame(byte[] frame, boolean fromMic, boolean mixAmbient) {
        if (!fromMic && humanTakeover) {
            // 接管期间 AI 语音不再送 SCO，也不再占用右声道。
            return;
        }
        if (mixAmbient && !fromMic && !muted && ambientMixer.isEnabled()) {
            ambientMixer.mixIntoFrame(frame);
        }
        WavRecorder rec = recorder;
        if (rec != null) {
            rec.writeRight(frame);
        }
        if (muted) {
            return;
        }
        UplinkWriter writer = uplinkWriter;
        if (writer == null) {
            return;
        }
        try {
            writer.writeUplinkPcm(frame);
            if (!fromMic) {
                if (frame.length >= 2) {
                    lastUplinkSample = (short) ((frame[frame.length - 1] << 8)
                            | (frame[frame.length - 2] & 0xFF));
                }
                if (!roundAudible) {
                    roundAudible = true;
                    TurnMetrics.onAiFirstAudible();
                }
            }
        } catch (Throwable error) {
            Logger.w(TAG, "uplink writer failed", error);
        }
    }

    private void onLocalMicFrame(byte[] frame, int sampleRate) {
        if (!callActive || frame == null || frame.length == 0) {
            return;
        }
        synchronized (uplinkLock) {
            while (uplinkQueue.size() >= UPLINK_QUEUE_CAPACITY) {
                uplinkQueue.pollFirst();
                uplinkDropped += 1;
            }
            uplinkQueue.addLast(new UplinkChunk(frame, sampleRate, true));
            uplinkLock.notifyAll();
        }
    }

    /** 上行入队单元：AI 原始分块或本地麦克风帧。 */
    private static final class UplinkChunk {
        final byte[] pcm;
        final int sampleRate;
        final boolean fromMic;

        UplinkChunk(byte[] pcm, int sampleRate, boolean fromMic) {
            this.pcm = pcm;
            this.sampleRate = sampleRate;
            this.fromMic = fromMic;
        }
    }
}
