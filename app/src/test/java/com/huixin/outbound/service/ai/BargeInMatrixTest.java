package com.huixin.outbound.service.ai;

import com.huixin.outbound.util.Logger;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 覆盖打断定位精度、三级打断、words 时间戳解析与轮次屏障的 8 项验收矩阵测试。
 */
public class BargeInMatrixTest {

    @Before
    public void setUp() {
        Logger.setEnabled(false);
    }

    @After
    public void tearDown() {
        Logger.setEnabled(true);
    }

    @Test
    public void segmentAndWordTimestampAlignmentEliminatesCrossSentenceDrift() {
        BargeInSpeechTracker tracker = new BargeInSpeechTracker();
        tracker.beginRound(101L);

        String seg0 = "喂，您好呀。"; // 刻意拉长至 1800ms
        String seg1 = "老板您目前线上获客主要靠短视频还是付费推广？"; // 按词级定位
        tracker.onTextSentToTts(seg0 + seg1);

        tracker.onSentenceBegin(seg0, 0L, 101L);
        tracker.onAudioReceived(28800, 8000, 101L); // 1800ms
        tracker.onSentenceEnd(seg0, 1800L, Collections.emptyList(), 101L);

        List<BailianTtsClient.WordTimestamp> words = Arrays.asList(
                new BailianTtsClient.WordTimestamp("老板", 0, 2, 1800L, 2100L),
                new BailianTtsClient.WordTimestamp("您目前", 2, 5, 2100L, 2500L),
                new BailianTtsClient.WordTimestamp("线上获客", 5, 9, 2500L, 3000L),
                new BailianTtsClient.WordTimestamp("主要靠", 9, 12, 3000L, 3300L),
                new BailianTtsClient.WordTimestamp("短视频", 12, 15, 3300L, 3700L),
                new BailianTtsClient.WordTimestamp("还是付费推广？", 15, 22, 3700L, 4600L)
        );
        tracker.onSentenceBegin(seg1, 1800L, 101L);
        tracker.onAudioReceived(44800, 8000, 101L); // +2800ms = 4600ms
        tracker.onSentenceEnd(seg1, 4600L, words, 101L);
        tracker.onTtsFinished();

        // 在 3600ms（刚播完“短视频”）被打断，必须精确到“短视频”后而不是“短”或越界到“付费推广”
        BargeInSpeechTracker.InterruptedSpeech snap = tracker.snapshotOnBargeIn(
                3600L, 4600L, seg0 + seg1, "");
        Assert.assertTrue(snap.anythingSpoken);
        Assert.assertEquals("喂，您好呀。老板您目前线上获客主要靠短视频", snap.spokenPrefix);
        Assert.assertEquals("还是付费推广？", snap.unspokenRemainder);

        // 无 words 时退回分句本身毫秒比例（不跨越缓慢首句漂移）
        BargeInSpeechTracker spanOnly = new BargeInSpeechTracker();
        spanOnly.beginRound(103L);
        spanOnly.onTextSentToTts(seg0 + seg1);
        spanOnly.onSentenceBegin(seg0, 0L, 103L);
        spanOnly.onSentenceEnd(seg0, 1800L, Collections.emptyList(), 103L);
        spanOnly.onSentenceBegin(seg1, 1800L, 103L);
        spanOnly.onSentenceEnd(seg1, 4600L, Collections.emptyList(), 103L);
        BargeInSpeechTracker.InterruptedSpeech spanSnap = spanOnly.snapshotOnBargeIn(
                3200L, 4600L, seg0 + seg1, "");
        Assert.assertTrue(spanSnap.spokenPrefix.startsWith(seg0));
        Assert.assertFalse(spanSnap.unspokenRemainder.contains(seg0));

        // 句子开头未过可听阈值 & LLM 尚未生成尾部就被打断：绝不把未生成/未播文字误记为已说
        BargeInSpeechTracker headCut = new BargeInSpeechTracker();
        headCut.beginRound(104L);
        headCut.onTextSentToTts("老板您好");
        BargeInSpeechTracker.InterruptedSpeech headSnap = headCut.snapshotOnBargeIn(50L, 200L, "", "后续未成句");
        Assert.assertFalse(headSnap.anythingSpoken);
        Assert.assertEquals("", headSnap.spokenPrefix);
        Assert.assertTrue(headSnap.unspokenRemainder.contains("老板您好"));

        // 句尾即将结束前被打断：保留剩余尾部
        BargeInSpeechTracker trackerNearEnd = new BargeInSpeechTracker();
        trackerNearEnd.beginRound(102L);
        String tailSeg = "您看这周方便加微看下吗？";
        trackerNearEnd.onTextSentToTts(seg0 + tailSeg);
        trackerNearEnd.onSentenceBegin(seg0, 0L, 102L);
        trackerNearEnd.onSentenceEnd(seg0, 1200L, Collections.emptyList(), 102L);
        trackerNearEnd.onSentenceBegin(tailSeg, 1200L, 102L);
        trackerNearEnd.onSentenceEnd(tailSeg, 3000L, Collections.emptyList(), 102L);
        BargeInSpeechTracker.InterruptedSpeech endSnap = trackerNearEnd.snapshotOnBargeIn(
                2550L, 3000L, seg0 + tailSeg, "");
        Assert.assertTrue(endSnap.spokenPrefix.startsWith(seg0));
        Assert.assertFalse(endSnap.unspokenRemainder.isEmpty());
        Assert.assertTrue(endSnap.spokenRatio < 1.0d);
    }

