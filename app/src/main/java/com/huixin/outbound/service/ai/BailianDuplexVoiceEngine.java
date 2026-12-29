package com.huixin.outbound.service.ai;

import android.os.Handler;
import android.os.Looper;

import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;

/**
 * 百炼全双工语音引擎：ASR + LLM + TTS 三合一。
 *
 * <p>下行：SCO 8kHz PCM → ASR 流式识别；上行：LLM 流式输出按标点切句 → TTS 流式合成 → SCO。
 * 内置软打断（VAD 触发 → 决策窗口 → ASR 文本确认）、2500ms 无首包垫场、以及弱网重连。
 */
public class BailianDuplexVoiceEngine {

    private static final String TAG = "DuplexEngine";
    private static final long FILLER_DELAY_MS = 1500L;
    private static final String FILLER_ASSET = "prompts/filler_lines.txt";
    private static final String BACKCHANNEL_ASSET = "prompts/backchannel_words.txt";
    /** 软打断决策窗口（毫秒）：VAD 触发后立即进入一层暂歇，等待 ASR 文本语义裁决。 */
    private static final long WINDOW_HIGH_MS = 320L;
    private static final long WINDOW_MID_MS = 650L;
    private static final long WINDOW_LOW_MS = 850L;
    /** 低灵敏度超时但声音仍持续时的最大滞后容错间隔（毫秒）。 */
    private static final long ACTIVE_VAD_FALLBACK_GAP_MS = 350L;
    /** 合成/推理卡死无进展超过该阈值（且未在放音）则自动解锁，避免饿死静默探测。 */
    private static final long SYNTHESIS_STALL_TIMEOUT_MS = 12_000L;
    /** 判定为实质内容的最小字数（不含标点）。 */
    private static final int SUBSTANTIVE_MIN_CHARS = 3;
    /** 附和词豁免后的冷却时间：连续附和不再反复开窗。 */
    private static final long BACKCHANNEL_COOLDOWN_MS = 1200L;
    /** 短促明确止语指令（哪怕仅 1~2 字也立即让出话权）。 */
    private static final Pattern IMMEDIATE_INTERRUPT_CUE = Pattern.compile(
            "^(?:停|停下|先停|等等|等下|等一下|等会|等会儿|打断|别说|别讲).*");

    /** 引擎事件回调（均在主线程）。 */
    public interface Listener {
        void onAsrStarted();

        void onAsrPartial(String text);

        /** AI 播报期间收到客户附和词：仅记入转写而不打断；{@code answerable} 为 true 表示可作答确认词。 */
        default void onAsrBackchannelWhileSpeaking(String text, boolean answerable) {
            onAsrBackchannelWhileSpeaking(text);
        }

        /** AI 播报期间收到客户纯附和词：仅记入转写而不打断或新开回复。 */
        default void onAsrBackchannelWhileSpeaking(String text) {
        }

        /** 客户完整语句。 */
        void onAsrFinal(String text, long beginMs, long endMs);
        /** 思考未出声期间客户继续说话，静默收回上一条未播草稿以便合并续说。 */
        default void onThinkingYieldRequested() {}
        /** AI 一句完整回复（可带显式 marker，如 {@code MARKER_FILLER}）。 */
        default void onAiSentence(String sentence, String forcedMarker) {
            onAiSentence(sentence);
        }
        /** AI 一句完整回复（附加当轮 `@plan` 推理依据摘要，供通话详情页展示）。 */
        default void onAiSentence(String sentence, String forcedMarker, String reasoning) {
            onAiSentence(sentence, forcedMarker);
        }
        /** AI 一句完整回复（用于转写与字幕）。 */
        void onAiSentence(String sentence);

        /** AI 语音 PCM（8kHz/16kHz 16-bit 单声道），交由音频层写入 SCO。 */
        void onAiAudio(byte[] pcm);

        /** 带轮次屏障的音频输出回调，支持音频通道精确隔离迟到旧音频帧。 */
        default void onAiAudio(byte[] pcm, long roundGen) {
            onAiAudio(pcm);
        }

        void onAiRoundFinished();

        void onBargeIn(BargeInSpeechTracker.InterruptedSpeech speech);

        void onError(String message);

        /** 通话运行详情：三条链路的实测延迟。 */
        void onMetrics(Metrics metrics);
    }

    /** 实测延迟指标（毫秒），用于实况页「通话运行详情」。 */
    public static final class Metrics {
        public final long asrFirstResultMs;
        public final long llmFirstTokenMs;
        public final long ttsFirstAudioMs;

        Metrics(long asrFirstResultMs, long llmFirstTokenMs, long ttsFirstAudioMs) {
            this.asrFirstResultMs = asrFirstResultMs;
            this.llmFirstTokenMs = llmFirstTokenMs;
            this.ttsFirstAudioMs = ttsFirstAudioMs;
        }
    }

    /** 音频层返回的冻结播放进度快照（避免清队列前后读写竞态）。 */
    public static final class PlaybackSnapshot {
        public final long playedMs;
        public final long submittedMs;
        public final long roundGen;

        public PlaybackSnapshot(long playedMs, long submittedMs, long roundGen) {
            this.playedMs = Math.max(0L, playedMs);
            this.submittedMs = Math.max(0L, submittedMs);
            this.roundGen = roundGen;
        }
    }

    /** 音频层提供的打断清理、轮次声学状态与听众短音注入能力。 */
    public interface AudioFlushControl {
        void flushAiPlayback();
        default void beginReplyRound() {}
        default void beginReplyRound(long roundGen) { beginReplyRound(); }
        default void resetAiRoundPlayback() {}
        default void setSoftBargeInPause(boolean paused) {}
        default PlaybackSnapshot freezeAndFlushAiPlayback() {
            long played = getPlayedAiMs();
            flushAiPlayback();
            return new PlaybackSnapshot(played, played, 0L);
        }
        default boolean isAiPlaybackActive() { return false; }
        default boolean isAiAudibleNow() { return isAiPlaybackActive(); }
        default long getPlayedAiMs() { return 0L; }
        default long getSubmittedAiMs() { return getPlayedAiMs(); }
        default long pendingUplinkMs() { return 0L; }
        default void injectListenerClip(byte[] pcm16Mono, int sampleRate) {}
        default void configureAmbientAudio(String bgAudio, int bgVolume) {}
    }

    /** 一轮回复回调。 */
    public interface ReplyCallback {
        default void onPlan(TurnPlan plan) {}

        void onComplete(String fullText);

        void onError(Throwable error);
    }

    interface UiScheduler {
        void postDelayed(Runnable runnable, long delayMs);
        void removeCallbacks(Runnable runnable);
        void clearAll();
    }

