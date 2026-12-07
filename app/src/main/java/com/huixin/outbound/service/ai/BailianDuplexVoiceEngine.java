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
    private static final long FILLER_DELAY_MS = 2500L;
    private static final int MAX_TAIL_CHARS = 55;
    private static final String FILLER_ASSET = "prompts/filler_lines.txt";
    private static final String BACKCHANNEL_ASSET = "prompts/backchannel_words.txt";
    /** 软打断决策窗口（毫秒）：VAD 触发后等 ASR 文本再决定是否真打断。 */
    private static final long WINDOW_HIGH_MS = 250L;
    private static final long WINDOW_MID_MS = 450L;
    private static final long WINDOW_LOW_MS = 800L;
    /** 判定为实质内容的最小字数（不含标点）。 */
    private static final int SUBSTANTIVE_MIN_CHARS = 4;
    /** 附和词豁免后的冷却时间：连续附和不再反复开窗。 */
    private static final long BACKCHANNEL_COOLDOWN_MS = 1200L;

    /** 引擎事件回调（均在主线程）。 */
    public interface Listener {
        void onAsrStarted();

        void onAsrPartial(String text);

        /** 客户完整语句。 */
        void onAsrFinal(String text, long beginMs, long endMs);

        /** AI 一句完整回复（用于转写与字幕）。 */
        void onAiSentence(String sentence);

        /** AI 语音 PCM（8kHz/16kHz 16-bit 单声道），交由音频层写入 SCO。 */
        void onAiAudio(byte[] pcm);

        void onAiRoundFinished();

        void onBargeIn();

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

    /** 音频层提供的打断清理能力（AudioTrack.pause + flush）。 */
    public interface AudioFlushControl {
        void flushAiPlayback();
    }

    /** 一轮回复回调。 */
    public interface ReplyCallback {
        void onComplete(String fullText);

        void onError(Throwable error);
    }

    private final BailianConfig config;
    private final OkHttpClient httpClient;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AudioEnergyVad vad;
    private final StringBuilder sentenceBuffer = new StringBuilder();
    private final List<String> fillerLines = new ArrayList<>();
    /** 附和词表（按长度降序，便于最长优先剥离）。 */
    private final List<String> backchannels = new ArrayList<>();

    private final BailianAsrClient asrClient;
    private final BailianLlmClient llmClient;
    private final BailianTtsClient ttsClient;

    private volatile AudioFlushControl audioFlushControl;
    private volatile BailianLlmClient.StreamHandle currentLlmCall;
    private volatile ReplyCallback activeReplyCallback;
    private volatile boolean replyInFlight;
    private volatile boolean ttsRoundOpen;
    private volatile boolean audioReceived;
    private volatile boolean started;
    private volatile boolean speechGateOpen = true;
    private volatile boolean ungroundedFactGuard;
    private volatile boolean ungroundedTripped;
    private volatile String guardedFallbackReply = "";
    private final List<String> gatedSentences = new ArrayList<>();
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
    private volatile boolean fillerEnabled = true;
    private int fillerIndex;

    private final Runnable fillerRunnable = () -> {
        if (!replyInFlight || audioReceived || fillerLines.isEmpty() || !fillerEnabled) {
            return;
        }
        String filler = fillerLines.get(fillerIndex % fillerLines.size());
        fillerIndex++;
        Logger.i(TAG, "no first packet in 2500ms, play filler");
        appendToTts(filler);
    };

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
        bargeIn();
    };

    public BailianDuplexVoiceEngine(android.content.Context context, BailianConfig config, Listener listener) {
        this.config = config;
        this.listener = listener;
        this.httpClient = BailianAsrClient.defaultHttpClient();
        this.vad = new AudioEnergyVad(config.getAsrSampleRate());
        this.asrClient = new BailianAsrClient(config, httpClient, new AsrListener());
        this.llmClient = new BailianLlmClient(config, httpClient);
        this.ttsClient = new BailianTtsClient(config, httpClient, new TtsListener());
        this.fillerEnabled = com.huixin.outbound.data.prefs.SecurePrefsManager.get(context).isFillerEnabled();
        loadFillerLines(context);
        loadBackchannels(context);
    }

    /** 从 assets/prompts/filler_lines.txt 读取垫场话术，避免在代码中硬编码话术。 */
    private void loadFillerLines(android.content.Context context) {
        try (java.io.InputStream in = context.getApplicationContext().getAssets().open(FILLER_ASSET);
             java.io.BufferedReader reader = new java.io.BufferedReader(
                     new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String text = line.trim();
                if (!text.isEmpty() && !text.startsWith("#")) {
                    fillerLines.add(text);
                }
            }
            Logger.i(TAG, "filler lines loaded: " + fillerLines.size());
        } catch (Exception error) {
            Logger.w(TAG, "load filler lines failed, filler disabled", error);
        }
    }

    /** 从 assets/prompts/backchannel_words.txt 读取附和词表，用于软打断豁免。 */
    private void loadBackchannels(android.content.Context context) {
        try (java.io.InputStream in = context.getApplicationContext().getAssets().open(BACKCHANNEL_ASSET);
             java.io.BufferedReader reader = new java.io.BufferedReader(
                     new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String text = line.trim();
                if (!text.isEmpty() && !text.startsWith("#")) {
                    backchannels.add(text);
                }
            }
            backchannels.sort((left, right) -> right.length() - left.length());
            Logger.i(TAG, "backchannel words loaded: " + backchannels.size());
        } catch (Exception error) {
            Logger.w(TAG, "load backchannel words failed, soft barge-in falls back to hard barge-in", error);
        }
    }

    public void setAudioFlushControl(AudioFlushControl control) {
        this.audioFlushControl = control;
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
    }

    /** 绑定智能体人设音色与方言韵律指令，避免 TTS 使用僵硬静态全局参数。 */
    public void setVoiceProfile(String voiceId, String dialect) {
        String trimmed = voiceId == null ? "" : voiceId.trim();
        String resolvedVoice = trimmed.isEmpty()
                ? ""
                : TtsVoiceCatalog.resolveApiVoice(trimmed, config.getTtsModel());
        String instruction = TtsVoiceCatalog.buildPersonaInstruction(trimmed, dialect);
        ttsClient.setVoiceProfile(resolvedVoice, instruction);
        Logger.i(TAG, "tts voice profile: selected=" + trimmed
                + " resolved=" + resolvedVoice + " dialect=" + dialect);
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
        asrClient.start();
        ttsClient.connect();
    }

    public void stop() {
        started = false;
        cancelReply();
        asrClient.stop();
        ttsClient.close();
    }

    public boolean isStarted() {
        return started;
    }

    public boolean isSpeaking() {
        return replyInFlight || ttsClient.isRoundActive();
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
        mainHandler.removeCallbacks(bargeInTimeoutRunnable);
        mainHandler.postDelayed(bargeInTimeoutRunnable, bargeInWindowMs);
        Logger.i(TAG, "vad triggered, open barge-in window " + bargeInWindowMs + "ms");
    }

    /** 关闭决策窗口；{@code cooldown} 为 true 时进入附和词冷却，避免连续附和反复开窗。 */
    private void closeBargeInWindow(boolean cooldown) {
        bargeInPending = false;
        mainHandler.removeCallbacks(bargeInTimeoutRunnable);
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
        String normalized = normalizeForBargeIn(text);
        if (normalized.isEmpty()) {
            return;
        }
        if (isBackchannel(normalized)) {
            Logger.i(TAG, "barge-in exempted, backchannel: " + normalized);
            closeBargeInWindow(true);
            return;
        }
        if (sentenceEnd || normalized.length() >= SUBSTANTIVE_MIN_CHARS) {
            Logger.i(TAG, "barge-in confirmed by asr: " + normalized);
            bargeIn();
        }
    }

    private static String normalizeForBargeIn(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("[\\s，。！？、,.!?~～…·:：;；\"'“”‘’()（）\\[\\]【】]", "");
    }

    /** 逐段剥离附和词（最长优先），全部剥离完即视为无信息量的附和。 */
    private boolean isBackchannel(String normalized) {
        if (normalized.isEmpty() || backchannels.isEmpty()) {
            return false;
        }
        String rest = normalized;
        boolean removed = true;
        while (removed && !rest.isEmpty()) {
            removed = false;
            for (String token : backchannels) {
                if (!token.isEmpty() && rest.startsWith(token)) {
                    rest = rest.substring(token.length());
                    removed = true;
                    break;
                }
            }
        }
        return rest.isEmpty();
    }

    public void setUngroundedFactGuard(boolean enabled) {
        this.ungroundedFactGuard = enabled;
        if (!enabled) {
            this.guardedFallbackReply = "";
        }
    }

    public String consumeGuardedFallbackReply() {
        String text = guardedFallbackReply;
        guardedFallbackReply = "";
        return text;
    }

    /**
     * 请求一轮 AI 回复：流式生成、按标点切句、边出边播。
     */
    public void requestReply(List<BailianLlmClient.Message> messages, ReplyCallback callback) {
        cancelReply();
        guardedFallbackReply = "";
        ungroundedTripped = false;
        activeReplyCallback = callback;
        replyInFlight = true;
        audioReceived = false;
        synchronized (sentenceBuffer) {
            sentenceBuffer.setLength(0);
        }
        requestStartedAtMs = System.currentTimeMillis();
        llmFirstTokenMs = 0L;
        ttsFirstAudioMs = 0L;
        mainHandler.postDelayed(fillerRunnable, FILLER_DELAY_MS);

        currentLlmCall = llmClient.stream(messages, config.getLlmTemperature(), config.getLlmMaxTokens(),
                new BailianLlmClient.Callback() {
                    @Override
                    public void onToken(String delta) {
                        if (!replyInFlight || ungroundedTripped) {
                            return;
                        }
                        if (llmFirstTokenMs <= 0L) {
                            llmFirstTokenMs = System.currentTimeMillis() - requestStartedAtMs;
                            publishMetrics();
                        }
                        consumeDelta(delta);
                    }

                    @Override
                    public void onComplete(String fullText) {
                        if (ungroundedTripped || !replyInFlight) {
                            return;
                        }
                        flushTail();
                        if (ungroundedTripped) {
                            return;
                        }
                        replyInFlight = false;
                        mainHandler.removeCallbacks(fillerRunnable);
                        closeTtsRound();
                        ReplyCallback cb = activeReplyCallback;
                        activeReplyCallback = null;
                        if (cb != null) {
                            cb.onComplete(fullText);
                        }
                    }

                    @Override
                    public void onError(Throwable error) {
                        if (ungroundedTripped) {
                            return;
                        }
                        replyInFlight = false;
                        mainHandler.removeCallbacks(fillerRunnable);
                        closeTtsRound();
                        ReplyCallback cb = activeReplyCallback;
                        activeReplyCallback = null;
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
        replyInFlight = false;
        activeReplyCallback = null;
        mainHandler.removeCallbacks(fillerRunnable);
        closeBargeInWindow(false);
        BailianLlmClient.StreamHandle handle = currentLlmCall;
        currentLlmCall = null;
        if (handle != null) {
            handle.cancel();
        }
        ttsClient.cancelRound();
        ttsRoundOpen = false;
        synchronized (sentenceBuffer) {
            sentenceBuffer.setLength(0);
        }
        synchronized (gatedSentences) {
            gatedSentences.clear();
        }
    }

    /** 意图拦截切换回复：取消当前 LLM/TTS 并清空已缓冲播放，但不触发“客户插话”事件。 */
    public void cancelAndFlushReply() {
        cancelReply();
        AudioFlushControl control = audioFlushControl;
        if (control != null) {
            control.flushAiPlayback();
        }
    }

    /** 触发打断：取消 LLM/TTS 并清空尚未播放的尾音。 */
    public void bargeIn() {
        Logger.i(TAG, "barge-in triggered");
        cancelReply();
        AudioFlushControl control = audioFlushControl;
        if (control != null) {
            control.flushAiPlayback();
        }
        if (listener != null) {
            listener.onBargeIn();
        }
    }

    // ---------------- 流式切句 ----------------

    private void consumeDelta(String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        List<String> toEmit = new ArrayList<>();
        synchronized (sentenceBuffer) {
            sentenceBuffer.append(delta);
            int index;
            while ((index = indexOfSentenceEnd(sentenceBuffer)) >= 0) {
                toEmit.add(sentenceBuffer.substring(0, index + 1));
                sentenceBuffer.delete(0, index + 1);
            }
            if (sentenceBuffer.length() > MAX_TAIL_CHARS) {
                int cut = lastCommaBefore(sentenceBuffer, MAX_TAIL_CHARS);
                if (cut > 0) {
                    toEmit.add(sentenceBuffer.substring(0, cut + 1));
                    sentenceBuffer.delete(0, cut + 1);
                }
            }
        }
        for (String sentence : toEmit) {
            emitSentence(sentence);
        }
    }

    private void flushTail() {
        String tail = null;
        synchronized (sentenceBuffer) {
            if (sentenceBuffer.length() > 0) {
                tail = sentenceBuffer.toString();
                sentenceBuffer.setLength(0);
            }
        }
        if (tail != null) {
            emitSentence(tail);
        }
    }

    private void emitSentence(String rawSentence) {
        String sanitized = TtsTextSanitizer.sanitize(rawSentence);
        if (!TtsTextSanitizer.isSpeakable(sanitized)) {
            return;
        }
        if (ungroundedFactGuard && UngroundedReplyGuard.containsUngroundedCommitment(sanitized)) {
            Logger.w(TAG, "blocked ungrounded commitment in no-RAG turn: " + sanitized);
            ungroundedFactGuard = false;
            ungroundedTripped = true;
            guardedFallbackReply = UngroundedReplyGuard.SAFE_FALLBACK;
            ReplyCallback cb = activeReplyCallback;
            cancelAndFlushReply();
            if (listener != null) {
                listener.onAiSentence(UngroundedReplyGuard.SAFE_FALLBACK);
            }
            speechGateOpen = true;
            appendToTtsInternal(UngroundedReplyGuard.SAFE_FALLBACK);
            closeTtsRound();
            if (cb != null) {
                cb.onComplete(UngroundedReplyGuard.SAFE_FALLBACK);
            }
            return;
        }
        if (listener != null) {
            listener.onAiSentence(sanitized);
        }
        appendToTts(sanitized);
    }

    private void appendToTts(String sentence) {
        if (!speechGateOpen) {
            synchronized (gatedSentences) {
                gatedSentences.add(sentence);
            }
            return;
        }
        appendToTtsInternal(sentence);
    }

    private void appendToTtsInternal(String sentence) {
        List<String> chunks = TtsTextSanitizer.splitForStreaming(sentence);
        if (chunks.isEmpty()) {
            return;
        }
        if (!ttsRoundOpen) {
            ttsClient.beginRound();
            ttsRoundOpen = true;
        }
        for (String chunk : chunks) {
            ttsClient.appendChunk(chunk);
        }
    }

    /**
     * 播报闸门：关闭期间生成的句子只缓存不播报。
     *
     * <p>用于「主回复生成」与「意图分类」并行：先关门让 LLM 提前生成，分类结果确认无拦截后再开门播报，
     * 从而把分类耗时从首字延迟的关键路径上移除。
     */
    public void setSpeechGate(boolean open) {
        if (open == speechGateOpen) {
            return;
        }
        speechGateOpen = open;
        if (!open) {
            return;
        }
        List<String> pending;
        synchronized (gatedSentences) {
            pending = new ArrayList<>(gatedSentences);
            gatedSentences.clear();
        }
        for (String sentence : pending) {
            appendToTtsInternal(sentence);
        }
    }

    private void closeTtsRound() {
        if (ttsRoundOpen) {
            ttsClient.endRound();
            ttsRoundOpen = false;
        }
    }

    private static int indexOfSentenceEnd(CharSequence text) {
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '。' || ch == '！' || ch == '？' || ch == '!' || ch == '?' || ch == '；' || ch == ';') {
                return i;
            }
        }
        return -1;
    }

    private static int lastCommaBefore(CharSequence text, int limit) {
        int end = Math.min(limit, text.length() - 1);
        for (int i = end; i >= 8; i--) {
            char ch = text.charAt(i);
            if (ch == '，' || ch == ',' || ch == '、') {
                return i;
            }
        }
        return -1;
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
            if (listener != null) {
                listener.onAsrStarted();
            }
        }

        @Override
        public void onPartial(String text) {
            markAsrFirstResult();
            decideBargeIn(text, false);
            if (listener != null) {
                listener.onAsrPartial(text);
            }
        }

        @Override
        public void onFinal(String text, long beginMs, long endMs) {
            markAsrFirstResult();
            decideBargeIn(text, true);
            if (listener != null) {
                listener.onAsrFinal(text, beginMs, endMs);
            }
        }

        private void markAsrFirstResult() {
            if (asrFirstResultMs <= 0L && asrStartedAtMs > 0L) {
                asrFirstResultMs = System.currentTimeMillis() - asrStartedAtMs;
                publishMetrics();
            }
        }

        @Override
        public void onError(String message) {
            if (listener != null) {
                listener.onError(message);
            }
        }

        @Override
        public void onClosed() {
            Logger.i(TAG, "asr closed");
        }
    }

    private final class TtsListener implements BailianTtsClient.Listener {

        @Override
        public void onRoundStarted(String taskId) {
            Logger.i(TAG, "tts round started: " + taskId);
        }

        @Override
        public void onAudio(byte[] pcm) {
            audioReceived = true;
            mainHandler.removeCallbacks(fillerRunnable);
            if (ttsFirstAudioMs <= 0L && requestStartedAtMs > 0L) {
                ttsFirstAudioMs = System.currentTimeMillis() - requestStartedAtMs;
                publishMetrics();
            }
            if (listener != null) {
                listener.onAiAudio(pcm);
            }
        }

        @Override
        public void onSentenceBegin(String text) {
            // 句子边界事件仅用于日志与字幕对齐，转写以 onAiSentence 为准
        }

        @Override
        public void onSentenceEnd(String text) {
            // 同上
        }

        @Override
        public void onRoundFinished() {
            if (listener != null) {
                listener.onAiRoundFinished();
            }
        }

        @Override
        public void onError(String message) {
            if (listener != null) {
                listener.onError(message);
            }
        }
    }

    /** 供编排层复用的 LLM 单次非流式调用（意图分类，不重连以免阻塞实时对话）。 */
    public void completeOnce(List<BailianLlmClient.Message> messages, float temperature, int maxTokens,
                             BailianLlmClient.Callback callback) {
        llmClient.completeOnce(messages, temperature, maxTokens, callback);
    }

    /** 一次性播报固定文本（开场白、垫场、礼貌收尾），统一走文本净化与字幕回调。 */
    public void speakFixed(String text) {
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        synchronized (sentenceBuffer) {
            sentenceBuffer.setLength(0);
        }
        consumeDelta(text);
        flushTail();
        closeTtsRound();
    }

    /** 当前配置是否可用。 */
    public boolean isConfigured() {
        return config.isConfigured();
    }

    /** 供测试与诊断使用：返回内部 ASR 客户端状态。 */
    public boolean isAsrTaskStarted() {
        return asrClient.isTaskStarted();
    }

    /** 结束 ASR 任务（挂断前调用，让服务端输出最后一句）。 */
    public void finishAsrTask() {
        asrClient.finishTask();
    }

    /** 释放资源。 */
    public void release() {
        stop();
        mainHandler.removeCallbacksAndMessages(null);
    }
}