    @Test
    public void threeStageSoftBargeInHandlesPauseResumeQuestionsAndLowVadTimeoutFallback() {
        AtomicInteger bargeIns = new AtomicInteger();
        AtomicBoolean softPaused = new AtomicBoolean();
        AtomicLong activePendingMs = new AtomicLong(1200L);
        AtomicLong playedMs = new AtomicLong(500L);

        BailianConfig cfg = BailianConfig.createForTest("sk-test", "cn-beijing",
                "fun-asr-flash-8k-realtime", "deepseek-v4.1-flash-1017", "qwen-audio-3.1-tts-flash");
        BargeInSpeechTracker.BackchannelWordLists bc = new BargeInSpeechTracker.BackchannelWordLists(
                Arrays.asList("嗯", "哦"), Arrays.asList("好", "行"));

        final List<Runnable> scheduled = new ArrayList<>();
        BailianDuplexVoiceEngine.UiScheduler scheduler = new BailianDuplexVoiceEngine.UiScheduler() {
            @Override public void postDelayed(Runnable r, long delayMs) { scheduled.add(r); }
            @Override public void removeCallbacks(Runnable r) { scheduled.remove(r); }
            @Override public void clearAll() { scheduled.clear(); }
        };

        BailianDuplexVoiceEngine engine = new BailianDuplexVoiceEngine(cfg, new BailianDuplexVoiceEngine.Listener() {
            @Override public void onAsrStarted() {}
            @Override public void onAsrPartial(String text) {}
            @Override public void onAsrFinal(String text, long beginMs, long endMs) {}
            @Override public void onAiSentence(String sentence) {}
            @Override public void onAiAudio(byte[] pcm) {}
            @Override public void onAiRoundFinished() {}
            @Override public void onBargeIn(BargeInSpeechTracker.InterruptedSpeech speech) { bargeIns.incrementAndGet(); }
            @Override public void onError(String message) {}
            @Override public void onMetrics(BailianDuplexVoiceEngine.Metrics metrics) {}
        }, bc, Collections.emptyList(), scheduler);

        engine.setInterruptLevel("低（仅明确打断）");
        engine.setAudioFlushControl(new BailianDuplexVoiceEngine.AudioFlushControl() {
            @Override public void flushAiPlayback() { activePendingMs.set(0L); softPaused.set(false); }
            @Override public void setSoftBargeInPause(boolean paused) { softPaused.set(paused); }
            @Override public BailianDuplexVoiceEngine.PlaybackSnapshot freezeAndFlushAiPlayback() {
                softPaused.set(false);
                activePendingMs.set(0L);
                return new BailianDuplexVoiceEngine.PlaybackSnapshot(playedMs.get(), 1200L, 1L);
            }
            @Override public boolean isAiPlaybackActive() { return activePendingMs.get() > 0L; }
            @Override public boolean isAiAudibleNow() { return activePendingMs.get() > 0L; }
            @Override public long pendingUplinkMs() { return activePendingMs.get(); }
            @Override public long getPlayedAiMs() { return playedMs.get(); }
        });

        // 构造连续高于门槛的有声 20ms PCM 帧（amplitude=3000），触发低档位 400ms VAD 第一级暂歇
        byte[] loudFrame = new byte[320];
        for (int i = 0; i < loudFrame.length; i += 2) {
            loudFrame[i] = (byte) (3000 & 0xFF);
            loudFrame[i + 1] = (byte) ((3000 >> 8) & 0xFF);
        }
        engine.setActiveReplyRoundGenForTest(1L);
        for (int i = 0; i < 20; i++) {
            engine.onDownlinkVadFrameForTest(loudFrame); // 20 * 20ms = 400ms
        }
        Assert.assertTrue("VAD trigger must immediately enter Stage-1 soft pause", softPaused.get());

        // 若仅为纯附和“嗯”，应退出决策窗并恢复播报而不计数正式打断
        engine.onAsrFinalForTest("嗯", 100L, 400L);
        Assert.assertFalse(softPaused.get());
        Assert.assertEquals(0, bargeIns.get());

        // 若带疑问语气“嗯？”，绝不能吞作附和，必须立即打断！
        engine.clearBargeInCooldownForTest();
        for (int i = 0; i < 20; i++) {
            engine.onDownlinkVadFrameForTest(loudFrame);
        }
        Assert.assertTrue(softPaused.get());
        engine.onAsrFinalForTest("嗯？", 500L, 900L);
        Assert.assertEquals(1, bargeIns.get());

        // 低灵敏度超时但 VAD 刚检测到持续人声时，“声音确认但文本未确认”容错触发打断而非吞音
        activePendingMs.set(1200L);
        engine.clearBargeInCooldownForTest();
        scheduled.clear();
        for (int i = 0; i < 20; i++) {
            engine.onDownlinkVadFrameForTest(loudFrame);
        }
        Assert.assertFalse(scheduled.isEmpty());
        scheduled.get(scheduled.size() - 1).run();
        Assert.assertEquals(2, bargeIns.get());
    }