    private final BailianConfig config;
    private final OkHttpClient httpClient;
    private final Listener listener;
    private final UiScheduler scheduler;
    private final AudioEnergyVad vad;
    private final AsrSilenceGate asrSilenceGate;
    private final List<String> fillerLines = new ArrayList<>();
    /** 分级附和词表：区分纯语气词与句尾需响应的确认词。 */
    private final BargeInSpeechTracker.BackchannelWordLists backchannelLists;
    private final ListenerBackchannelController listenerBackchannel;

    private final BailianAsrClient asrClient;
    private final BailianLlmClient llmClient;
    private final BailianTtsClient ttsClient;

    private volatile AudioFlushControl audioFlushControl;
    private volatile BailianLlmClient.StreamHandle currentLlmCall;
    private volatile ReplyCallback activeReplyCallback;
    private volatile boolean audioReceived;
    private volatile boolean started;
    private volatile boolean earlyMediaAsrStarted;
    private volatile String recentAiSpokenForEcho = "";
    private volatile long lastAiEchoWindowMs;
    private final BargeInSpeechTracker speechTracker = new BargeInSpeechTracker();
    private final TurnCoalescer turnCoalescer = new TurnCoalescer();
    private final Object replyLock = new Object();
    private final java.util.concurrent.atomic.AtomicReference<String> pendingTurnReasoning =
            new java.util.concurrent.atomic.AtomicReference<>("");
    private final SpeechOutputGate speechGate;
    private volatile String currentRoundFullReply = "";
    private volatile long asrStartedAtMs;
    private volatile long requestStartedAtMs;
    private volatile long asrFirstResultMs;
    private volatile long llmFirstTokenMs;
    private volatile long ttsFirstAudioMs;
    private volatile int interruptMs = AudioEnergyVad.MEDIUM_SENSITIVITY_MS;
    private volatile long bargeInWindowMs = WINDOW_MID_MS;
    /** 低档位：仅在 ASR 确认是实质内容时才打断，窗口超时也不打断。 */
    private volatile boolean requireTextConfirm;
    private volatile boolean bargeInPending;
    private volatile long bargeInCooldownUntilMs;
    private volatile long lastBackchannelExemptedAtMs;
    private volatile long lastTimeoutBargeInAtMs;
    private volatile boolean fillerEnabled = true;
    private volatile boolean ipuActive;
    private volatile String lastAsrPartial = "";
    private volatile long currentRoundStartWallMs;
    private volatile long currentRoundFirstAudibleWallMs;
    private volatile long lastSynthesisActivityWallMs;
    private final AtomicLong roundGenSeq = new AtomicLong(0L);
    private volatile long activeReplyRoundGen;
    private final AtomicLong llmInputChars = new AtomicLong(0L);
    private final AtomicLong llmOutputChars = new AtomicLong(0L);
    private int fillerIndex;

    private final Runnable fillerRunnable = this::playFiller;

    private void playFiller() {
        if (!speechGate.isReplyInFlight() || audioReceived || fillerLines.isEmpty() || !fillerEnabled
                || ttsClient.isRoundActive() || speechGate.isTtsRoundOpen()
                || !speechGate.getDispatchedTextSnapshot().isEmpty()) {
            return;
        }
        String filler = fillerLines.get(fillerIndex % fillerLines.size());
        fillerIndex++;
        byte[] prewarmed = listenerBackchannel.getFillerClip(filler);
        AudioFlushControl control = audioFlushControl;
        if (prewarmed != null && prewarmed.length > 0 && control != null) {
            if (!speechGate.isSpeechGateOpen()) {
                return;
            }
            Logger.i(TAG, "no first packet in " + FILLER_DELAY_MS + "ms, play prewarmed filler");
            if (listener != null) {
                listener.onAiSentence(filler, com.huixin.outbound.service.call.TranscriptLine.MARKER_FILLER);
            }
            control.injectListenerClip(prewarmed, config.getTtsSampleRate());
            return;
        }
        Logger.i(TAG, "no first packet in " + FILLER_DELAY_MS + "ms, play tts filler");
        if (speechGate.isSpeechGateOpen() && listener != null) {
            listener.onAiSentence(filler, com.huixin.outbound.service.call.TranscriptLine.MARKER_FILLER);
        }
        speechGate.enqueueRawSentence(filler);
    }

    private final Runnable bargeInTimeoutRunnable = this::onBargeInWindowTimeout;

    private void onBargeInWindowTimeout() {
        if (!bargeInPending) {
            return;
        }
        boolean hasPartial = lastAsrPartial != null && !lastAsrPartial.trim().isEmpty();
        if (!hasPartial && !vad.isActivelyVoicedRecently(ACTIVE_VAD_FALLBACK_GAP_MS)) {
            Logger.i(TAG, "barge-in window timeout, quiet & no asr text -> resume playback");
            closeBargeInWindow(false);
            return;
        }
        Logger.i(TAG, requireTextConfirm
                ? "barge-in window timeout, level=low but still voiced -> barge in"
                : "barge-in window timeout, no asr text -> barge in");
        if (!hasAudibleAiPlayback() && !hasPartial) {
            Logger.i(TAG, "skip timeout barge-in: ai not yet audible and no asr text");
            closeBargeInWindow(false);
            return;
        }
        lastTimeoutBargeInAtMs = System.currentTimeMillis();
        bargeIn();
    }
    private final Runnable dispatchTurnRunnable = this::dispatchPendingTurn;

    public BailianDuplexVoiceEngine(android.content.Context context, BailianConfig config, Listener listener) {
        this.config = config;
        this.listener = listener;
        Handler h = new Handler(Looper.getMainLooper());
        this.scheduler = new UiScheduler() {
            @Override public void postDelayed(Runnable r, long delayMs) { h.postDelayed(r, delayMs); }
            @Override public void removeCallbacks(Runnable r) { h.removeCallbacks(r); }
            @Override public void clearAll() { h.removeCallbacksAndMessages(null); }
        };
        this.httpClient = BailianAsrClient.defaultHttpClient();
        this.vad = new AudioEnergyVad(config.getAsrSampleRate());
        this.asrSilenceGate = new AsrSilenceGate(config.getAsrSampleRate());
        this.asrClient = new BailianAsrClient(config, httpClient, new AsrListener());
        this.llmClient = new BailianLlmClient(config, httpClient);
        this.ttsClient = new BailianTtsClient(config, httpClient, new TtsListener());
        this.speechGate = createSpeechGate();
        this.listenerBackchannel = new ListenerBackchannelController(config, httpClient);
        this.listenerBackchannel.setDiskCacheDir(new java.io.File(context.getCacheDir(), "tts_clips"));
        this.fillerEnabled = com.huixin.outbound.data.prefs.SecurePrefsManager.get(context).isFillerEnabled();
        fillerLines.addAll(BargeInSpeechTracker.loadPromptLines(
                context, FILLER_ASSET, TAG, "load filler lines failed, filler disabled"));
        this.listenerBackchannel.setFillerPhrases(fillerLines);
        backchannelLists = BargeInSpeechTracker.loadSegmentedBackchannels(
                context, BACKCHANNEL_ASSET, TAG, "load backchannel words failed");
        Logger.i(TAG, "loaded filler=" + fillerLines.size() + " pureBc=" + backchannelLists.pureTone.size()
                + " ansBc=" + backchannelLists.answerable.size());
    }

