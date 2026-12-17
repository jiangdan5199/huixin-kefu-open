package com.huixin.outbound.service.ai;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BargeInSpeechTrackerTest {

    @Test
    public void snapshotEstimatesSpokenPrefixAndUnspokenRemainderMidPlayback() {
        BargeInSpeechTracker tracker = new BargeInSpeechTracker();
        tracker.onTextSentToTts("您好陈先生，我们主要帮做外贸的老板自动筛选意向客户。");
        tracker.onTextSentToTts("请问您平时大概怎么获客呢？");
        // 8000Hz 16-bit mono = 16000 bytes/sec；模拟 TTS 共合成 6 秒 PCM
        tracker.onAudioReceived(96000, 8000);
        tracker.onTtsFinished();

        BargeInSpeechTracker.InterruptedSpeech snap = tracker.snapshotOnBargeIn(
                1500L, "您好陈先生，我们主要帮做外贸的老板自动筛选意向客户。请问您平时大概怎么获客呢？", "");
        assertTrue(snap.anythingSpoken);
        assertTrue(snap.spokenPrefix.length() >= 8 && snap.spokenPrefix.length() <= 14);
        assertTrue(snap.unspokenRemainder.contains("怎么获客"));
        assertTrue(snap.spokenRatio > 0.1d && snap.spokenRatio < 0.5d);

        String formatted = BargeInSpeechTracker.formatInterruptedHistory(snap);
        assertTrue(formatted.contains("[在此处被客户打断]"));
        assertTrue(formatted.contains("未说出口："));
    }

    @Test
    public void snapshotReturnsEmptySpokenPrefixBeforeAudibleThreshold() {
        BargeInSpeechTracker tracker = new BargeInSpeechTracker();
        tracker.onTextSentToTts("您好陈先生，");
        BargeInSpeechTracker.InterruptedSpeech snap = tracker.snapshotOnBargeIn(
                40L, "", "稍后为您详细介绍。");
        assertFalse(snap.anythingSpoken);
        assertEquals("", snap.spokenPrefix);
        assertTrue(snap.unspokenRemainder.contains("您好陈先生"));
        assertTrue(snap.unspokenRemainder.contains("稍后为您详细介绍"));
    }

    @Test
    public void applyBargeInToHistoryHandlesInPlaceReplaceAppendAndRemove() {
        List<BailianLlmClient.Message> history = new ArrayList<>();
        history.add(BailianLlmClient.Message.user("你们是做什么的？"));
        history.add(BailianLlmClient.Message.assistant("完整回复原本内容很长很长。"));

        BargeInSpeechTracker.InterruptedSpeech mid =
                new BargeInSpeechTracker.InterruptedSpeech("完整回复", "原本内容很长很长。", 0.3d, true);
        String lastAi = BargeInSpeechTracker.applyBargeInToHistory(history, 1, "上一句", mid);
        assertEquals("完整回复……（被客户打断）", lastAi);
        assertEquals(2, history.size());
        assertTrue(history.get(1).content.contains("[在此处被客户打断]"));

        // 尚未发出声音即被打断：撤销草稿历史条目并恢复上一句
        BargeInSpeechTracker.InterruptedSpeech none =
                new BargeInSpeechTracker.InterruptedSpeech("", "原本内容", 0.0d, false);
        String reverted = BargeInSpeechTracker.applyBargeInToHistory(history, 1, "开场问候", none);
        assertEquals("开场问候", reverted);
        assertEquals(1, history.size());

        // 流式尚未写入 history 就被打断：追加已说出的被打断片段
        String appended = BargeInSpeechTracker.applyBargeInToHistory(history, -1, "开场问候", mid);
        assertEquals("完整回复……（被客户打断）", appended);
        assertEquals(2, history.size());
    }

    @Test
    public void backchannelMatcherExemptsFillersButRejectsSubstantiveQuestions() {
        List<String> fillers = Arrays.asList("嗯嗯", "嗯好嘞", "好嘞", "好的", "嗯", "哦");
        assertTrue(BargeInSpeechTracker.isBackchannel(fillers,
                BargeInSpeechTracker.normalizeForBargeIn("嗯嗯，好的")));
        assertTrue(BargeInSpeechTracker.isBackchannel(fillers,
                BargeInSpeechTracker.normalizeForBargeIn("嗯好嘞")));
        assertFalse(BargeInSpeechTracker.isBackchannel(fillers,
                BargeInSpeechTracker.normalizeForBargeIn("多少钱")));
        assertFalse(BargeInSpeechTracker.isBackchannel(fillers,
                BargeInSpeechTracker.normalizeForBargeIn("不需要别打了")));
    }
}