    @Test
    public void staleTtsRoundAudioAndCallbacksRejectedAcrossEngine() {
        List<Long> deliveredAudioGens = new ArrayList<>();
        AtomicInteger bargeIns = new AtomicInteger();

        BailianConfig cfg = BailianConfig.createForTest("sk-test", "cn-beijing",
                "fun-asr-flash-8k-realtime", "deepseek-v4.1-flash-1017", "qwen-audio-3.1-tts-flash");
        BargeInSpeechTracker.BackchannelWordLists bc = new BargeInSpeechTracker.BackchannelWordLists(
                Arrays.asList("嗯", "哦"), Arrays.asList("好", "行"));

        BailianDuplexVoiceEngine engine = new BailianDuplexVoiceEngine(cfg, new BailianDuplexVoiceEngine.Listener() {
            @Override public void onAsrStarted() {}
            @Override public void onAsrPartial(String text) {}
            @Override public void onAsrFinal(String text, long beginMs, long endMs) {}
            @Override public void onAiSentence(String sentence) {}
            @Override public void onAiAudio(byte[] pcm) {}
            @Override public void onAiAudio(byte[] pcm, long roundGen) { deliveredAudioGens.add(roundGen); }
            @Override public void onAiRoundFinished() {}
            @Override public void onBargeIn(BargeInSpeechTracker.InterruptedSpeech speech) { bargeIns.incrementAndGet(); }
            @Override public void onError(String message) {}
            @Override public void onMetrics(BailianDuplexVoiceEngine.Metrics metrics) {}
        }, bc, Collections.emptyList(), new BailianDuplexVoiceEngine.UiScheduler() {
            @Override public void postDelayed(Runnable r, long delayMs) {}
            @Override public void removeCallbacks(Runnable r) {}
            @Override public void clearAll() {}
        });

        engine.setActiveReplyRoundGenForTest(10L);
        byte[] dummyPcm = new byte[320];
        engine.deliverTtsAudioForTest(dummyPcm, 9L);
        Assert.assertTrue(deliveredAudioGens.isEmpty());

        engine.deliverTtsAudioForTest(dummyPcm, 10L);
        Assert.assertEquals(Collections.singletonList(10L), deliveredAudioGens);

        engine.bargeIn();
        Assert.assertEquals(1, bargeIns.get());
        Assert.assertEquals(0L, engine.getActiveReplyRoundGenForTest());
        engine.setActiveReplyRoundGenForTest(11L);
        engine.deliverTtsAudioForTest(dummyPcm, 10L);
        engine.deliverTtsAudioForTest(dummyPcm, 11L);
        Assert.assertEquals(Arrays.asList(10L, 11L), deliveredAudioGens);
    }