    /** 纯 JVM 单测构造器：不触碰 Android Looper 与 assets IO。 */
    BailianDuplexVoiceEngine(BailianConfig config, Listener listener,
                             BargeInSpeechTracker.BackchannelWordLists backchannelLists,
                             List<String> fillers, UiScheduler testScheduler) {
        this.config = config;
        this.listener = listener;
        this.scheduler = testScheduler;
        this.httpClient = BailianAsrClient.defaultHttpClient();
        this.vad = new AudioEnergyVad(config.getAsrSampleRate());
        this.asrSilenceGate = new AsrSilenceGate(config.getAsrSampleRate());
        this.asrClient = new BailianAsrClient(config, httpClient, new AsrListener());
        this.llmClient = new BailianLlmClient(config, httpClient);
        this.ttsClient = new BailianTtsClient(config, httpClient, new TtsListener());
        this.speechGate = createSpeechGate();
        this.listenerBackchannel = new ListenerBackchannelController(config, httpClient);
        this.fillerLines.addAll(fillers == null ? java.util.Collections.emptyList() : fillers);
        this.listenerBackchannel.setFillerPhrases(this.fillerLines);
        this.backchannelLists = backchannelLists;
        this.started = true;
    }

    private SpeechOutputGate createSpeechGate() {
        return new SpeechOutputGate(ttsClient, speechTracker, new SpeechOutputGate.Sink() {
            @Override public void onSpeakableSentence(String sentence) {
                scheduler.removeCallbacks(fillerRunnable);
                if (listener != null) {
                    String note = pendingTurnReasoning.getAndSet("");
                    listener.onAiSentence(sentence, null, note);
                }
            }
            @Override public void onUngroundedTriggered() {
                handleUngroundedTriggered();
            }
            @Override public void notifySpeechStart() {}
        });
    }

    public void setAudioFlushControl(AudioFlushControl control) {
        this.audioFlushControl = control;
        this.speechGate.setAudioFlushControl(control);
    }

    /** 根据当前通话智能体配置 TTS 音色/人设韵律、软打断档位及 ASR 断句阈值。 */
    public void configureForAgent(android.content.Context context,
                                  com.huixin.outbound.data.db.entity.AgentEntity agent) {
        if (agent == null) {
            return;
        }
        setVoiceProfile(agent.voiceId, agent.dialect);
        setInterruptLevel(agent.interruptLevel);
        setAsrSentenceSilenceMs(
                com.huixin.outbound.data.prefs.SecurePrefsManager.get(context)
                        .getAsrSentenceSilenceMs(agent.interruptLevel));
        AudioFlushControl control = audioFlushControl;
        if (control != null) {
            control.configureAmbientAudio(agent.bgAudio, agent.bgVolume);
        }
    }

    /** 绑定智能体人设音色与方言韵律指令，避免 TTS 使用僵硬静态全局参数。 */
    public void setVoiceProfile(String voiceId, String dialect) {
        String trimmed = voiceId == null ? "" : voiceId.trim();
        String resolvedVoice = trimmed.isEmpty()
                ? ""
                : TtsVoiceCatalog.resolveApiVoice(trimmed, config.getTtsModel());
        String instruction = TtsVoiceCatalog.buildPersonaInstruction(trimmed, dialect);
        ttsClient.setVoiceProfile(resolvedVoice, instruction);
        listenerBackchannel.updateCallSeed(ttsClient.getCallSeed());
        listenerBackchannel.updateVoiceProfile(resolvedVoice, instruction);
        Logger.i(TAG, "tts voice profile: selected=" + trimmed
                + " resolved=" + resolvedVoice + " dialect=" + dialect);
    }

    /** 通话进行中在客户长句表达期注入同音色听众“嗯/对”短反馈（由会话层按开场态门控）。 */
    public void maybePlayListenerBackchannel(String partialText, boolean openingPending) {
        listenerBackchannel.onCustomerPartial(partialText, isSpeaking(), openingPending, audioFlushControl);
    }

    ListenerBackchannelController getListenerBackchannelControllerForTest() {
        return listenerBackchannel;
    }

    public void setRoundProsody(float rate, float pitch, String sceneInstruction) {
        ttsClient.setRoundProsody(rate, pitch, sceneInstruction);
    }

    /**
     * 打断灵敏度：高 200ms / 中 350ms / 低 500ms（低档位还需 ASR 文本确认是实质内容才打断）。
     */
    public void setInterruptLevel(String level) {
        int ms = AudioEnergyVad.thresholdMsOf(level);
        this.interruptMs = ms;
        boolean low = level != null && level.startsWith("低");
        this.requireTextConfirm = low;
        this.bargeInWindowMs = low ? WINDOW_LOW_MS
                : (level != null && level.startsWith("高") ? WINDOW_HIGH_MS : WINDOW_MID_MS);
        Logger.i(TAG, "interrupt level=" + level + " thresholdMs=" + ms
                + " windowMs=" + bargeInWindowMs + " requireText=" + requireTextConfirm);
    }

    /** ASR 断句静音阈值（毫秒），与打断灵敏度配套调优。 */
    public void setAsrSentenceSilenceMs(int ms) {
        asrClient.setMaxSentenceSilenceMs(ms);
    }

    /** 拨号振铃阶段仅预开 ASR 识别通道，用于捕获 VoLTE SIP 183 早媒体空号/停机/忙音公告。 */
    public void startEarlyMediaAsrOnly() {
        if (started || earlyMediaAsrStarted || !config.isConfigured()) {
            return;
        }
        earlyMediaAsrStarted = true;
        asrClient.start();
    }

    public boolean hasEarlyMediaAsr() {
        return earlyMediaAsrStarted;
    }

    public void start() {
        if (started) {
            return;
        }
        started = true;
        llmInputChars.set(0L);
        llmOutputChars.set(0L);
        ttsClient.resetUsageStats();
        int callSeed = ttsClient.resetCallSeed();
        listenerBackchannel.resetCall(callSeed);
        asrSilenceGate.reset();
        if (!earlyMediaAsrStarted) {
            asrClient.start();
        }
        earlyMediaAsrStarted = false;
        ttsClient.connect();
        listenerBackchannel.prewarmIfConfigured();
    }

