package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.service.call.TranscriptLine;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class BailianDuplexVoiceEngineBehaviorTest {

    private static final BailianDuplexVoiceEngine.UiScheduler NOOP_SCHEDULER =
            new BailianDuplexVoiceEngine.UiScheduler() {
                @Override public void postDelayed(Runnable r, long delayMs) {}
                @Override public void removeCallbacks(Runnable r) {}
                @Override public void clearAll() {}
            };

    private static final class RecordingListener implements BailianDuplexVoiceEngine.Listener {
        final List<String> dispatchedFinals = new ArrayList<>();
        final List<String> swallowedBackchannels = new ArrayList<>();
        final AtomicInteger bargeIns = new AtomicInteger();

        @Override public void onAsrStarted() {}
        @Override public void onAsrPartial(String text) {}
        @Override public void onAsrBackchannelWhileSpeaking(String text, boolean answerable) {
            swallowedBackchannels.add(text + ":" + answerable);
        }
        @Override public void onAsrFinal(String text, long beginMs, long endMs) {
            dispatchedFinals.add(text);
        }
        @Override public void onAiSentence(String sentence) {}
        @Override public void onAiAudio(byte[] pcm) {}
        @Override public void onAiRoundFinished() {}
        @Override public void onBargeIn(BargeInSpeechTracker.InterruptedSpeech speech) {
            bargeIns.incrementAndGet();
        }
        @Override public void onError(String message) {}
        @Override public void onMetrics(BailianDuplexVoiceEngine.Metrics metrics) {}
    }

    private static BailianConfig dummyConfig() {
        return new BailianConfigTestHelper().create();
    }

    @Test
    public void answerableBackchannelForwardedAfterAiStopsOrNearUtteranceEnd() {
        RecordingListener listener = new RecordingListener();
        BargeInSpeechTracker.BackchannelWordLists lists = new BargeInSpeechTracker.BackchannelWordLists(
                Arrays.asList("嗯", "哦", "在听"),
                Arrays.asList("好", "好的", "可以", "行"));
        BailianDuplexVoiceEngine engine = new BailianDuplexVoiceEngine(
                BailianConfigTestHelper.sample(), listener, lists, Collections.singletonList("嗯我想想"), NOOP_SCHEDULER);

        final AtomicInteger beginRoundCount = new AtomicInteger();
        final AtomicLong pendingMs = new AtomicLong(0L);
        final AtomicInteger audibleNow = new AtomicInteger(0);
        engine.setAudioFlushControl(new BailianDuplexVoiceEngine.AudioFlushControl() {
            @Override public void flushAiPlayback() { audibleNow.set(0); pendingMs.set(0L); }
            @Override public void beginReplyRound() { beginRoundCount.incrementAndGet(); audibleNow.set(0); pendingMs.set(0L); }
            @Override public boolean isAiPlaybackActive() { return pendingMs.get() > 0L; }
            @Override public boolean isAiAudibleNow() { return audibleNow.get() == 1 || pendingMs.get() > 0L; }
            @Override public long pendingUplinkMs() { return pendingMs.get(); }
            @Override public long getPlayedAiMs() { return 2000L; } // 即使历史累计时长很大也不得误判正在播报
        });

        // 1. 新请求开启后 hasAudibleAiPlayback 为 false；随后客户答“好”必须进入编排层
        engine.requestReply(Collections.emptyList(), null);
        Assert.assertEquals(1, beginRoundCount.get());
        Assert.assertFalse(engine.hasAudibleAiPlaybackForTest());
        engine.cancelReply();
        engine.onAsrFinalForTest("好。", 100L, 400L);
        engine.flushPendingTurnForTest();
        Assert.assertEquals(Collections.singletonList("好。"), listener.dispatchedFinals);

        // 2. 句尾尾音只剩 < 350ms 时，答“好的”同样不得吞掉
        audibleNow.set(1);
        pendingMs.set(200L);
        engine.onAsrFinalForTest("好的", 500L, 800L);
        engine.flushPendingTurnForTest();
        Assert.assertEquals(2, listener.dispatchedFinals.size());

        // 3. AI 仍在句中长篇播报（剩余 ≥ 350ms）时，“嗯”与“好”被识别为附和而不打断
        pendingMs.set(1500L);
        engine.onAsrFinalForTest("嗯", 900L, 1100L);
        engine.onAsrFinalForTest("好", 1200L, 1400L);
        Assert.assertEquals(Arrays.asList("嗯:false", "好:true"), listener.swallowedBackchannels);
        Assert.assertEquals(0, listener.bargeIns.get());

        // 4. 上行处于当前轮开播前的“喂”迟到 final 不触发 bargeIn
        engine.speakFixed("喂，您好，我这边是慧欣的周晴。");
        pendingMs.set(1200L);
        engine.onAsrFinalForTest("喂", 10L, 120L);
        Assert.assertEquals(0, listener.bargeIns.get());
        engine.stop();
    }

    @Test
    public void callMemoryLoaderFormatsConnectedAttemptsAndCustomerNote() {
        long now = System.currentTimeMillis();
        CallAttemptEntity missed = new CallAttemptEntity();
        missed.status = CallAttemptEntity.STATUS_MISSED;
        missed.summary = "未接通";

        CallAttemptEntity connected = new CallAttemptEntity();
        connected.status = CallAttemptEntity.STATUS_CONNECTED;
        connected.calledAt = now - 5L * 24L * 3600_000L;
        connected.intentGrade = "B";
        connected.summary = "客户说这周在装修，月底考虑续费";
        connected.slotsJson = "{\"称呼\":\"李总\"}";

        CustomerEntity customer = new CustomerEntity();
        customer.notesJson = "[{\"text\":\"要求发老客八折对比图\",\"createdAt\":1000}]";

        String memory = CallMemoryLoader.formatMemoryBlock(Arrays.asList(missed, connected), customer, now);
        Assert.assertTrue(memory.contains("5 天前通话（B类）"));
        Assert.assertTrue(memory.contains("客户说这周在装修"));
        Assert.assertTrue(memory.contains("李总"));
        Assert.assertTrue(memory.contains("要求发老客八折对比图"));
        Assert.assertFalse(memory.contains("未接通"));
        Assert.assertNotNull(TranscriptLine.MARKER_FILLER);
    }

    @Test
    public void preAudibleDownlinkNoiseDoesNotTriggerTimeoutBargeIn() {
        RecordingListener listener = new RecordingListener();
        BargeInSpeechTracker.BackchannelWordLists lists = new BargeInSpeechTracker.BackchannelWordLists(
                Arrays.asList("嗯", "哦"), Arrays.asList("好", "行"));
        final java.util.concurrent.atomic.AtomicReference<Runnable> pendingTimeout =
                new java.util.concurrent.atomic.AtomicReference<>();
        BailianDuplexVoiceEngine.UiScheduler captureScheduler = new BailianDuplexVoiceEngine.UiScheduler() {
            @Override public void postDelayed(Runnable r, long delayMs) { pendingTimeout.set(r); }
            @Override public void removeCallbacks(Runnable r) {
                if (pendingTimeout.get() == r) pendingTimeout.set(null);
            }
            @Override public void clearAll() { pendingTimeout.set(null); }
        };
        BailianDuplexVoiceEngine engine = new BailianDuplexVoiceEngine(
                BailianConfigTestHelper.sample(), listener, lists, Collections.emptyList(), captureScheduler);
        engine.setInterruptLevel("中（自然打断）");

        final AtomicInteger audibleNow = new AtomicInteger(0);
        final AtomicLong pendingMs = new AtomicLong(0L);
        final AtomicInteger softPauseCalls = new AtomicInteger(0);
        engine.setAudioFlushControl(new BailianDuplexVoiceEngine.AudioFlushControl() {
            @Override public void flushAiPlayback() { audibleNow.set(0); pendingMs.set(0L); }
            @Override public void beginReplyRound() { audibleNow.set(0); pendingMs.set(0L); }
            @Override public void setSoftBargeInPause(boolean paused) {
                if (paused) softPauseCalls.incrementAndGet();
            }
            @Override public boolean isAiPlaybackActive() { return pendingMs.get() > 0L; }
            @Override public boolean isAiAudibleNow() { return audibleNow.get() == 1 || pendingMs.get() > 0L; }
            @Override public long pendingUplinkMs() { return pendingMs.get(); }
            @Override public long getPlayedAiMs() { return audibleNow.get() == 1 ? 120L : 0L; }
        });

        byte[] loudFrame = new byte[1600];
        for (int i = 0; i < loudFrame.length; i += 2) {
            loudFrame[i] = (byte) (4000 & 0xff);
            loudFrame[i + 1] = (byte) ((4000 >> 8) & 0xff);
        }

        // 1. AI 尚未真正出声（played=0 / pending=0）时，背景杂音不得打开打断窗口
        engine.requestReply(Collections.emptyList(), null);
        Assert.assertFalse(engine.hasAudibleAiPlaybackForTest());
        for (int i = 0; i < 10; i++) {
            engine.onDownlinkVadFrameForTest(loudFrame);
        }
        Assert.assertEquals(0, softPauseCalls.get());
        Assert.assertEquals(0, listener.bargeIns.get());

        // 2. 若开窗后定时器触发前播报状态归零且无 ASR partial，超时不得触发幽灵 bargeIn
        audibleNow.set(1);
        pendingMs.set(1200L);
        for (int i = 0; i < 10; i++) {
            engine.onDownlinkVadFrameForTest(loudFrame);
        }
        Assert.assertTrue(softPauseCalls.get() >= 1);
        Runnable timeout = pendingTimeout.get();
        Assert.assertNotNull(timeout);
        audibleNow.set(0);
        pendingMs.set(0L);
        timeout.run();
        Assert.assertEquals(0, listener.bargeIns.get());

        // 3. 短促咳嗽/清嗓（300ms 后恢复安静且无 ASR 文本）超时后应恢复播报，不得误打断
        engine.clearBargeInCooldownForTest();
        audibleNow.set(1);
        pendingMs.set(1500L);
        for (int i = 0; i < 3; i++) {
            engine.onDownlinkVadFrameForTest(loudFrame);
        }
        Runnable coughTimeout = pendingTimeout.get();
        Assert.assertNotNull(coughTimeout);
        try {
            Thread.sleep(400L);
        } catch (InterruptedException ignored) {}
        coughTimeout.run();
        Assert.assertEquals(0, listener.bargeIns.get());

        // 4. AI 真正持续播报时，持续语音触发门槛且超时仍活跃应正常触发 bargeIn
        engine.clearBargeInCooldownForTest();
        audibleNow.set(1);
        pendingMs.set(1500L);
        for (int i = 0; i < 10; i++) {
            engine.onDownlinkVadFrameForTest(loudFrame);
        }
        Runnable activeTimeout = pendingTimeout.get();
        Assert.assertNotNull(activeTimeout);
        activeTimeout.run();
        Assert.assertEquals(1, listener.bargeIns.get());
        engine.stop();
    }

    @Test
    public void acousticEchoDetectionAndShortPlanAliasesWorkCleanly() {
        Assert.assertTrue(BailianDuplexVoiceEngine.isLikelyAcousticEcho(
                "您好我是慧欣的周晴",
                "您好，我是慧欣的周晴，想回访下最近的使用情况。"));
        Assert.assertFalse(BailianDuplexVoiceEngine.isLikelyAcousticEcho(
                "你们加盟费多少钱",
                "您好，我是慧欣的周晴，想回访下最近的使用情况。"));

        TurnPlan shortPlan = TurnPlan.parseHeader(
                "@plan{act=EMPATHY,tone=正常,sent=neg,conc=费用偏高,gap=无,adv=false,end=false,chk=先共情}");
        Assert.assertEquals("EMPATHY", shortPlan.act);
        Assert.assertEquals("neg", shortPlan.sentiment);
        Assert.assertEquals("费用偏高", shortPlan.concern);
    }

    private static final class BailianConfigTestHelper {
        static BailianConfig sample() {
            return BailianConfig.createForTest("test-key", "cn-beijing",
                    "fun-asr-flash-8k-realtime", "deepseek-v4.1-flash-1017", "qwen-audio-3.1-tts-flash");
        }
        BailianConfig create() { return sample(); }
    }
}
