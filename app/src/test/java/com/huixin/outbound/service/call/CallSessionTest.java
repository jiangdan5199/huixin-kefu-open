package com.huixin.outbound.service.call;

import androidx.annotation.NonNull;
import androidx.arch.core.executor.ArchTaskExecutor;
import androidx.arch.core.executor.TaskExecutor;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class CallSessionTest {

    @Before
    public void setUp() {
        ArchTaskExecutor.getInstance().setDelegate(new TaskExecutor() {
            @Override
            public void executeOnDiskIO(@NonNull Runnable runnable) {
                runnable.run();
            }

            @Override
            public void postToMainThread(@NonNull Runnable runnable) {
                runnable.run();
            }

            @Override
            public boolean isMainThread() {
                return true;
            }
        });
        CallSession.get().end();
    }

    @After
    public void tearDown() {
        CallSession.get().end();
        ArchTaskExecutor.getInstance().setDelegate(null);
    }

    @Test
    public void postEndCallbacksNeverResurrectIdleSession() {
        CallSession session = CallSession.get();
        session.begin(10L, 20L, 3L, "周晴", "", 9L, "王先生", "18730145847", 4);
        assertTrue(session.current().isActive());
        long seqAfterBegin = session.sessionSeq();

        session.updateState(CallSession.STATE_CONNECTED, "AI 自动托管中");
        assertEquals(CallSession.STATE_CONNECTED, session.current().state);
        assertTrue(session.current().connectedAtMs > 0L);

        session.updateStage(1, 4, "体验回访");
        session.updateSpeaking(true, false);
        session.appendTranscript(new TranscriptLine(
                TranscriptLine.ROLE_AI, "您好，请问方便吗", 500L, TranscriptLine.MARKER_NONE));
        assertEquals(1, session.transcript().size());

        // 通话结束：状态与 LiveData 立即归零
        session.end();
        assertFalse(session.current().isActive());
        assertEquals(CallSession.STATE_IDLE, session.current().state);
        assertEquals(0, session.current().durationSec(System.currentTimeMillis() + 60_000L));
        assertTrue(session.transcript().isEmpty());
        assertTrue(session.sessionSeq() > seqAfterBegin);

        CallSession.Snapshot observed = session.observe().getValue();
        assertNotNull(observed);
        assertEquals(CallSession.STATE_IDLE, observed.state);

        // 模拟引擎关闭后迟到的各类异步回调：绝对不能覆写 IDLE 状态或污染转写
        session.updateSpeaking(false, false);
        session.updateState(CallSession.STATE_CONNECTED, "ghost resurrection");
        session.updateStage(2, 4, "续费方案");
        session.updateIntentBanner("不应出现");
        session.setHumanTakeover(true);
        session.setMuted(true);
        session.updateMetrics(120L, 340L, 510L);
        session.appendTranscript(new TranscriptLine(
                TranscriptLine.ROLE_CUSTOMER, "迟到的转写", 1000L, TranscriptLine.MARKER_NONE));

        assertFalse(session.current().isActive());
        assertEquals(CallSession.STATE_IDLE, session.current().state);
        assertEquals(0L, session.current().connectedAtMs);
        assertTrue(session.transcript().isEmpty());

        CallSession.Snapshot afterRace = session.observe().getValue();
        assertNotNull(afterRace);
        assertEquals(CallSession.STATE_IDLE, afterRace.state);
        List<TranscriptLine> lines = session.observeTranscript().getValue();
        assertNotNull(lines);
        assertTrue(lines.isEmpty());
    }

    @Test
    public void rollbackUnplayedAiLinesOnlyRemovesTrailingAiLinesPreservingCustomerTurn() {
        CallSession session = CallSession.get();
        session.begin(10L, 20L, 3L, "周晴", "", 9L, "李总", "18730145847", 4);
        session.updateState(CallSession.STATE_CONNECTED, "通话中");

        session.appendTranscript(new TranscriptLine(
                TranscriptLine.ROLE_CUSTOMER, "嗯。", 21000L, TranscriptLine.MARKER_NONE));
        session.appendTranscript(new TranscriptLine(
                TranscriptLine.ROLE_AI, "就是师傅上门给您检查一下设备。", 51000L, TranscriptLine.MARKER_NONE));
        session.appendTranscript(new TranscriptLine(
                TranscriptLine.ROLE_AI, "您看方便吗？", 51200L, TranscriptLine.MARKER_NONE));
        assertEquals(3, session.transcript().size());

        session.rollbackUnplayedAiLinesOnly();
        assertEquals(1, session.transcript().size());
        assertEquals(TranscriptLine.ROLE_CUSTOMER, session.transcript().get(0).role);
        assertEquals("嗯。", session.transcript().get(0).text);

        // 末尾已是客户气泡时再次调用不得误删客户转写
        session.rollbackUnplayedAiLinesOnly();
        assertEquals(1, session.transcript().size());
    }
}