    public void stop() {
        started = false;
        earlyMediaAsrStarted = false;
        ipuActive = false;
        recentAiSpokenForEcho = "";
        lastAiEchoWindowMs = 0L;
        TurnMetrics.reset();
        listenerBackchannel.stop();
        if (asrSilenceGate.getForwardedFrames() + asrSilenceGate.getSkippedFrames() > 0L) {
            Logger.i(TAG, "asr silence gate forwarded=" + asrSilenceGate.getForwardedFrames()
                    + " skipped=" + asrSilenceGate.getSkippedFrames()
                    + " saved=" + asrSilenceGate.savedPercent() + "%");
        }
        asrSilenceGate.reset();
        scheduler.removeCallbacks(dispatchTurnRunnable);
        turnCoalescer.reset();
        cancelReply();
        asrClient.stop();
        ttsClient.close();
    }

    public boolean isStarted() { return started; }
    public boolean hasPendingTurn() { return turnCoalescer.hasPending(); }

    /** 闸门仍关闭且缓存有未播句子时返回 true，说明主回复还未放音。 */
    public boolean hasBufferedGatedSpeech() {
        return speechGate.hasBufferedGatedSpeech();
    }

    /** 合成或播报闸门是否仍在等待本轮语音结束（供挂断编排等待 TTS 完成）。 */
    public boolean isSynthesisPending() {
        return speechGate.isReplyInFlight() || ttsClient.isRoundActive() || hasBufferedGatedSpeech();
    }

    /** 若合成/门控链路在无放音情况下长时间卡死，主动取消并解卡，防止静默计时永不触发。 */
    public boolean recoverStalledSynthesisIfNeeded() {
        return recoverStalledSynthesisIfNeeded(SYNTHESIS_STALL_TIMEOUT_MS);
    }

    boolean recoverStalledSynthesisIfNeeded(long stallTimeoutMs) {
        if (!isSynthesisPending()) {
            return false;
        }
        AudioFlushControl control = audioFlushControl;
        if (control != null && control.isAiPlaybackActive()) {
            return false;
        }
        long lastAct = lastSynthesisActivityWallMs;
        if (lastAct <= 0L || (TurnMetrics.elapsedNowMs() - lastAct) < stallTimeoutMs) {
            return false;
        }
        Logger.w(TAG, "synthesis stalled for " + (TurnMetrics.elapsedNowMs() - lastAct) + "ms, reset round");
        cancelReply();
        speechGate.setSpeechGate(true);
        return true;
    }

    /** AI 当前是否在播报（含底层 SCO 队列仍在放音的尾音窗口，供 VAD 持续检测打断）。 */
    public boolean isSpeaking() {
        return isSynthesisPending() || (audioFlushControl != null && audioFlushControl.isAiPlaybackActive());
    }

    private boolean hasAudibleAiPlayback() {
        AudioFlushControl control = audioFlushControl;
        return control != null && control.isAiAudibleNow();
    }

    /** 推送一帧下行音频（客户声音；也兼容振铃早媒体仅开 ASR 识别通道）。 */
    public void pushDownlinkAudio(byte[] pcmFrame) {
        if (pcmFrame == null || pcmFrame.length == 0) {
            return;
        }
        if (!started) {
            if (earlyMediaAsrStarted) {
                asrClient.sendAudio(pcmFrame);
            }
            return;
        }
        List<byte[]> framesToSend = asrSilenceGate.filter(
                pcmFrame, vad.effectiveThreshold(), TurnMetrics.elapsedNowMs());
        for (byte[] frame : framesToSend) {
            asrClient.sendAudio(frame);
        }
        if (!hasAudibleAiPlayback()) {
            // AI 尚未真正出声前只跟踪线路底噪，避免背景童声/杂音在 0ms 出声前误掐未播回复；
            // 若客户此时真在连续说话，由 ASR partial/final 触发 tryYieldBeforeAudibleSpeech 优雅让渡。
            vad.onIdleFrame(pcmFrame);
            return;
        }
        if (interruptMs <= 0 || bargeInPending || System.currentTimeMillis() < bargeInCooldownUntilMs) {
            return;
        }
        if (vad.onFrame(pcmFrame, interruptMs)) {
            openBargeInWindow();
        }
    }

    /** 第一级打断（声音感知）：VAD 命中后先暂歇播报让出听觉空间，等待 ASR 二级语义裁决。 */
    private void openBargeInWindow() {
        bargeInPending = true;
        AudioFlushControl control = audioFlushControl;
        if (control != null) {
            control.setSoftBargeInPause(true);
        }
        scheduler.removeCallbacks(bargeInTimeoutRunnable);
        scheduler.postDelayed(bargeInTimeoutRunnable, bargeInWindowMs);
        Logger.i(TAG, "vad triggered, stage-1 pause & open barge-in window " + bargeInWindowMs + "ms");
    }

    /** 关闭决策窗口并恢复暂歇播放；{@code cooldown} 为 true 时进入附和词冷却，避免连续附和反复开窗。 */
    private void closeBargeInWindow(boolean cooldown) {
        bargeInPending = false;
        scheduler.removeCallbacks(bargeInTimeoutRunnable);
        vad.reset();
        AudioFlushControl control = audioFlushControl;
        if (control != null) {
            control.setSoftBargeInPause(false);
        }
        if (cooldown) {
            long window = bargeInWindowMs;
            bargeInCooldownUntilMs = System.currentTimeMillis()
                    + Math.min(BACKCHANNEL_COOLDOWN_MS, window * 2L);
        }
    }

    /** 第二级/第三级软打断语义裁决：反问/停顿指令/实质表达立即打断；纯附和词豁免并恢复播报。 */
    private void decideBargeIn(String text, boolean sentenceEnd) {
        if (!bargeInPending) {
            return;
        }
        if (BargeInSpeechTracker.hasQuestionPunctuation(text)) {
            Logger.i(TAG, "barge-in confirmed by question tone: " + text);
            lastTimeoutBargeInAtMs = 0L;
            bargeIn();
            return;
        }
        String normalized = BargeInSpeechTracker.normalizeForBargeIn(text);
        if (normalized.isEmpty()) {
            return;
        }
        if (IMMEDIATE_INTERRUPT_CUE.matcher(normalized).matches()) {
            Logger.i(TAG, "barge-in confirmed by stop cue: " + normalized);
            lastTimeoutBargeInAtMs = 0L;
            bargeIn();
            return;
        }
        if (isWithinAiEchoWindow() && isLikelyAcousticEcho(normalized, recentAiTextSnapshot())) {
            Logger.i(TAG, "barge-in ignored, likely acoustic echo: " + normalized);
            closeBargeInWindow(false);
            return;
        }
        if (BargeInSpeechTracker.isBackchannel(backchannelLists.combined, normalized)) {
            Logger.i(TAG, "barge-in exempted, backchannel & resume: " + normalized);
            lastBackchannelExemptedAtMs = System.currentTimeMillis();
            closeBargeInWindow(true);
            return;
        }
        if (sentenceEnd || normalized.length() >= SUBSTANTIVE_MIN_CHARS) {
            Logger.i(TAG, "barge-in confirmed by asr: " + normalized);
            lastTimeoutBargeInAtMs = 0L;
            bargeIn();
        }
    }

