package com.huixin.outbound.service.ai;

import com.huixin.outbound.util.Logger;

import java.io.ByteArrayOutputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.OkHttpClient;

/**
 * 独立听众附和与打断让位短音控制器：
 * <ul>
 *   <li>通话开始时按当前智能体音色异步预热“嗯 / 对 / 是”与“哎，您说”短 PCM 片段并缓存；</li>
 *   <li>客户连续长句表达（≥900ms、距上次 ≥5s、未以句末标点收尾）时注入 −6dB 同音色“嗯/对”作为听众在听信号；</li>
 *   <li>客户在 AI 实际出声期间打断时，立刻注入“哎，您说”短让位信号消除 1–2s 死寂。</li>
 * </ul>
 */
public final class ListenerBackchannelController {

    private static final String TAG = "ListenerClip";
    private static final long MIN_CUSTOMER_SPEECH_MS = 2800L;
    private static final int MIN_PARTIAL_CHARS = 16;
    private static final long MIN_CLIP_INTERVAL_MS = 10_000L;
    private static final long BARGE_IN_ACK_COOLDOWN_MS = 5000L;
    private static final int MAX_CLIPS_PER_CALL = 8;
    private static final double BACKCHANNEL_GAIN = 0.25d; // 约 -12dB 极轻聆听底音
    private static final double BARGE_IN_ACK_GAIN = 0.55d;
    private static final String[] BACKCHANNEL_PROMPTS = {"嗯。"};
    private static final String BARGE_IN_ACK_PROMPT = "您说。";

    private final BailianConfig config;
    private final OkHttpClient httpClient;
    private final Map<String, byte[]> clipCache = new ConcurrentHashMap<>();
    private final AtomicBoolean warming = new AtomicBoolean(false);
    private volatile BailianTtsClient warmClient;
    private volatile String activeVoice = "";
    private volatile String activeInstruction = "";
    private volatile int callSeed;
    private volatile boolean stopped;

    private volatile long utteranceStartWallMs;
    private volatile boolean playedInCurrentUtterance;
    private volatile long lastClipAtMs;
    private volatile long lastAckAtMs;
    private volatile int totalClipsPlayed;
    private int clipCursor;

    ListenerBackchannelController(BailianConfig config, OkHttpClient httpClient) {
        this.config = config;
        this.httpClient = httpClient;
    }

    void updateCallSeed(int seed) {
        this.callSeed = Math.max(0, Math.min(65535, seed));
    }

    void updateVoiceProfile(String voice, String instruction) {
        String v = voice == null ? "" : voice.trim();
        String instr = instruction == null ? "" : instruction.trim();
        if (v.equals(activeVoice) && instr.equals(activeInstruction) && (hasWarmClips() || warming.get())) {
            return;
        }
        this.activeVoice = v;
        this.activeInstruction = instr;
        this.clipCache.clear();
        prewarmIfConfigured();
    }

    void prewarmIfConfigured() {
        if (stopped || config == null || !config.isConfigured() || httpClient == null) {
            return;
        }
        if (!warming.compareAndSet(false, true)) {
            return;
        }
        String key = profileKey();
        prewarmNext(key, 0);
    }

    private void prewarmNext(String expectedKey, int step) {
        if (stopped || !expectedKey.equals(profileKey())) {
            warming.set(false);
            return;
        }
        final String clipName;
        final String phrase;
        final double gain;
        if (step < BACKCHANNEL_PROMPTS.length) {
            clipName = "bc_" + step;
            phrase = BACKCHANNEL_PROMPTS[step];
            gain = BACKCHANNEL_GAIN;
        } else if (step == BACKCHANNEL_PROMPTS.length) {
            clipName = "ack";
            phrase = BARGE_IN_ACK_PROMPT;
            gain = BARGE_IN_ACK_GAIN;
        } else {
            closeWarmClient();
            warming.set(false);
            Logger.i(TAG, "listener clips warmed count=" + clipCache.size());
            return;
        }
        ByteArrayOutputStream pcmBuffer = new ByteArrayOutputStream();
        BailianTtsClient stepClient = new BailianTtsClient(config, httpClient, new BailianTtsClient.Listener() {
            @Override public void onRoundStarted(String taskId) {}
            @Override public void onSentenceBegin(String text) {}
            @Override public void onSentenceEnd(String text) {}

            @Override
            public void onAudio(byte[] pcm) {
                if (pcm != null && pcm.length > 0 && !stopped) {
                    pcmBuffer.write(pcm, 0, pcm.length);
                }
            }

            @Override
            public void onRoundFinished() {
                if (!stopped && expectedKey.equals(profileKey())) {
                    byte[] raw = pcmBuffer.toByteArray();
                    if (raw.length > 0) {
                        clipCache.put(clipName, attenuatePcm16(raw, gain));
                    }
                }
                closeWarmClient();
                prewarmNext(expectedKey, step + 1);
            }

            @Override
            public void onError(String message) {
                Logger.w(TAG, "prewarm listener clip failed step=" + step + " msg=" + message);
                closeWarmClient();
                warming.set(false);
            }
        });
        stepClient.setStandbyEnabled(false);
        if (callSeed > 0) {
            stepClient.setCallSeed(callSeed);
        }
        stepClient.setVoiceProfile(activeVoice, activeInstruction);
        stepClient.setRoundProsody(0.98f, 0.98f, "轻声简短自然应一句。");
        warmClient = stepClient;
        stepClient.speak(java.util.Collections.singletonList(phrase));
    }

