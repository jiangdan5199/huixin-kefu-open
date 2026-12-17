package com.huixin.outbound.service.ai;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Request;
import okhttp3.WebSocket;
import okio.ByteString;

public class BailianTtsAndTurnMetricsTest {

    private static final class RecordingWebSocket implements WebSocket {
        final AtomicInteger closeCalls = new AtomicInteger();
        final List<String> sentMessages = new ArrayList<>();
        final boolean sendResult;

        RecordingWebSocket(boolean sendResult) {
            this.sendResult = sendResult;
        }

        @Override public Request request() {
            return new Request.Builder().url("https://example.com").build();
        }
        @Override public long queueSize() { return 0; }
        @Override public boolean send(String text) {
            if (sendResult) sentMessages.add(text);
            return sendResult;
        }
        @Override public boolean send(ByteString bytes) { return sendResult; }
        @Override public boolean close(int code, String reason) {
            closeCalls.incrementAndGet();
            return true;
        }
        @Override public void cancel() { closeCalls.incrementAndGet(); }
    }

    @Test
    public void cancelRoundPreservesIdleSocketAndPromotesStandbyOnlyWhenActive() {
        AtomicInteger roundFinished = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        BailianTtsClient client = new BailianTtsClient(null, BailianAsrClient.defaultHttpClient(),
                new BailianTtsClient.Listener() {
                    @Override public void onRoundStarted(String taskId) {}
                    @Override public void onAudio(byte[] pcm) {}
                    @Override public void onSentenceBegin(String text) {}
                    @Override public void onSentenceEnd(String text) {}
                    @Override public void onRoundFinished() { roundFinished.incrementAndGet(); }
                    @Override public void onError(String message) { errors.incrementAndGet(); }
                });
        client.setStandbyEnabled(false);

        RecordingWebSocket primary = new RecordingWebSocket(true);
        RecordingWebSocket standby = new RecordingWebSocket(true);
        client.attachSocketsForTest(primary, standby);

        // 空闲状态 cancelRound：绝不关闭健康 socket
        client.cancelRound();
        Assert.assertEquals(0, primary.closeCalls.get());
        Assert.assertEquals(0, standby.closeCalls.get());
        Assert.assertTrue(client.hasActiveSocketForTest());

        // 在途轮次 cancelRound：关闭旧主连接并无感晋升 standby 为热主连接
        client.setRoundActiveForTest("task_active_1", true);
        client.cancelRound();
        Assert.assertEquals(1, primary.closeCalls.get());
        Assert.assertTrue(client.hasActiveSocketForTest());

        // cancelRound 后迟到到达的陈旧 task-failed 不得误触发 onRoundFinished 或 onError
        client.deliverTextEventForTest("{\"header\":{\"event\":\"task-failed\",\"task_id\":\"task_active_1\",\"error_message\":\"stale\"}}");
        Assert.assertEquals(0, roundFinished.get());
        Assert.assertEquals(0, errors.get());

        client.close();
        Assert.assertEquals(1, standby.closeCalls.get());
    }

    @Test
    public void turnMetricsRecordsOncePerEndAtAndSupportsDisarm() throws Exception {
        TurnMetrics.reset();
        Assert.assertEquals(-1L, TurnMetrics.lastGapMs());

        long now = TurnMetrics.elapsedNowMs();
        TurnMetrics.onCustomerIpuStart();
        TurnMetrics.onCustomerIpuEndAt(Math.max(1L, now - 150L));
        TurnMetrics.onAiFirstAudible();
        long recorded = TurnMetrics.lastGapMs();
        Assert.assertTrue("expected gap >= 140ms including endpoint delay, got " + recorded, recorded >= 140L);

        // 同一轮后续首帧重复回调不应覆盖
        TurnMetrics.onAiFirstAudible();
        Assert.assertEquals(recorded, TurnMetrics.lastGapMs());

        // disarm 后再触发不应记分
        TurnMetrics.onCustomerIpuEndAt(Math.max(1L, TurnMetrics.elapsedNowMs() - 50L));
        TurnMetrics.disarm();
        TurnMetrics.onAiFirstAudible();
        Assert.assertEquals(recorded, TurnMetrics.lastGapMs());
    }
}