    /** 刚因超短声响超时打断且随后识别为纯附和词（如“嗯/哦”）时返回 true，供编排器自然续接本阶段问题。 */
    public boolean consumeRecentTimeoutBackchannel(String text) {
        long at = lastTimeoutBargeInAtMs;
        if (at <= 0L || System.currentTimeMillis() - at > 2500L) {
            return false;
        }
        String norm = BargeInSpeechTracker.normalizeForBargeIn(text);
        if (BargeInSpeechTracker.isBackchannel(backchannelLists.pureTone, norm)) {
            lastTimeoutBargeInAtMs = 0L;
            return true;
        }
        return false;
    }

    public void setUngroundedFactGuard(boolean enabled) {
        speechGate.setUngroundedFactGuard(enabled);
    }

    public String consumeGuardedFallbackReply() {
        return speechGate.consumeGuardedFallbackReply();
    }

    private void handleUngroundedTriggered() {
        Logger.w(TAG, "blocked ungrounded commitment in no-RAG turn");
        ReplyCallback cb;
        synchronized (replyLock) {
            cb = activeReplyCallback;
            cancelAndFlushReply();
        }
        speakFixed(UngroundedReplyGuard.SAFE_FALLBACK);
        if (cb != null) {
            cb.onComplete(UngroundedReplyGuard.SAFE_FALLBACK);
        }
    }

    /**
     * 请求一轮 AI 回复：流式生成、按标点切句、边出边播（带唯一 roundGen 轮次屏障）。
     */
    public void requestReply(List<BailianLlmClient.Message> messages, ReplyCallback callback) {
        requestReply(messages, 0, callback);
    }

    /** 请求一轮 AI 回复，支持按场景进一步收窄本轮最大生成长度。 */
    public void requestReply(List<BailianLlmClient.Message> messages, int maxTokensOverride,
                             ReplyCallback callback) {
        requestReply(messages, maxTokensOverride, false, callback);
    }

    /**
     * 请求一轮 AI 回复（可选启用 Think-First `@plan{...}>>>` 流式思维头剥离与动作回调）。
     */
    public void requestReply(List<BailianLlmClient.Message> messages, int maxTokensOverride,
                             boolean useThinkPlan, ReplyCallback callback) {
        final long gen;
        final int effectiveMaxTokens;
        final StringBuilder spokenBuffer = new StringBuilder();
        synchronized (replyLock) {
            cancelReply();
            gen = roundGenSeq.incrementAndGet();
            activeReplyRoundGen = gen;
            speechGate.startReplyRound(gen);
            currentRoundFullReply = "";
            currentRoundStartWallMs = TurnMetrics.elapsedNowMs();
            lastSynthesisActivityWallMs = currentRoundStartWallMs;
            currentRoundFirstAudibleWallMs = 0L;
            activeReplyCallback = callback;
            audioReceived = false;
            requestStartedAtMs = System.currentTimeMillis();
            llmFirstTokenMs = 0L;
            ttsFirstAudioMs = 0L;
            llmInputChars.addAndGet(countMessageChars(messages));
            scheduler.postDelayed(fillerRunnable, FILLER_DELAY_MS);
            int cfgTokens = config.getLlmMaxTokens();
            int baseTokens = maxTokensOverride > 0 ? Math.min(cfgTokens, maxTokensOverride) : cfgTokens;
            effectiveMaxTokens = useThinkPlan ? Math.max(baseTokens + 55, 150) : baseTokens;
        }
        streamReplyAttempt(messages, effectiveMaxTokens, useThinkPlan, gen, spokenBuffer, callback, false);
    }

    private void streamReplyAttempt(List<BailianLlmClient.Message> messages, int effectiveMaxTokens,
                                    boolean useThinkPlan, long gen, StringBuilder spokenBuffer,
                                    ReplyCallback callback, boolean retriedPlanEmpty) {
        final ThinkingStreamFilter thinkFilter = new ThinkingStreamFilter(useThinkPlan,
                new ThinkingStreamFilter.Listener() {
                    @Override
                    public void onPlan(TurnPlan plan) {
                        if (gen != activeReplyRoundGen || !speechGate.isReplyInFlight()
                                || speechGate.isUngroundedTripped()) {
                            return;
                        }
                        if (plan != null) {
                            String uiBadge = plan.formatUiBadge();
                            if (!uiBadge.isEmpty()) {
                                pendingTurnReasoning.set(uiBadge);
                            }
                            if (callback != null) {
                                callback.onPlan(plan);
                            }
                        }
                    }

                    @Override
                    public void onSpokenDelta(String spokenDelta) {
                        if (gen != activeReplyRoundGen || !speechGate.isReplyInFlight()
                                || speechGate.isUngroundedTripped()) {
                            return;
                        }
                        spokenBuffer.append(spokenDelta);
                        speechGate.consumeDelta(spokenDelta);
                    }
                });
        currentLlmCall = llmClient.stream(messages, config.getLlmTemperature(), effectiveMaxTokens,
                new BailianLlmClient.Callback() {
                    @Override
                    public void onToken(String delta) {
                        if (gen != activeReplyRoundGen || !speechGate.isReplyInFlight()
                                || speechGate.isUngroundedTripped()) {
                            return;
                        }
                        if (delta != null) {
                            llmOutputChars.addAndGet(delta.length());
                        }
                        lastSynthesisActivityWallMs = TurnMetrics.elapsedNowMs();
                        if (llmFirstTokenMs <= 0L) {
                            llmFirstTokenMs = System.currentTimeMillis() - requestStartedAtMs;
                            publishMetrics();
                        }
                        thinkFilter.onDelta(delta);
                    }

                    @Override
                    public void onComplete(String fullText) {
                        if (gen != activeReplyRoundGen || speechGate.isUngroundedTripped()
                                || !speechGate.isReplyInFlight()) {
                            return;
                        }
                        thinkFilter.finish();
                        if (gen != activeReplyRoundGen || speechGate.isUngroundedTripped()
                                || !speechGate.isReplyInFlight()) {
                            return;
                        }
                        String cleanFull = useThinkPlan
                                ? (spokenBuffer.length() > 0 ? spokenBuffer.toString().trim()
                                        : TurnPlan.stripHeader(fullText))
                                : (fullText == null ? "" : fullText.trim());
                        if (useThinkPlan && cleanFull.isEmpty() && !retriedPlanEmpty) {
                            synchronized (replyLock) {
                                if (gen != activeReplyRoundGen || !speechGate.isReplyInFlight()
                                        || speechGate.isUngroundedTripped()) {
                                    return;
                                }
                            }
                            Logger.w(TAG, "llm emitted @plan header without spoken body, retrying direct speech once");
                            List<BailianLlmClient.Message> retryMessages = new ArrayList<>(messages);
                            retryMessages.add(BailianLlmClient.Message.system(
                                    "刚才仅生成了思维头未输出正文，现在请直接输出1~2句自然口语回复，不要再写@plan或>>>。"));
                            llmInputChars.addAndGet(countMessageChars(retryMessages));
                            streamReplyAttempt(retryMessages, effectiveMaxTokens, false, gen,
                                    spokenBuffer, callback, true);
                            return;
                        }
                        speechGate.flushTail();
                        if (gen != activeReplyRoundGen || speechGate.isUngroundedTripped()) {
                            return;
                        }
                        scheduler.removeCallbacks(fillerRunnable);
                        lastSynthesisActivityWallMs = TurnMetrics.elapsedNowMs();
                        currentRoundFullReply = cleanFull;
                        speechGate.finishReplyStream();
                        ReplyCallback cb = activeReplyCallback;
                        activeReplyCallback = null;
                        if (cb != null) {
                            cb.onComplete(cleanFull);
                        }
                    }

                    @Override
                    public void onError(Throwable error) {
                        if (gen != activeReplyRoundGen || speechGate.isUngroundedTripped()) {
                            return;
                        }
                        scheduler.removeCallbacks(fillerRunnable);
                        String spokenPrefix = speechGate.getDispatchedTextSnapshot();
                        speechGate.onLlmFailed();
                        ReplyCallback cb = activeReplyCallback;
                        activeReplyCallback = null;
                        if (error instanceof BailianLlmClient.StreamInterruptedException
                                && !spokenPrefix.isEmpty()) {
                            Logger.w(TAG, "llm stream dropped mid-reply, commit spoken prefix len="
                                    + spokenPrefix.length());
                            currentRoundFullReply = spokenPrefix;
                            if (cb != null) {
                                cb.onComplete(spokenPrefix);
                            }
                            return;
                        }
                        if (cb != null) {
                            cb.onError(error);
                        }
                        if (listener != null) {
                            listener.onError(error == null ? "对话生成失败" : error.getMessage());
                        }
                    }
                });
    }

