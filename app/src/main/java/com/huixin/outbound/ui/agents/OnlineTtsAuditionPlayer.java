package com.huixin.outbound.ui.agents;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.service.ai.BailianAsrClient;
import com.huixin.outbound.service.ai.BailianConfig;
import com.huixin.outbound.service.ai.BailianTtsClient;
import com.huixin.outbound.service.ai.NaturalSpeechController;
import com.huixin.outbound.service.ai.TtsTextSanitizer;
import com.huixin.outbound.service.ai.TtsVoiceCatalog;
import com.huixin.outbound.util.FormatUtil;
import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 在线音色试听播放器：通过百炼 TTS 实时合成样音，本地 AudioTrack 播放。
 */
final class OnlineTtsAuditionPlayer {

    private static final String TAG = "OnlineAudition";
    private static final byte[] EOF_MARKER = new byte[0];

    interface Listener {
        void onStateChanged(boolean playing, String statusText);
    }

    private final BailianConfig config;
    private final AgentEntity agent;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();

    private BailianTtsClient ttsClient;
    private BlockingQueue<byte[]> audioQueue;
    private ExecutorService audioExecutor;
    private volatile boolean playing;
    private volatile NaturalSpeechController.AuditionPreset activePreset =
            NaturalSpeechController.AuditionPreset.DEFAULT_V2;
    private volatile boolean fiveSceneMode;
    private final int fixedAuditionSeed = 20261;

    OnlineTtsAuditionPlayer(Context context, AgentEntity agent, BailianConfig config, Listener listener) {
        this.agent = agent;
        this.config = config;
        this.listener = listener;
    }

    void setAuditionMode(NaturalSpeechController.AuditionPreset preset, boolean fiveSceneMode) {
        this.activePreset = preset == null ? NaturalSpeechController.AuditionPreset.DEFAULT_V2 : preset;
        this.fiveSceneMode = fiveSceneMode;
    }

    boolean isFiveSceneMode() {
        return fiveSceneMode;
    }

    boolean toggle() {
        if (playing) {
            stop("已停止试听");
            return false;
        }
        start();
        return true;
    }

