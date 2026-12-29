package com.huixin.outbound.service.ai;

import com.huixin.outbound.util.Logger;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.OkHttpClient;

/**
 * 独立听众附和、垫场与打断让位短音控制器：
 * <ul>
 *   <li>通话开始时按当前智能体音色异步预热“嗯 / 对 / 是”、垫场短句与“您说”PCM 并支持磁盘跨通缓存；</li>
 *   <li>统一做 8kHz 高通去闷 + 响度归一 + 软限幅，保证附和（约 −8dB）与垫场（接近正文）听感连贯；</li>
 *   <li>客户连续长句表达（≥1600ms、距上次 ≥6.5s、未以句末标点收尾）时注入轻量附和信号；</li>
 *   <li>客户在 AI 实际出声期间打断时，立刻注入“您说”短让位信号消除死寂。</li>
 * </ul>
 */
public final class ListenerBackchannelController {

    private static final String TAG = "ListenerClip";
    private static final long MIN_CUSTOMER_SPEECH_MS = 1600L;
    private static final int MIN_PARTIAL_CHARS = 10;
    private static final long MIN_CLIP_INTERVAL_MS = 6500L;
    private static final long BARGE_IN_ACK_COOLDOWN_MS = 5000L;
    private static final int MAX_CLIPS_PER_CALL = 10;
    private static final int MAX_DISK_CACHE_FILES = 120;
    private static final double TARGET_SPEECH_RMS = 3200.0d;
    private static final double MAX_NORMALIZE_GAIN = 2.5d;
    private static final double BACKCHANNEL_GAIN = 0.40d; // 约 -8dB 轻聆听底音
    private static final double BARGE_IN_ACK_GAIN = 0.55d;
    private static final double FILLER_GAIN = 0.90d; // 垫场接近正文响度
    private static final String[] BACKCHANNEL_PROMPTS = {"嗯。", "对。", "是。"};
    private static final String BARGE_IN_ACK_PROMPT = "您说。";

    private final BailianConfig config;
    private final OkHttpClient httpClient;
    private final Map<String, byte[]> clipCache = new ConcurrentHashMap<>();
    private final List<String> fillerPrompts = new ArrayList<>();
    private final AtomicBoolean warming = new AtomicBoolean(false);
    private volatile File diskCacheDir;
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

    void setDiskCacheDir(File dir) {
        this.diskCacheDir = dir;
    }

    void setFillerPhrases(List<String> phrases) {
        synchronized (fillerPrompts) {
            fillerPrompts.clear();
            if (phrases != null) {
                for (String phrase : phrases) {
                    if (phrase != null && !phrase.trim().isEmpty()) {
                        fillerPrompts.add(phrase.trim());
                    }
                }
            }
        }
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
        List<String> fillersSnapshot;
        synchronized (fillerPrompts) {
            fillersSnapshot = new ArrayList<>(fillerPrompts);
        }
        final String clipName;
        final String role;
        final String phrase;
        final double gain;
        final String cue;
        if (step < BACKCHANNEL_PROMPTS.length) {
            clipName = "bc_" + step;
            role = "bc";
            phrase = BACKCHANNEL_PROMPTS[step];
            gain = BACKCHANNEL_GAIN;
            cue = "轻声简短自然应一句。";
        } else if (step == BACKCHANNEL_PROMPTS.length) {
            clipName = "ack";
            role = "ack";
            phrase = BARGE_IN_ACK_PROMPT;
            gain = BARGE_IN_ACK_GAIN;
            cue = "轻声简短自然应一句。";
        } else {
            int fillerIdx = step - BACKCHANNEL_PROMPTS.length - 1;
            if (fillerIdx >= fillersSnapshot.size()) {
                closeWarmClient();
                warming.set(false);
                Logger.i(TAG, "listener clips warmed count=" + clipCache.size());
                return;
            }
            clipName = fillerCacheKey(fillersSnapshot.get(fillerIdx));
            role = "filler";
            phrase = fillersSnapshot.get(fillerIdx);
            gain = FILLER_GAIN;
            cue = "日常电话里自然轻快接一句。";
        }
        final int sampleRate = config.getTtsSampleRate();
        final String cacheName = cacheFileName(
                config.getTtsModel(), sampleRate, activeVoice, activeInstruction, role, phrase);
        byte[] diskHit = readDiskCache(cacheName);
        if (diskHit != null && diskHit.length > 0) {
            clipCache.put(clipName, diskHit);
            prewarmNext(expectedKey, step + 1);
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
                        byte[] mastered = masterPcm16(raw, sampleRate, TARGET_SPEECH_RMS, gain);
                        clipCache.put(clipName, mastered);
                        writeDiskCache(cacheName, mastered);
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
        stepClient.setRoundProsody(0.98f, 0.98f, cue);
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

    /** 获取已预热/磁盘命中的本地垫场音频（未命中返回 null，由调用方回退在线 TTS）。 */
    byte[] getFillerClip(String phrase) {
        if (phrase == null || phrase.trim().isEmpty()) {
            return null;
        }
        return clipCache.get(fillerCacheKey(phrase.trim()));
    }

    private static String fillerCacheKey(String phrase) {
        return "filler:" + phrase;
    }

    static String cacheFileName(String model, int sampleRate, String voice,
                                String instruction, String role, String phrase) {
        String key = safe(model) + "|" + sampleRate + "|" + safe(voice) + "|"
                + safe(instruction) + "|" + safe(role) + "|" + safe(phrase);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2 + 4);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.append(".pcm").toString();
        } catch (Exception ignored) {
            return Math.abs(key.hashCode()) + "_" + safe(role) + ".pcm";
        }
    }