    @Test
    public void ttsParserExtractsSentenceBeginEndAndWordTimestamps() {
        List<BailianTtsClient.WordTimestamp> receivedWords = new ArrayList<>();
        List<Long> beginOffsets = new ArrayList<>();
        List<Long> endOffsets = new ArrayList<>();

        BailianConfig cfg = BailianConfig.createForTest("sk-test", "cn-beijing",
                "fun-asr-flash-8k-realtime", "deepseek-v4.1-flash-1017", "qwen-audio-3.1-tts-flash");
        BailianTtsClient client = new BailianTtsClient(cfg, BailianAsrClient.defaultHttpClient(),
                new BailianTtsClient.Listener() {
                    @Override public void onRoundStarted(String taskId) {}
                    @Override public void onAudio(byte[] pcm) {}
                    @Override public void onSentenceBegin(String text) {}
                    @Override public void onSentenceBegin(String text, long offsetMs, long gen) {
                        beginOffsets.add(offsetMs);
                    }
                    @Override public void onSentenceEnd(String text) {}
                    @Override public void onSentenceEnd(String text, long offsetMs,
                                                        List<BailianTtsClient.WordTimestamp> words, long gen) {
                        endOffsets.add(offsetMs);
                        receivedWords.addAll(words);
                    }
                    @Override public void onRoundFinished() {}
                    @Override public void onError(String message) {}
                });

        client.setRoundActiveForTest("t_words_1", true);
        client.deliverTextEventForTest("{\"header\":{\"event\":\"sentence-begin\",\"task_id\":\"t_words_1\"},"
                + "\"payload\":{\"output\":{\"sentence\":{\"text\":\"你好老板\"}}}}");
        client.deliverTextEventForTest("{\"header\":{\"event\":\"sentence-end\",\"task_id\":\"t_words_1\"},"
                + "\"payload\":{\"output\":{\"sentence\":{\"text\":\"你好老板\","
                + "\"words\":[{\"text\":\"你好\",\"begin_index\":0,\"end_index\":2,\"begin_time\":0,\"end_time\":280},"
                + "{\"text\":\"老板\",\"begin_index\":2,\"end_index\":4,\"begin_time\":280,\"end_time\":620}]}}}}");

        Assert.assertEquals(1, beginOffsets.size());
        Assert.assertEquals(1, endOffsets.size());
        Assert.assertEquals(2, receivedWords.size());
        Assert.assertEquals("老板", receivedWords.get(1).text);
        Assert.assertEquals(620L, receivedWords.get(1).endTimeMs);
        client.close();
    }
}