    /** 取消当前回复与播报（打断 / 挂断）。 */
    public void cancelReply() {
        BailianLlmClient.StreamHandle handle;
        synchronized (replyLock) {
            activeReplyRoundGen = 0L;
            lastSynthesisActivityWallMs = 0L;
            activeReplyCallback = null;
            lastAsrPartial = "";
            pendingTurnReasoning.set("");
            scheduler.removeCallbacks(fillerRunnable);
            closeBargeInWindow(false);
            handle = currentLlmCall;
            currentLlmCall = null;
            speechGate.cancelAndClear();
        }
        if (handle != null) handle.cancel();
    }

    /** 意图拦截切换回复：取消当前 LLM/TTS 并清空已缓冲播放，但不触发“客户插话”事件。 */
    public void cancelAndFlushReply() {
        currentRoundFullReply = "";
        cancelReply();
        AudioFlushControl control = audioFlushControl;
        if (control != null) control.flushAiPlayback();
    }

    private void scheduleTurnDispatch(long delayMs) {
        scheduler.removeCallbacks(dispatchTurnRunnable);
        scheduler.postDelayed(dispatchTurnRunnable, Math.max(0L, delayMs));
    }

    private void dispatchPendingTurn() {
        if (!started) return;
        TurnCoalescer.CoalescedTurn turn = turnCoalescer.consumePendingForDispatch();
        if (turn != null) {
            armTurnMetricsFromEndMs(turn.endMs);
            if (listener != null) listener.onAsrFinal(turn.text, turn.beginMs, turn.endMs);
        }
    }

    private void armTurnMetricsFromEndMs(long endMs) {
        long origin = asrClient.getStreamOriginWallMs();
        if (origin > 0L && endMs > 0L) TurnMetrics.onCustomerIpuEndAt(origin + endMs);
        else TurnMetrics.onCustomerIpuEnd();
    }

    private boolean tryYieldBeforeAudibleSpeech(String normalized) {
        if (hasAudibleAiPlayback()) return false;
        boolean aiThinkingUnplayed = speechGate.isReplyInFlight() || speechGate.isTtsRoundOpen()
                || hasBufferedGatedSpeech() || turnCoalescer.hasReclaimableDispatched();
        if (!aiThinkingUnplayed || normalized == null || normalized.isEmpty()) return false;
        boolean reclaimed = turnCoalescer.reclaimDispatchedForContinuation();
        if (!reclaimed) return false;
        cancelAndFlushReply();
        speechGate.setSpeechGate(true);
        if (listener != null) listener.onThinkingYieldRequested();
        Logger.i(TAG, "yield unplayed reply for continued speech: " + normalized);
        return true;
    }

    /** 第三级触发正式打断：立即失效旧轮次，原子冻结播放双进度并快照定位后取消 LLM/TTS。 */
    public void bargeIn() {
        Logger.i(TAG, "barge-in triggered");
        activeReplyRoundGen = 0L;
        scheduler.removeCallbacks(dispatchTurnRunnable);
        turnCoalescer.reset();
        AudioFlushControl control = audioFlushControl;
        PlaybackSnapshot frozen = control != null
                ? control.freezeAndFlushAiPlayback()
                : new PlaybackSnapshot(0L, 0L, 0L);
        BargeInSpeechTracker.InterruptedSpeech interrupted = speechTracker.snapshotOnBargeIn(
                frozen.playedMs, frozen.submittedMs, currentRoundFullReply, speechGate.collectPendingTextSnapshot());
        currentRoundFullReply = "";
        String partialForAck = lastAsrPartial;
        lastAsrPartial = "";
        cancelReply();
        if (interrupted != null && interrupted.anythingSpoken) {
            listenerBackchannel.onAudibleBargeIn(control, partialForAck);
        }
        if (listener != null) listener.onBargeIn(interrupted);
    }

    public void setSpeechGate(boolean open) {
        speechGate.setSpeechGate(open);
    }

    private void publishMetrics() {
        if (listener != null) {
            listener.onMetrics(new Metrics(asrFirstResultMs, llmFirstTokenMs, ttsFirstAudioMs));
        }
    }

    // ---------------- 子客户端回调 ----------------

    private final class AsrListener implements BailianAsrClient.Listener {

        @Override
        public void onStarted() {
            asrStartedAtMs = System.currentTimeMillis();
            asrFirstResultMs = 0L;
            ipuActive = false;
            TurnMetrics.reset();
            if (listener != null) listener.onAsrStarted();
        }