    private void closeWarmClient() {
        BailianTtsClient current = warmClient;
        warmClient = null;
        if (current != null) {
            current.close();
        }
    }

    void resetUtterance() {
        utteranceStartWallMs = 0L;
        playedInCurrentUtterance = false;
    }

    void resetCall() {
        resetUtterance();
        lastClipAtMs = 0L;
        lastAckAtMs = 0L;
        totalClipsPlayed = 0;
    }

    void resetCall(int seed) {
        updateCallSeed(seed);
        resetCall();
    }

    void setClipForTest(String key, byte[] pcm) {
        if (key != null && pcm != null) {
            clipCache.put(key, pcm);
        }
    }

    /** 在客户连续长句表达中（AI 未开口、未以终结标点收尾）决定是否注入一句轻微“嗯/对”。 */
    void onCustomerPartial(String partialText, boolean aiSpeaking, boolean openingPending,
                           BailianDuplexVoiceEngine.AudioFlushControl audioControl) {
        if (stopped || audioControl == null || aiSpeaking || openingPending) {
            return;
        }
        String text = partialText == null ? "" : partialText.trim();
        if (text.isEmpty() || playedInCurrentUtterance || totalClipsPlayed >= MAX_CLIPS_PER_CALL) {
            return;
        }
        long now = TurnMetrics.elapsedNowMs();
        if (utteranceStartWallMs <= 0L) {
            utteranceStartWallMs = now;
            return;
        }
        if (text.length() < MIN_PARTIAL_CHARS
                || CustomerCallProfile.isPickupGreeting(text)
                || CustomerCallProfile.isHardRefusalOrGoodbye(text)
                || CustomerCallProfile.looksLikeMildDecline(text)
                || containsNonBackchannelCue(text)
                || endsWithTerminalPunct(text)) {
            return;
        }
        if (now - utteranceStartWallMs < MIN_CUSTOMER_SPEECH_MS) {
            return;
        }
        if (lastClipAtMs > 0L && now - lastClipAtMs < MIN_CLIP_INTERVAL_MS) {
            return;
        }
        byte[] clip = nextBackchannelClip();
        if (clip == null || clip.length == 0) {
            return;
        }
        playedInCurrentUtterance = true;
        lastClipAtMs = now;
        totalClipsPlayed++;
        int rate = config == null ? 8000 : config.getTtsSampleRate();
        audioControl.injectListenerClip(clip, rate);
        Logger.i(TAG, "injected listener backchannel #" + totalClipsPlayed);
    }

    /** 仅在确认客户不是在问“什么/哪位”或直接告别时，注入极轻的“您说”让位提示。 */
    void onAudibleBargeIn(BailianDuplexVoiceEngine.AudioFlushControl audioControl) {
        onAudibleBargeIn(audioControl, "");
    }

    void onAudibleBargeIn(BailianDuplexVoiceEngine.AudioFlushControl audioControl, String partialText) {
        if (stopped || audioControl == null) {
            return;
        }
        String text = partialText == null ? "" : partialText.trim();
        if (text.length() < 3
                || CustomerCallProfile.isHardRefusalOrGoodbye(text)
                || CustomerCallProfile.looksLikeMildDecline(text)
                || containsNonBackchannelCue(text)) {
            return;
        }
        long now = TurnMetrics.elapsedNowMs();
        if (lastAckAtMs > 0L && now - lastAckAtMs < BARGE_IN_ACK_COOLDOWN_MS) {
            return;
        }
        byte[] ack = clipCache.get("ack");
        if (ack == null || ack.length == 0) {
            return;
        }
        lastAckAtMs = now;
        int rate = config == null ? 8000 : config.getTtsSampleRate();
        audioControl.injectListenerClip(ack, rate);
    }

    void stop() {
        stopped = true;
        closeWarmClient();
        warming.set(false);
    }

    private boolean hasWarmClips() {
        return clipCache.containsKey("bc_0") || clipCache.containsKey("ack");
    }

    private byte[] nextBackchannelClip() {
        byte[] clip = clipCache.get("bc_" + (clipCursor % BACKCHANNEL_PROMPTS.length));
        if (clip == null) {
            clip = clipCache.get("bc_0");
        }
        clipCursor++;
        return clip;
    }

    private String profileKey() {
        return activeVoice + "|" + activeInstruction;
    }

    private static boolean containsNonBackchannelCue(String text) {
        return text.contains("不需要") || text.contains("不用") || text.contains("再见")
                || text.contains("拜拜") || text.contains("什么") || text.contains("啥")
                || text.contains("哪位") || text.contains("听不清") || text.contains("再说");
    }

    private static boolean endsWithTerminalPunct(String text) {
        char last = text.charAt(text.length() - 1);
        return last == '。' || last == '！' || last == '？' || last == '.' || last == '!' || last == '?';
    }

    static byte[] attenuatePcm16(byte[] pcm, double gain) {
        if (pcm == null || pcm.length < 2) {
            return pcm;
        }
        byte[] out = new byte[pcm.length];
        for (int i = 0; i + 1 < pcm.length; i += 2) {
            short sample = (short) ((pcm[i + 1] << 8) | (pcm[i] & 0xFF));
            long scaled = Math.round(sample * gain);
            if (scaled > 32767L) scaled = 32767L;
            if (scaled < -32768L) scaled = -32768L;
            out[i] = (byte) (scaled & 0xFF);
            out[i + 1] = (byte) ((scaled >> 8) & 0xFF);
        }
        return out;
    }
}