    private void start() {
        stop(null);
        final int sampleRate = config.getTtsSampleRate();
        final BlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "hx-audition-tts");
            t.setDaemon(true);
            return t;
        });

        BailianTtsClient client = new BailianTtsClient(config, BailianAsrClient.defaultHttpClient(),
                new BailianTtsClient.Listener() {
                    @Override
                    public void onRoundStarted(String taskId) {
                        notifyState(true, "正在合成并播放试听语音…");
                    }

                    @Override
                    public void onAudio(byte[] pcm) {
                        if (playing && pcm != null && pcm.length > 0) {
                            queue.offer(pcm);
                        }
                    }

                    @Override
                    public void onSentenceBegin(String text) {
                        // 试听无需字幕同步
                    }

                    @Override
                    public void onSentenceEnd(String text) {
                        // 试听无需字幕同步
                    }

                    @Override
                    public void onRoundFinished() {
                        queue.offer(EOF_MARKER);
                    }

                    @Override
                    public void onError(String message) {
                        Logger.w(TAG, "online audition failed: " + message);
                        stop(message == null || message.trim().isEmpty()
                                ? "在线试听失败，请检查网络与密钥"
                                : "在线试听失败：" + message);
                    }
                });

        String voiceId = agent.voiceId == null ? "" : agent.voiceId.trim();
        String apiVoice = voiceId.isEmpty()
                ? config.getTtsVoice()
                : TtsVoiceCatalog.resolveApiVoice(voiceId, config.getTtsModel());
        TtsVoiceCatalog.VoiceProfile vp = TtsVoiceCatalog.resolveVoiceProfile(voiceId, config.getTtsModel());
        NaturalSpeechController.ProsodyPlan plan =
                NaturalSpeechController.planForAuditionPreset(activePreset, vp);
        String instruction = activePreset == NaturalSpeechController.AuditionPreset.RAW_BASELINE
                ? ""
                : TtsVoiceCatalog.buildPersonaInstruction(voiceId, agent.dialect);
        client.setCallSeed(fixedAuditionSeed);
        client.setVoiceProfile(apiVoice, instruction);
        client.setRoundProsody(plan.rate, plan.pitch, plan.sceneCue);

        synchronized (lock) {
            playing = true;
            ttsClient = client;
            audioQueue = queue;
            audioExecutor = executor;
        }

        executor.execute(() -> playLoop(sampleRate, queue));
        notifyState(true, String.format(Locale.US,
                "正在合成 [%s]（rate=%.2f · pitch=%.2f · %dHz · seed=%d）…",
                activePreset.label, plan.rate, plan.pitch, sampleRate, fixedAuditionSeed));

        String name = agent.shortName == null || agent.shortName.trim().isEmpty()
                ? FormatUtil.orDash(agent.name) : agent.shortName.trim();
        List<String> lines = new ArrayList<>();
        if (fiveSceneMode) {
            lines.add("喂，您好，我这边是慧欣的" + name + "。");
            lines.add("这个具体是按门店规模来配的，普通单店的话成本并不高。");
            lines.add("老客这边刚好有个八折和免费上门巡检，发您对照看一眼？");
            lines.add("没事，暂时不用也不着急，我就不占用您时间了。");
            lines.add("好的，那先不打扰您忙，回头有需要随时找我们。");
        } else {
            String sample = agent.openingText == null || agent.openingText.trim().isEmpty()
                    ? ("喂，您好，我这边是慧欣的" + name + "。近期使用还顺手吗？")
                    : (agent.openingText.trim() + " 这月老客回访一下最近使用顺不顺手。");
            lines.addAll(TtsTextSanitizer.splitForStreaming(
                    TtsTextSanitizer.normalizeForSpeech(TtsTextSanitizer.sanitize(sample))));
            if (lines.isEmpty()) {
                lines.add(sample);
            }
        }
        client.speak(lines);
    }

    private void playLoop(int sampleRate, BlockingQueue<byte[]> queue) {
        AudioTrack track = null;
        try {
            int minBuf = AudioTrack.getMinBufferSize(
                    sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf > 0 ? minBuf * 2 : 8192, sampleRate / 2);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(bufSize)
                    .build();
            track.play();
            while (playing) {
                byte[] chunk = queue.poll(300L, TimeUnit.MILLISECONDS);
                if (chunk == null) {
                    continue;
                }
                if (chunk == EOF_MARKER) {
                    Thread.sleep(300L);
                    break;
                }
                track.write(chunk, 0, chunk.length);
            }
            if (playing) {
                stop("在线试听播放完成，可再次点击重听");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Throwable error) {
            Logger.w(TAG, "audition playback failed", error);
            if (playing) {
                stop("试听播放异常：" + error.getMessage());
            }
        } finally {
            if (track != null) {
                try {
                    track.pause();
                    track.flush();
                    track.release();
                } catch (Throwable ignored) {
                    // 释放阶段忽略底层状态异常
                }
            }
        }
    }

    void stop() {
        stop(null);
    }

    private void stop(String finalStatus) {
        BailianTtsClient client;
        ExecutorService executor;
        BlockingQueue<byte[]> queue;
        synchronized (lock) {
            boolean wasPlaying = playing;
            playing = false;
            client = ttsClient;
            ttsClient = null;
            executor = audioExecutor;
            audioExecutor = null;
            queue = audioQueue;
            audioQueue = null;
            if (!wasPlaying && finalStatus == null) {
                return;
            }
        }
        if (queue != null) {
            queue.offer(EOF_MARKER);
        }
        if (client != null) {
            client.close();
        }
        if (executor != null) {
            executor.shutdownNow();
        }
        if (finalStatus != null) {
            notifyState(false, finalStatus);
        }
    }

    private void notifyState(boolean isPlaying, String statusText) {
        if (listener == null) {
            return;
        }
        mainHandler.post(() -> listener.onStateChanged(isPlaying, statusText));
    }
}