        @Override
        public void onPartial(String text) {
            markAsrFirstResult();
            lastAsrPartial = text == null ? "" : text.trim();
            if (!started) {
                if (listener != null) listener.onAsrPartial(text);
                return;
            }
            String norm = BargeInSpeechTracker.normalizeForBargeIn(text);
            if (!norm.isEmpty() && !IMMEDIATE_INTERRUPT_CUE.matcher(norm).matches()
                    && isWithinAiEchoWindow() && isLikelyAcousticEcho(norm, recentAiTextSnapshot())) {
                return;
            }
            if (!norm.isEmpty() && !ipuActive) {
                ipuActive = true;
                TurnMetrics.onCustomerIpuStart();
            }
            boolean backchannelWord = BargeInSpeechTracker.isBackchannel(backchannelLists.combined, norm);
            boolean aiAudible = hasAudibleAiPlayback();
            if (!norm.isEmpty() && (!backchannelWord || !aiAudible)) {
                if (turnCoalescer.hasPending()) {
                    turnCoalescer.notePartialActivity();
                    scheduleTurnDispatch(TurnCoalescer.PARTIAL_EXTEND_DELAY_MS);
                } else if (tryYieldBeforeAudibleSpeech(norm)) {
                    scheduleTurnDispatch(TurnCoalescer.PARTIAL_EXTEND_DELAY_MS);
                }
            }
            decideBargeIn(text, false);
            if (listener != null) listener.onAsrPartial(text);
        }

        @Override
        public void onFinal(String text, long beginMs, long endMs) {
            markAsrFirstResult();
            ipuActive = false;
            lastAsrPartial = "";
            if (!started) {
                if (listener != null) listener.onAsrFinal(text, beginMs, endMs);
                return;
            }
            listenerBackchannel.resetUtterance();
            String normalized = BargeInSpeechTracker.normalizeForBargeIn(text);
            if (!normalized.isEmpty() && !IMMEDIATE_INTERRUPT_CUE.matcher(normalized).matches()
                    && isWithinAiEchoWindow() && isLikelyAcousticEcho(normalized, recentAiTextSnapshot())) {
                Logger.i(TAG, "ignore probable acoustic echo final: " + text);
                closeBargeInWindow(false);
                TurnMetrics.disarm();
                return;
            }
            BargeInSpeechTracker.BackchannelKind bcKind =
                    BargeInSpeechTracker.classifyBackchannelRaw(backchannelLists, text);
            long sinceExemptMs = System.currentTimeMillis() - lastBackchannelExemptedAtMs;
            boolean aiAudible = hasAudibleAiPlayback();
            boolean midSpeech = aiAudible && (audioFlushControl == null || audioFlushControl.pendingUplinkMs() >= 350L);
            boolean swallowBc = (bcKind == BargeInSpeechTracker.BackchannelKind.PURE_TONE
                    && (aiAudible || (sinceExemptMs >= 0L && sinceExemptMs < 2500L)))
                    || (bcKind == BargeInSpeechTracker.BackchannelKind.ANSWERABLE && midSpeech);
            if (swallowBc) {
                Logger.i(TAG, "ignore backchannel final while ai speaking: " + text);
                closeBargeInWindow(true);
                TurnMetrics.disarm();
                if (listener != null) {
                    listener.onAsrBackchannelWhileSpeaking(text,
                            bcKind == BargeInSpeechTracker.BackchannelKind.ANSWERABLE);
                }
                return;
            }
            boolean pureBc = bcKind != BargeInSpeechTracker.BackchannelKind.NONE;
            long origin = asrClient.getStreamOriginWallMs();
            long uttEndWall = (origin > 0L && endMs > 0L) ? (origin + endMs) : 0L;
            long roundAudioWall = currentRoundFirstAudibleWallMs > 0L
                    ? currentRoundFirstAudibleWallMs : currentRoundStartWallMs;
            boolean occurredDuringAiSpeech = uttEndWall > 0L && roundAudioWall > 0L
                    && uttEndWall >= roundAudioWall - 80L;
            boolean allowFinalBargeIn = interruptMs > 0
                    && (!requireTextConfirm || normalized.length() >= SUBSTANTIVE_MIN_CHARS)
                    && (bargeInPending || occurredDuringAiSpeech);
            if ((speechGate.isReplyInFlight() || speechGate.isTtsRoundOpen() || isSpeaking()) && !pureBc) {
                if (!aiAudible) {
                    tryYieldBeforeAudibleSpeech(normalized);
                } else if (bargeInPending) {
                    decideBargeIn(text, true);
                } else if (!normalized.isEmpty() && allowFinalBargeIn) {
                    Logger.i(TAG, "barge-in triggered on final while ai playing: " + normalized);
                    bargeIn();
                }
            } else {
                decideBargeIn(text, true);
            }
            long delayMs = turnCoalescer.appendFinal(text, beginMs, endMs);
            if (delayMs > 0L) scheduleTurnDispatch(delayMs);
        }

        private void markAsrFirstResult() {
            if (asrFirstResultMs <= 0L && asrStartedAtMs > 0L) {
                asrFirstResultMs = System.currentTimeMillis() - asrStartedAtMs;
                publishMetrics();
            }
        }

        @Override
        public void onError(String message) { if (listener != null) listener.onError(message); }

        @Override
        public void onClosed() { Logger.i(TAG, "asr closed"); }
    }

    private final class TtsListener implements BailianTtsClient.Listener {

        @Override public void onRoundStarted(String taskId) { Logger.i(TAG, "tts round started: " + taskId); }

        @Override
        public void onAudio(byte[] pcm) {
            onAudio(pcm, activeReplyRoundGen);
        }

        @Override
        public void onAudio(byte[] pcm, long roundGen) {
            if (roundGen > 0L && roundGen != activeReplyRoundGen) {
                return;
            }
            audioReceived = true;
            lastAiEchoWindowMs = System.currentTimeMillis() + 450L;
            lastSynthesisActivityWallMs = TurnMetrics.elapsedNowMs();
            if (currentRoundFirstAudibleWallMs <= 0L) {
                currentRoundFirstAudibleWallMs = TurnMetrics.elapsedNowMs();
            }
            scheduler.removeCallbacks(fillerRunnable);
            if (pcm != null) {
                speechTracker.onAudioReceived(pcm.length, config.getTtsSampleRate(), roundGen);
                long chunkMs = (pcm.length * 1000L) / (Math.max(8000, config.getTtsSampleRate()) * 2L);
                speechTracker.onAudioSubmitted(chunkMs, roundGen);
            }
            if (ttsFirstAudioMs <= 0L && requestStartedAtMs > 0L) {
                ttsFirstAudioMs = System.currentTimeMillis() - requestStartedAtMs;
                publishMetrics();
            }
            if (listener != null) listener.onAiAudio(pcm, roundGen);
            if (hasAudibleAiPlayback()) turnCoalescer.clearReclaimableDispatched();
        }

