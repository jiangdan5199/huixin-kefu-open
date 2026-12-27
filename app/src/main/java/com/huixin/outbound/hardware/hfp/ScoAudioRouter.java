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
    private byte[] uplinkPreResampleTail = new byte[0];
    private short[] downlinkResampleState = PcmResampler.createUpsampleState();
    private short[] uplinkResampleState = PcmResampler.createDownsampleState();
    private volatile boolean earlyMediaScreening;
    private long nextUplinkDeadlineNs;
    private long downlinkDropped;
    private long uplinkDropped;
    private long pendingAiMs;
    private long roundPlayedAiMs;
    private volatile long activeRoundGen;
    private long roundSubmittedAiMs;
    private volatile boolean softBargeInPaused;
    private boolean softPauseFadePending;
    private long softPauseUntilNs;
    private volatile long lastAiSpeechAtMs;
    private volatile short lastUplinkSample;
    private volatile boolean roundAudible;
    private Thread downlinkThread;
    private Thread uplinkThread;
    private final ScoTakeoverAudio takeoverAudio = new ScoTakeoverAudio(this::onLocalMicFrame);
    private final AmbientNoiseMixer ambientMixer = new AmbientNoiseMixer();
    private volatile String ambientBgAudio = "";
    private volatile int ambientBgVolume;

    enum ChunkKind {
        AI_SPEECH,
        LOCAL_MIC,
        LISTENER_CLIP,
        FADE
    }

    /** 构造实例；生产路径请用 {@link #get()}，单测可直接构造独立实例。 */
    ScoAudioRouter() {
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

    public void setEarlyMediaScreening(boolean enabled) {
        this.earlyMediaScreening = enabled;
    }

    /** 启动通话音频：重置缓冲并拉起独立的下行/上行处理线程。 */
    public void startCallAudio(int scoRate) {
        synchronized (this) {
            if (callActive) {
                Logger.i(TAG, "call audio already active");
                return;
            }
            earlyMediaScreening = false;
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
                uplinkPreResampleTail = new byte[0];
                uplinkQueue.clear();
                uplinkResampleState = PcmResampler.createDownsampleState();
                nextUplinkDeadlineNs = 0L;
                pendingAiMs = 0L;
                roundPlayedAiMs = 0L;
                roundSubmittedAiMs = 0L;
                activeRoundGen = 0L;
                softBargeInPaused = false;
                softPauseFadePending = false;
                lastAiSpeechAtMs = 0L;
                lastUplinkSample = 0;
                roundAudible = false;
                uplinkFlushGeneration++;
            }
            ambientMixer.configure(ambientBgAudio, ambientBgVolume, scoSampleRate);
            ambientMixer.resetCursor();
            callActive = true;
            workerRunning = true;
            downlinkThread = new Thread(this::runDownlinkLoop, "hx-sco-downlink");
            downlinkThread.setPriority(Thread.MAX_PRIORITY);
            downlinkThread.start();
            uplinkThread = new Thread(this::runUplinkLoop, "hx-sco-uplink");
            uplinkThread.setPriority(Thread.MAX_PRIORITY);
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
                earlyMediaScreening = false;
                return;
            }
            callActive = false;
            workerRunning = false;
            earlyMediaScreening = false;
            downThread = downlinkThread;
            downlinkThread = null;
            upThread = uplinkThread;
            uplinkThread = null;
        }
        synchronized (downlinkLock) {
            downlinkQueue.clear();
            downlinkTail = new byte[0];
            downlinkResampleState = PcmResampler.createUpsampleState();
            downlinkLock.notifyAll();
        }
        synchronized (uplinkLock) {
            uplinkQueue.clear();
            uplinkTail = new byte[0];
            uplinkPreResampleTail = new byte[0];
            uplinkResampleState = PcmResampler.createDownsampleState();
            nextUplinkDeadlineNs = 0L;
            pendingAiMs = 0L;
            roundSubmittedAiMs = 0L;
            softBargeInPaused = false;
            softPauseFadePending = false;
            activeRoundGen++;
            uplinkFlushGeneration++;
            uplinkLock.notifyAll();
        }
        if (downThread != null) {
            downThread.interrupt();
        }
        if (upThread != null) {
            upThread.interrupt();
        }
        joinWorkerQuietly(downThread);
        joinWorkerQuietly(upThread);
        boolean wasTakeover = humanTakeover;
        humanTakeover = false;
        takeoverAudio.stopAll(wasTakeover);
        ambientBgAudio = "";
        ambientBgVolume = 0;
        ambientMixer.configure("", 0, scoSampleRate);
        Logger.i(TAG, "stop call audio");
    }

    private static void joinWorkerQuietly(Thread thread) {
        if (thread == null || thread == Thread.currentThread()) {
            return;
        }
        try {
            thread.join(300L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void configureAmbientAudio(String bgAudio, int bgVolume) {
        this.ambientBgAudio = bgAudio == null ? "" : bgAudio;
        this.ambientBgVolume = bgVolume;
        ambientMixer.configure(this.ambientBgAudio, bgVolume,
                scoSampleRate > 0 ? scoSampleRate : DEFAULT_SCO_SAMPLE_RATE);
        Logger.i(TAG, "ambient audio configured enabled=" + ambientMixer.isEnabled()
                + " profile=" + this.ambientBgAudio + " vol=" + bgVolume);
    }

    /** 下行：客户声音（SCO 8kHz PCM 负载，可能不是整帧；也支持接通前早媒体筛查监听）。 */
    @Override
    public void onScoPacket(byte[] payload) {
        if (payload == null || payload.length == 0) {
            return;
        }
        if (!callActive) {
            if (earlyMediaScreening) {
                DownlinkSink sink = downlinkSink;
                if (sink != null) {
                    try {
                        sink.onDownlinkPcm(payload, scoSampleRate);
                    } catch (Throwable ignored) {
                    }
                }
            }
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
        onAiAudio(pcm16Mono, sampleRate, 0L);
    }

    /** 带轮次屏障的上行音频入队：若传入的 roundGen 与当前轮次不一致，直接丢弃迟到旧帧。 */
    public void onAiAudio(byte[] pcm16Mono, int sampleRate, long roundGen) {
        if (pcm16Mono == null || pcm16Mono.length == 0 || !callActive) {
            return;
        }
        int rate = sampleRate > 0 ? sampleRate : scoSampleRate;
        long chunkMs = pcmDurationMs(pcm16Mono.length, rate);
        synchronized (uplinkLock) {
            if (roundGen > 0L && activeRoundGen > 0L && roundGen != activeRoundGen) {
                return;
            }
            while (uplinkQueue.size() >= UPLINK_QUEUE_CAPACITY) {
                UplinkChunk dropped = uplinkQueue.pollFirst();
                uplinkDropped += 1;
                if (dropped != null && dropped.kind == ChunkKind.AI_SPEECH) {
                    pendingAiMs = Math.max(0L, pendingAiMs - pcmDurationMs(dropped.pcm.length, dropped.sampleRate));
                }
                if (uplinkDropped % 100 == 1) {
                    Logger.w(TAG, "uplink queue full, drop oldest total=" + downlinkDropped + "/" + uplinkDropped);
                }
            }
            uplinkQueue.addLast(new UplinkChunk(pcm16Mono, rate, ChunkKind.AI_SPEECH));
            pendingAiMs += chunkMs;
            roundSubmittedAiMs += chunkMs;
            uplinkLock.notifyAll();
        }
    }

    /**
     * 独立注入听众短反馈/打断让位短音（如“嗯”“哎，您说”）：
     * 不计入 {@code pendingAiMs}、{@code roundPlayedAiMs}，也不触发 {@link TurnMetrics}。
     */
    @Override
    public void injectListenerClip(byte[] pcm16Mono, int sampleRate) {
        if (pcm16Mono == null || pcm16Mono.length == 0 || !callActive || humanTakeover || muted) {
            return;
        }
        int rate = sampleRate > 0 ? sampleRate : scoSampleRate;
        synchronized (uplinkLock) {
            if (pendingAiMs > 0L) {
                return;
            }
            if (uplinkQueue.size() < UPLINK_QUEUE_CAPACITY) {
                uplinkQueue.addLast(new UplinkChunk(pcm16Mono, rate, ChunkKind.LISTENER_CLIP));
                uplinkLock.notifyAll();
            }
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

    @Override
    public void setSoftBargeInPause(boolean paused) {
        synchronized (uplinkLock) {
            if (paused) {
                if (!softBargeInPaused) {
                    softBargeInPaused = true;
                    softPauseFadePending = (pendingAiMs > 0L || roundPlayedAiMs > 0L) && lastUplinkSample != 0;
                    softPauseUntilNs = System.nanoTime() + 1_500_000_000L;
                    uplinkLock.notifyAll();
                }
            } else if (softBargeInPaused) {
                softBargeInPaused = false;
                softPauseFadePending = false;
                nextUplinkDeadlineNs = 0L;
                uplinkLock.notifyAll();
            }
        }
    }

    boolean isSoftBargeInPausedForTest() {
        return softBargeInPaused;
    }

    /** 打断：立即冻结双进度并清空本地播放；仅当本轮确曾播出过 AI 语音且非零采样时追加 20ms 淡出帧。 */
    @Override
    public BailianDuplexVoiceEngine.PlaybackSnapshot freezeAndFlushAiPlayback() {
        short tail = lastUplinkSample;
        boolean emittedFade = false;
        BailianDuplexVoiceEngine.PlaybackSnapshot frozen;
        synchronized (uplinkLock) {
            frozen = new BailianDuplexVoiceEngine.PlaybackSnapshot(roundPlayedAiMs, roundSubmittedAiMs, activeRoundGen);
            boolean hadAiAudio = pendingAiMs > 0L || roundPlayedAiMs > 0L;
            uplinkQueue.clear();
            uplinkTail = new byte[0];
            uplinkPreResampleTail = new byte[0];
            pendingAiMs = 0L;
            roundPlayedAiMs = 0L;
            roundSubmittedAiMs = 0L;
            roundAudible = false;
            softBargeInPaused = false;
            softPauseFadePending = false;
            lastAiSpeechAtMs = 0L;
            if (hadAiAudio && tail != 0 && frameBytes > 0) {
                byte[] fade = buildFadeFrame(tail, frameBytes);
                if (fade != null) {
                    uplinkQueue.addLast(new UplinkChunk(fade, scoSampleRate, ChunkKind.FADE));
                    emittedFade = true;
                }
            }
            nextUplinkDeadlineNs = 0L;
            activeRoundGen = frozen.roundGen + 1L;
            uplinkFlushGeneration++;
            uplinkLock.notifyAll();
        }
        lastUplinkSample = 0;
        takeoverAudio.flushPlayback();
        if (emittedFade) {
            Logger.i(TAG, "flush ai playback (with 20ms fade, playedMs=" + frozen.playedMs + ")");
        }
        return frozen;
    }

    @Override
    public void flushAiPlayback() {
        freezeAndFlushAiPlayback();
    }

    @Override
    public void beginReplyRound() {
        beginReplyRound(activeRoundGen + 1L);
    }

    @Override
    public void beginReplyRound(long roundGen) {
        synchronized (uplinkLock) {
            activeRoundGen = roundGen;
            roundAudible = false;
            roundPlayedAiMs = 0L;
            roundSubmittedAiMs = 0L;
            softBargeInPaused = false;
            softPauseFadePending = false;
            lastAiSpeechAtMs = 0L;
        }
    }

    private static byte[] buildFadeFrame(short tailSample, int frameByteLen) {
        if (tailSample == 0 || frameByteLen <= 1) {
            return null;
        }
        byte[] fade = new byte[frameByteLen];
        int samples = frameByteLen / 2;
        int denom = Math.max(1, samples - 1);
        for (int i = 0; i < samples; i++) {
            double gain = 1.0d - (double) i / denom;
            short value = (short) Math.round(tailSample * gain);
            fade[i * 2] = (byte) (value & 0xFF);
            fade[i * 2 + 1] = (byte) ((value >> 8) & 0xFF);
        }
        return fade;
    }

    @Override
    public void resetAiRoundPlayback() {
        synchronized (uplinkLock) {
            roundAudible = false;
            roundPlayedAiMs = 0L;
            lastAiSpeechAtMs = 0L;
        }
    }

    @Override
    public boolean isAiPlaybackActive() {
        synchronized (uplinkLock) {
            return pendingAiMs > 0L;
        }
    }

    @Override
    public boolean isAiAudibleNow() {
        synchronized (uplinkLock) {
            if (pendingAiMs > 0L) {
                return true;
            }
            long last = lastAiSpeechAtMs;
            return last > 0L && (TurnMetrics.elapsedNowMs() - last) < 220L;
        }
    }

    @Override
    public long getSubmittedAiMs() {
        synchronized (uplinkLock) {
            return roundSubmittedAiMs;
        }
    }

    @Override
    public long getPlayedAiMs() {
        synchronized (uplinkLock) {
            return roundPlayedAiMs;
        }
    }

    /** 当前尚在队列中等待发往 SCO 的 AI 播报尾音时长（毫秒）。 */
    @Override
    public long pendingUplinkMs() {
        synchronized (uplinkLock) {
            return Math.max(0L, pendingAiMs);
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
            boolean emitSoftFade = false;
            synchronized (uplinkLock) {
                if (softBargeInPaused && System.nanoTime() > softPauseUntilNs) {
                    softBargeInPaused = false;
                    softPauseFadePending = false;
                }
                while (workerRunning
                        && (uplinkQueue.isEmpty()
                        || (softBargeInPaused && uplinkQueue.peekFirst().kind == ChunkKind.AI_SPEECH))
                        && !shouldEmitAmbientLocked()
                        && !(softBargeInPaused && softPauseFadePending)) {
                    try {
                        uplinkLock.wait(200L);
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (softBargeInPaused && System.nanoTime() > softPauseUntilNs) {
                        softBargeInPaused = false;
                        softPauseFadePending = false;
                    }
                }
                if (!workerRunning) {
                    break;
                }
                if (softBargeInPaused && softPauseFadePending) {
                    emitSoftFade = true;
                    softPauseFadePending = false;
                }
                UplinkChunk head = uplinkQueue.peekFirst();
                if (!softBargeInPaused || (head != null && head.kind != ChunkKind.AI_SPEECH)) {
                    uplinkChunk = uplinkQueue.pollFirst();
                } else {
                    uplinkChunk = null;
                }
                flushGenSnapshot = uplinkFlushGeneration;
                emitAmbient = uplinkChunk == null && !emitSoftFade && shouldEmitAmbientLocked();
            }
            if (emitSoftFade) {
                byte[] fade = buildFadeFrame(lastUplinkSample, frameBytes);
                lastUplinkSample = 0;
                if (fade != null && waitForNextUplinkSlot(flushGenSnapshot)) {
                    sendUplinkFrame(fade, ChunkKind.FADE, false);
                }
            } else if (uplinkChunk != null) {
                handleUplinkChunk(uplinkChunk, flushGenSnapshot);
            } else if (emitAmbient && waitForNextUplinkSlot(flushGenSnapshot)) {
                byte[] ambient = ambientMixer.nextFrame(frameBytes);
                if (ambient != null) {
                    sendUplinkFrame(ambient, ChunkKind.FADE, false);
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
        byte[] pcm = resampleUplinkPcm(chunk.pcm, chunk.sampleRate);
        if (pcm.length == 0) {
            return;
        }
        boolean fromMic = chunk.kind == ChunkKind.LOCAL_MIC;
        boolean aiSpeech = chunk.kind == ChunkKind.AI_SPEECH;
        for (byte[] frame : cutFrames(pcm, false)) {
            if (!workerRunning || uplinkFlushGeneration != flushGenSnapshot) {
                return;
            }
            if (!fromMic && !waitForNextUplinkSlot(flushGenSnapshot)) {
                return;
            }
            dispatchUplinkFrame(frame, chunk.kind);
            if (aiSpeech) {
                synchronized (uplinkLock) {
                    if (uplinkFlushGeneration == flushGenSnapshot) {
                        pendingAiMs = Math.max(0L, pendingAiMs - FRAME_MS);
                        roundPlayedAiMs += FRAME_MS;
                    }
                }
            }
        }
        if (aiSpeech) {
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

    /** 供纯 JVM 单测直驱上行分帧路径（验证环境音/淡出不污染 TurnMetrics）。 */
    void processUplinkChunkForTest(byte[] pcm, int sampleRate, ChunkKind kind) {
        boolean fromMic = kind == ChunkKind.LOCAL_MIC;
        boolean aiSpeech = kind == ChunkKind.AI_SPEECH;
        byte[] resampled = resampleUplinkPcm(pcm, sampleRate);
        for (byte[] frame : cutFrames(resampled, false)) {
            dispatchUplinkFrame(frame, kind);
            if (aiSpeech) {
                synchronized (uplinkLock) {
                    pendingAiMs = Math.max(0L, pendingAiMs - FRAME_MS);
                    roundPlayedAiMs += FRAME_MS;
                }
            }
        }
        if (aiSpeech && !fromMic) {
            synchronized (uplinkLock) {
                if (uplinkTail.length < frameBytes) {
                    pendingAiMs = 0L;
                }
            }
        }
    }

    /**
     * 对上行 AI 音频做重采样；16k→8kHz 时将不足 4 字节（不成对的奇数样本）暂存至下一片，避免丢尾丢样本。
     */
    private byte[] resampleUplinkPcm(byte[] raw, int sourceRate) {
        if (raw == null || raw.length == 0 || sourceRate == scoSampleRate) {
            return raw == null ? new byte[0] : raw;
        }
        if (sourceRate == 16000 && scoSampleRate == 8000) {
            byte[] merged;
            synchronized (uplinkLock) {
                if (uplinkPreResampleTail.length > 0) {
                    merged = new byte[uplinkPreResampleTail.length + raw.length];
                    System.arraycopy(uplinkPreResampleTail, 0, merged, 0, uplinkPreResampleTail.length);
                    System.arraycopy(raw, 0, merged, uplinkPreResampleTail.length, raw.length);
                } else {
                    merged = raw;
                }
                int usable = merged.length & ~3;
                if (usable < merged.length) {
                    uplinkPreResampleTail = Arrays.copyOfRange(merged, usable, merged.length);
                    merged = usable > 0 ? Arrays.copyOfRange(merged, 0, usable) : new byte[0];
                } else {
                    uplinkPreResampleTail = new byte[0];
                }
            }
            return merged.length == 0
                    ? merged
                    : PcmResampler.resampleToStateful(merged, sourceRate, scoSampleRate, uplinkResampleState);
        }
        return PcmResampler.resampleToStateful(raw, sourceRate, scoSampleRate, uplinkResampleState);
    }

    /** 把分块拼到尾部缓存上并切成 20ms 帧；尾部残留留到下一块。 */
    private List<byte[]> cutFrames(byte[] chunk, boolean downlink) {
        int frame = frameBytes;
        if (frame <= 0 || chunk.length == 0) {
            return java.util.Collections.emptyList();
        }
        Object lockObj = downlink ? downlinkLock : uplinkLock;
        synchronized (lockObj) {
            byte[] tail = downlink ? downlinkTail : uplinkTail;
            if (tail.length == 0 && chunk.length == frame) {
                return java.util.Collections.singletonList(chunk);
            }
            byte[] merged = new byte[tail.length + chunk.length];
            System.arraycopy(tail, 0, merged, 0, tail.length);
            System.arraycopy(chunk, 0, merged, tail.length, chunk.length);

            List<byte[]> frames = new ArrayList<>((merged.length / frame) + 1);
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
            return frames;
        }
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

    private void dispatchUplinkFrame(byte[] frame, ChunkKind kind) {
        sendUplinkFrame(frame, kind, kind == ChunkKind.AI_SPEECH || kind == ChunkKind.LISTENER_CLIP);
    }

    private void sendUplinkFrame(byte[] frame, ChunkKind kind, boolean mixAmbient) {
        boolean fromMic = kind == ChunkKind.LOCAL_MIC;
        boolean aiSpeech = kind == ChunkKind.AI_SPEECH;
        if (!fromMic && humanTakeover) {
            // 接管期间 AI 语音不再送 SCO，也不再占用右声道。
            return;
        }
        if (mixAmbient && !muted && ambientMixer.isEnabled()) {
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
            if (aiSpeech) {
                lastAiSpeechAtMs = TurnMetrics.elapsedNowMs();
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
            uplinkQueue.addLast(new UplinkChunk(frame, sampleRate, ChunkKind.LOCAL_MIC));
            uplinkLock.notifyAll();
        }
    }

    /** 上行入队单元：AI 原始分块、本地麦克风帧、听众反馈音或淡出帧。 */
    private static final class UplinkChunk {
        final byte[] pcm;
        final int sampleRate;
        final ChunkKind kind;

        UplinkChunk(byte[] pcm, int sampleRate, ChunkKind kind) {
            this.pcm = pcm;
            this.sampleRate = sampleRate;
            this.kind = kind;
        }
    }
}
