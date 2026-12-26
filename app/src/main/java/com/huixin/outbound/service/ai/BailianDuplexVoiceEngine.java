package com.huixin.outbound.service.ai;

import android.os.Handler;
import android.os.Looper;

import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.List;

import okhttp3.OkHttpClient;

/**
 * 百炼全双工语音引擎：ASR + LLM + TTS 三合一。
 *
 * <p>下行：SCO 8kHz PCM → ASR 流式识别；上行：LLM 流式输出按标点切句 → TTS 流式合成 → SCO。
 * 内置软打断（VAD 触发 → 决策窗口 → ASR 文本确认）、2500ms 无首包垫场、以及弱网重连。
 */
public class BailianDuplexVoiceEngine {

    private static final String TAG = "DuplexEngine";
    private static final long FILLER_DELAY_MS = 1650L;
    private static final String FILLER_ASSET = "prompts/filler_lines.txt";
    private static final String BACKCHANNEL_ASSET = "prompts/backchannel_words.txt";
    /** 软打断决策窗口（毫秒）：VAD 触发后等 ASR 文本再决定是否真打断。 */
    private static final long WINDOW_HIGH_MS = 350L;
    private static final long WINDOW_MID_MS = 1000L;
    private static final long WINDOW_LOW_MS = 1200L;
    /** 判定为实质内容的最小字数（不含标点）。 */
    private static final int SUBSTANTIVE_MIN_CHARS = 3;
    /** 附和词豁免后的冷却时间：连续附和不再反复开窗。 */
    private static final long BACKCHANNEL_COOLDOWN_MS = 1200L;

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
        /** AI 一句完整回复（用于转写与字幕）。 */
        void onAiSentence(String sentence);

        /** AI 语音 PCM（8kHz/16kHz 16-bit 单声道），交由音频层写入 SCO。 */
        void onAiAudio(byte[] pcm);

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

    /** 音频层提供的打断清理、轮次声学状态与听众短音注入能力。 */
    public interface AudioFlushControl {
        void flushAiPlayback();
        default void beginReplyRound() {}
        default void resetAiRoundPlayback() {}
        default boolean isAiPlaybackActive() { return false; }
        default boolean isAiAudibleNow() { return isAiPlaybackActive(); }
        default long getPlayedAiMs() { return 0L; }
        default long pendingUplinkMs() { return 0L; }
        default void injectListenerClip(byte[] pcm16Mono, int sampleRate) {}
        default void configureAmbientAudio(String bgAudio, int bgVolume) {}
    }

    /** 一轮回复回调。 */
    public interface ReplyCallback {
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
    private final BargeInSpeechTracker speechTracker = new BargeInSpeechTracker();
    private final TurnCoalescer turnCoalescer = new TurnCoalescer();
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
    private volatile long currentRoundStartWallMs;
    private volatile long currentRoundFirstAudibleWallMs;
    private int fillerIndex;

    private final Runnable fillerRunnable = this::playFiller;

    private void playFiller() {
        if (!speechGate.isReplyInFlight() || audioReceived || fillerLines.isEmpty() || !fillerEnabled) {
            return;
        }
        String filler = fillerLines.get(fillerIndex % fillerLines.size());
        fillerIndex++;
        Logger.i(TAG, "no first packet in 1650ms, play filler");
        if (speechGate.isSpeechGateOpen() && listener != null) {
            listener.onAiSentence(filler, com.huixin.outbound.service.call.TranscriptLine.MARKER_FILLER);
        }
        speechGate.enqueueRawSentence(filler);
    }