        @Override public void onSentenceBegin(String text) {}
        @Override public void onSentenceBegin(String text, long streamOffsetMs, long roundGen) {
            if (roundGen > 0L && roundGen != activeReplyRoundGen) {
                return;
            }
            speechTracker.onSentenceBegin(text, streamOffsetMs, roundGen);
        }

        @Override public void onSentenceEnd(String text) {}
        @Override public void onSentenceEnd(String text, long streamOffsetMs,
                                            List<BailianTtsClient.WordTimestamp> words, long roundGen) {
            if (roundGen > 0L && roundGen != activeReplyRoundGen) {
                return;
            }
            speechTracker.onSentenceEnd(text, streamOffsetMs, words, roundGen);
        }

        @Override
        public void onRoundFinished() {
            speechTracker.onTtsFinished();
            if (listener != null) listener.onAiRoundFinished();
        }

        @Override
        public void onError(String message) {
            scheduler.removeCallbacks(fillerRunnable);
            BailianLlmClient.StreamHandle handle = currentLlmCall;
            currentLlmCall = null;
            if (handle != null) handle.cancel();
            speechGate.onTtsErrored();
            ReplyCallback cb = activeReplyCallback;
            activeReplyCallback = null;
            if (cb != null) {
                cb.onError(new IllegalStateException(message == null ? "语音合成失败" : message));
            }
            if (listener != null) listener.onError(message);
        }
    }

    /** 供编排层复用的 LLM 单次非流式调用（意图分类，不重连以免阻塞实时对话）。 */
    public void completeOnce(List<BailianLlmClient.Message> messages, float temperature, int maxTokens,
                             BailianLlmClient.Callback callback) {
        llmInputChars.addAndGet(countMessageChars(messages));
        llmClient.completeOnce(messages, temperature, maxTokens, new BailianLlmClient.Callback() {
            @Override
            public void onToken(String delta) {
                if (callback != null) callback.onToken(delta);
            }

            @Override
            public void onComplete(String fullText) {
                if (fullText != null) llmOutputChars.addAndGet(fullText.length());
                if (callback != null) callback.onComplete(fullText);
            }

            @Override
            public void onError(Throwable error) {
                if (callback != null) callback.onError(error);
            }
        });
    }

    /** 返回当前通话累计消耗字符快照：[llmInputChars, llmOutputChars, ttsInputChars]。 */
    public long[] getUsageStats() {
        return new long[]{llmInputChars.get(), llmOutputChars.get(), ttsClient.getTotalCharsSent()};
    }

    /** 返回本通实际活跃 ASR 识别时长（秒），用于早媒体等计费估算。 */
    public int getActiveAsrSeconds() {
        return asrClient.getActiveAsrSeconds();
    }

    private static long countMessageChars(List<BailianLlmClient.Message> messages) {
        if (messages == null) return 0L;
        long total = 0L;
        for (BailianLlmClient.Message msg : messages) {
            if (msg != null && msg.content != null) {
                total += msg.content.length();
            }
        }
        return total;
    }

    /** 一次性播报固定文本（开场白、垫场、礼貌收尾），统一走文本净化、轮次隔离与字幕回调。 */
    public void speakFixed(String text) {
        if (text == null || text.trim().isEmpty()) return;
        long gen = roundGenSeq.incrementAndGet();
        activeReplyRoundGen = gen;
        AudioFlushControl control = audioFlushControl;
        if (control != null) control.beginReplyRound(gen);
        currentRoundStartWallMs = TurnMetrics.elapsedNowMs();
        lastSynthesisActivityWallMs = currentRoundStartWallMs;
        currentRoundFirstAudibleWallMs = 0L;
        currentRoundFullReply = TtsTextSanitizer.sanitize(text);
        recentAiSpokenForEcho = currentRoundFullReply;
        lastAiEchoWindowMs = System.currentTimeMillis() + 600L;
        speechGate.speakFixed(text, gen);
    }

    private boolean isWithinAiEchoWindow() {
        return hasAudibleAiPlayback() || System.currentTimeMillis() <= lastAiEchoWindowMs;
    }

    private String recentAiTextSnapshot() {
        String current = currentRoundFullReply;
        if (current != null && !current.isEmpty()) {
            return current;
        }
        return recentAiSpokenForEcho;
    }

    /** 比对 ASR 文本与 AI 刚播报内容，识别免提/线路耦合引起的上行回声自打断。 */
    static boolean isLikelyAcousticEcho(String asrText, String aiText) {
        String normAsr = BargeInSpeechTracker.normalizeForBargeIn(asrText);
        String normAi = BargeInSpeechTracker.normalizeForBargeIn(aiText);
        if (normAsr.length() < 4 || normAi.length() < 4) {
            return false;
        }
        if (normAi.contains(normAsr)) {
            return true;
        }
        if (normAsr.length() > normAi.length() + 4) {
            return false;
        }
        int matchedBigrams = 0;
        int totalBigrams = normAsr.length() - 1;
        if (totalBigrams <= 0) {
            return false;
        }
        for (int i = 0; i < totalBigrams; i++) {
            String bi = normAsr.substring(i, i + 2);
            if (normAi.contains(bi)) {
                matchedBigrams++;
            }
        }
        return (matchedBigrams * 1.0d / totalBigrams) >= 0.72d;
    }

    long getActiveReplyRoundGenForTest() {
        return activeReplyRoundGen;
    }

    void setActiveReplyRoundGenForTest(long gen) {
        activeReplyRoundGen = gen;
        if (gen > roundGenSeq.get()) {
            roundGenSeq.set(gen);
        }
        speechTracker.beginRound(gen);
    }

    void deliverTtsAudioForTest(byte[] pcm, long roundGen) {
        new TtsListener().onAudio(pcm, roundGen);
    }

    void onDownlinkVadFrameForTest(byte[] pcmFrame) {
        pushDownlinkAudio(pcmFrame);
    }

    void clearBargeInCooldownForTest() {
        bargeInCooldownUntilMs = 0L;
        lastBackchannelExemptedAtMs = 0L;
    }

    /** 供纯 JVM 单测直驱 ASR final / TurnCoalescer 分派链路。 */
    void onAsrFinalForTest(String text, long beginMs, long endMs) {
        new AsrListener().onFinal(text, beginMs, endMs);
    }

    void flushPendingTurnForTest() {
        scheduler.removeCallbacks(dispatchTurnRunnable);
        dispatchPendingTurn();
    }

    boolean hasAudibleAiPlaybackForTest() {
        return hasAudibleAiPlayback();
    }

    public boolean isConfigured() { return config.isConfigured(); }
    public boolean isAsrTaskStarted() { return asrClient.isTaskStarted(); }
    public void finishAsrTask() { asrClient.finishTask(); }
    public void release() { stop(); scheduler.clearAll(); }
}