    private byte[] readDiskCache(String fileName) {
        File dir = diskCacheDir;
        if (dir == null || fileName == null || fileName.isEmpty()) {
            return null;
        }
        File file = new File(dir, fileName);
        if (!file.isFile() || file.length() <= 0L || file.length() > 512 * 1024L) {
            return null;
        }
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream((int) file.length())) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Exception error) {
            Logger.w(TAG, "read clip cache failed: " + fileName, error);
            return null;
        }
    }

    private void writeDiskCache(String fileName, byte[] data) {
        File dir = diskCacheDir;
        if (dir == null || data == null || data.length == 0) {
            return;
        }
        try {
            if (!dir.exists() && !dir.mkdirs()) {
                return;
            }
            File file = new File(dir, fileName);
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(data);
            }
            pruneDiskCache(dir);
        } catch (Exception error) {
            Logger.w(TAG, "write clip cache failed: " + fileName, error);
        }
    }

    private static void pruneDiskCache(File dir) {
        File[] files = dir.listFiles((d, name) -> name.endsWith(".pcm"));
        if (files == null || files.length <= MAX_DISK_CACHE_FILES) {
            return;
        }
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        int toRemove = files.length - MAX_DISK_CACHE_FILES;
        for (int i = 0; i < toRemove; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    /**
     * 8kHz 窄带短音轻量母带处理：一阶高通去直流/低频浑浊 → RMS 响度归一（限制最大增益）→ 软限幅防削波。
     */
    static byte[] masterPcm16(byte[] pcm, int sampleRate, double targetRms, double roleGain) {
        if (pcm == null || pcm.length < 2) {
            return pcm;
        }
        int sr = sampleRate <= 0 ? 8000 : sampleRate;
        int samples = pcm.length / 2;
        double rc = 1.0d / (2.0d * Math.PI * 95.0d);
        double dt = 1.0d / sr;
        double alpha = rc / (rc + dt);

        double[] filtered = new double[samples];
        double prevX = 0.0d;
        double prevY = 0.0d;
        double sumSq = 0.0d;
        for (int i = 0; i < samples; i++) {
            double x = (short) ((pcm[i * 2 + 1] << 8) | (pcm[i * 2] & 0xFF));
            double y = alpha * (prevY + x - prevX);
            prevX = x;
            prevY = y;
            filtered[i] = y;
            sumSq += y * y;
        }
        double rms = Math.sqrt(sumSq / Math.max(1, samples));
        double normGain = 1.0d;
        if (rms > 20.0d && targetRms > 0.0d) {
            normGain = Math.min(MAX_NORMALIZE_GAIN, Math.max(0.25d, targetRms / rms));
        }
        double totalGain = normGain * roleGain;
        byte[] out = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            double s = filtered[i] * totalGain;
            double abs = Math.abs(s);
            if (abs > 24000.0d) {
                double excess = (abs - 24000.0d) / 8767.0d;
                double limited = 24000.0d + 8767.0d * Math.tanh(excess);
                s = s < 0 ? -limited : limited;
            }
            long rounded = Math.round(s);
            if (rounded > 32767L) rounded = 32767L;
            if (rounded < -32768L) rounded = -32768L;
            out[i * 2] = (byte) (rounded & 0xFF);
            out[i * 2 + 1] = (byte) ((rounded >> 8) & 0xFF);
        }
        return out;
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