    /** 决策窗口超时：仍无 ASR 文本时按档位决定是否打断。 */
    private final Runnable bargeInTimeoutRunnable = () -> {
        if (!bargeInPending) {
            return;
        }
        if (requireTextConfirm) {
            Logger.i(TAG, "barge-in window timeout, level=low -> keep playing");
            closeBargeInWindow(false);
            return;
        }
        Logger.i(TAG, "barge-in window timeout, no asr text -> barge in");
        lastTimeoutBargeInAtMs = System.currentTimeMillis();
        bargeIn();
    };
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
        this.asrClient = new BailianAsrClient(config, httpClient, new AsrListener());
        this.llmClient = new BailianLlmClient(config, httpClient);
        this.ttsClient = new BailianTtsClient(config, httpClient, new TtsListener());
        this.speechGate = new SpeechOutputGate(ttsClient, speechTracker, new SpeechOutputGate.Sink() {
            @Override public void onSpeakableSentence(String sentence) {
                if (listener != null) listener.onAiSentence(sentence);
            }
            @Override public void onUngroundedTriggered() {
                handleUngroundedTriggered();
            }
            @Override public void notifySpeechStart() {}
        });
        this.listenerBackchannel = new ListenerBackchannelController(config, httpClient);
        this.fillerEnabled = com.huixin.outbound.data.prefs.SecurePrefsManager.get(context).isFillerEnabled();
        fillerLines.addAll(BargeInSpeechTracker.loadPromptLines(
                context, FILLER_ASSET, TAG, "load filler lines failed, filler disabled"));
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
        this.asrClient = new BailianAsrClient(config, httpClient, new AsrListener());
        this.llmClient = new BailianLlmClient(config, httpClient);
        this.ttsClient = new BailianTtsClient(config, httpClient, new TtsListener());
        this.speechGate = new SpeechOutputGate(ttsClient, speechTracker, new SpeechOutputGate.Sink() {
            @Override public void onSpeakableSentence(String sentence) {
                if (listener != null) listener.onAiSentence(sentence);
            }
            @Override public void onUngroundedTriggered() {
                handleUngroundedTriggered();
            }
            @Override public void notifySpeechStart() {}
        });
        this.listenerBackchannel = new ListenerBackchannelController(config, httpClient);
        this.fillerLines.addAll(fillers == null ? java.util.Collections.emptyList() : fillers);
        this.backchannelLists = backchannelLists;
        this.started = true;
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

    public void start() {
        if (started) {
            return;
        }
        started = true;
        listenerBackchannel.resetCall();
        asrClient.start();
        ttsClient.connect();
        listenerBackchannel.prewarmIfConfigured();
    }

    public void stop() {
        started = false;
        ipuActive = false;
        TurnMetrics.reset();
        listenerBackchannel.stop();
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

    /** AI 当前是否在播报（含底层 SCO 队列仍在放音的尾音窗口，供 VAD 持续检测打断）。 */
    public boolean isSpeaking() {
        return isSynthesisPending() || (audioFlushControl != null && audioFlushControl.isAiPlaybackActive());
    }

    private boolean hasAudibleAiPlayback() {
        AudioFlushControl control = audioFlushControl;
        return control != null && control.isAiAudibleNow();
    }

    /** 推送一帧下行音频（客户声音）。 */
    public void pushDownlinkAudio(byte[] pcmFrame) {
        if (!started || pcmFrame == null || pcmFrame.length == 0) {
            return;
        }
        asrClient.sendAudio(pcmFrame);
        if (!isSpeaking()) {
            // AI 未播报：只用于跟踪线路底噪，不参与打断判定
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

    /** VAD 命中后开启决策窗口：先不打断，等 ASR 文本确认客户是不是在「插话」。 */
    private void openBargeInWindow() {
        bargeInPending = true;
        scheduler.removeCallbacks(bargeInTimeoutRunnable);
        scheduler.postDelayed(bargeInTimeoutRunnable, bargeInWindowMs);
        Logger.i(TAG, "vad triggered, open barge-in window " + bargeInWindowMs + "ms");
    }

    /** 关闭决策窗口；{@code cooldown} 为 true 时进入附和词冷却，避免连续附和反复开窗。 */
    private void closeBargeInWindow(boolean cooldown) {
        bargeInPending = false;
        scheduler.removeCallbacks(bargeInTimeoutRunnable);
        vad.reset();
        if (cooldown) {
            long window = bargeInWindowMs;
            bargeInCooldownUntilMs = System.currentTimeMillis()
                    + Math.min(BACKCHANNEL_COOLDOWN_MS, window * 2L);
        }
    }

    /** 用 ASR 文本裁决软打断：附和词豁免，实质内容立即打断。 */
    private void decideBargeIn(String text, boolean sentenceEnd) {
        if (!bargeInPending) {
            return;
        }
        String normalized = BargeInSpeechTracker.normalizeForBargeIn(text);
        if (normalized.isEmpty()) {
            return;
        }
        if (BargeInSpeechTracker.isBackchannel(backchannelLists.combined, normalized)) {
            Logger.i(TAG, "barge-in exempted, backchannel: " + normalized);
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
        ReplyCallback cb = activeReplyCallback;
        cancelAndFlushReply();
        if (listener != null) {
            listener.onAiSentence(UngroundedReplyGuard.SAFE_FALLBACK);
        }
        speechGate.sendFallbackNow(UngroundedReplyGuard.SAFE_FALLBACK);
        if (cb != null) {
            cb.onComplete(UngroundedReplyGuard.SAFE_FALLBACK);
        }
    }

    /**
     * 请求一轮 AI 回复：流式生成、按标点切句、边出边播。
     */
    public void requestReply(List<BailianLlmClient.Message> messages, ReplyCallback callback) {
        cancelReply();
        speechGate.startReplyRound();
        currentRoundFullReply = "";
        currentRoundStartWallMs = TurnMetrics.elapsedNowMs();
        currentRoundFirstAudibleWallMs = 0L;
        activeReplyCallback = callback;
        audioReceived = false;
        requestStartedAtMs = System.currentTimeMillis();
        llmFirstTokenMs = 0L;
        ttsFirstAudioMs = 0L;
        scheduler.postDelayed(fillerRunnable, FILLER_DELAY_MS);

        currentLlmCall = llmClient.stream(messages, config.getLlmTemperature(), config.getLlmMaxTokens(),
                new BailianLlmClient.Callback() {
                    @Override
                    public void onToken(String delta) {
                        if (!speechGate.isReplyInFlight() || speechGate.isUngroundedTripped()) {
                            return;
                        }
                        if (llmFirstTokenMs <= 0L) {
                            llmFirstTokenMs = System.currentTimeMillis() - requestStartedAtMs;
                            publishMetrics();
                        }
                        speechGate.consumeDelta(delta);
                    }

                    @Override
                    public void onComplete(String fullText) {
                        if (speechGate.isUngroundedTripped() || !speechGate.isReplyInFlight()) {
                            return;
                        }
                        speechGate.flushTail();
                        if (speechGate.isUngroundedTripped()) {
                            return;
                        }
                        scheduler.removeCallbacks(fillerRunnable);
                        currentRoundFullReply = fullText == null ? "" : fullText.trim();
                        speechGate.finishReplyStream();
                        ReplyCallback cb = activeReplyCallback;
                        activeReplyCallback = null;
                        if (cb != null) {
                            cb.onComplete(fullText);
                        }
                    }

                    @Override
                    public void onError(Throwable error) {
                        if (speechGate.isUngroundedTripped()) {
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
        activeReplyCallback = null;
        scheduler.removeCallbacks(fillerRunnable);
        closeBargeInWindow(false);
        BailianLlmClient.StreamHandle handle = currentLlmCall;
        currentLlmCall = null;
        if (handle != null) handle.cancel();
        speechGate.cancelAndClear();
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

    /** 触发打断：快照已说出口内容后取消 LLM/TTS 并清空尚未播放的尾音。 */
    public void bargeIn() {
        Logger.i(TAG, "barge-in triggered");
        scheduler.removeCallbacks(dispatchTurnRunnable);
        turnCoalescer.reset();
        AudioFlushControl control = audioFlushControl;
        long playedMs = control != null ? control.getPlayedAiMs() : 0L;
        BargeInSpeechTracker.InterruptedSpeech interrupted = speechTracker.snapshotOnBargeIn(
                playedMs, currentRoundFullReply, speechGate.collectPendingTextSnapshot());
        currentRoundFullReply = "";
        cancelReply();
        if (control != null) control.flushAiPlayback();
        if (interrupted != null && interrupted.anythingSpoken) {
            listenerBackchannel.onAudibleBargeIn(control);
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
            String norm = BargeInSpeechTracker.normalizeForBargeIn(text);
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
            listenerBackchannel.resetUtterance();
            String normalized = BargeInSpeechTracker.normalizeForBargeIn(text);
            BargeInSpeechTracker.BackchannelKind bcKind =
                    BargeInSpeechTracker.classifyBackchannel(backchannelLists, normalized);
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
            audioReceived = true;
            if (currentRoundFirstAudibleWallMs <= 0L) {
                currentRoundFirstAudibleWallMs = TurnMetrics.elapsedNowMs();
            }
            scheduler.removeCallbacks(fillerRunnable);
            if (pcm != null) speechTracker.onAudioReceived(pcm.length, config.getTtsSampleRate());
            if (ttsFirstAudioMs <= 0L && requestStartedAtMs > 0L) {
                ttsFirstAudioMs = System.currentTimeMillis() - requestStartedAtMs;
                publishMetrics();
            }
            if (listener != null) listener.onAiAudio(pcm);
            if (hasAudibleAiPlayback()) turnCoalescer.clearReclaimableDispatched();
        }

        @Override public void onSentenceBegin(String text) {}
        @Override public void onSentenceEnd(String text) {}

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
        llmClient.completeOnce(messages, temperature, maxTokens, callback);
    }

    /** 一次性播报固定文本（开场白、垫场、礼貌收尾），统一走文本净化与字幕回调。 */
    public void speakFixed(String text) {
        if (text == null || text.trim().isEmpty()) return;
        AudioFlushControl control = audioFlushControl;
        if (control != null) control.beginReplyRound();
        currentRoundStartWallMs = TurnMetrics.elapsedNowMs();
        currentRoundFirstAudibleWallMs = 0L;
        currentRoundFullReply = TtsTextSanitizer.sanitize(text);
        speechGate.speakFixed(text);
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
