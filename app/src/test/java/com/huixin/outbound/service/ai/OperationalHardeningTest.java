package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.service.call.CallCostEstimator;
import com.huixin.outbound.service.call.CustomerDncPolicy;
import com.huixin.outbound.util.Logger;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Request;
import okhttp3.WebSocket;
import okio.ByteString;

/**
 * 验证本轮运营与稳定性加固项：
 * 1) 全局 DNC 拒访/错号拦截与解除边界；
 * 2) 单通成本估算器与毫元格式化；
 * 3) TTS 首帧前 task-failed 自动热备重连一次，二次失败必通知结束；
 * 4) 对话大脑客户前后纠偏口径识别。
 */
public class OperationalHardeningTest {

    private static final class RecordingSocket implements WebSocket {
        final List<String> sent = new ArrayList<>();
        final AtomicInteger closed = new AtomicInteger();

        @Override public Request request() {
            return new Request.Builder().url("https://example.com").build();
        }
        @Override public long queueSize() { return 0; }
        @Override public boolean send(String text) {
            sent.add(text);
            return true;
        }
        @Override public boolean send(ByteString bytes) { return true; }
        @Override public boolean close(int code, String reason) {
            closed.incrementAndGet();
            return true;
        }
        @Override public void cancel() { closed.incrementAndGet(); }
    }

    @Before
    public void setUp() {
        Logger.setEnabled(false);
    }

    @After
    public void tearDown() {
        Logger.setEnabled(true);
    }

    @Test
    public void dncPolicyBlocksExplicitRefusalWrongNumberAndInvalidStatusOnly() {
        CustomerEntity normal = new CustomerEntity();
        normal.followStatus = "待跟进";
        Assert.assertFalse(CustomerDncPolicy.isBlocked(normal));
        Assert.assertEquals("", CustomerDncPolicy.blockReason(normal));

        CustomerEntity refused = new CustomerEntity();
        refused.followStatus = "拒绝联系";
        Assert.assertTrue(CustomerDncPolicy.isBlocked(refused));
        Assert.assertTrue(CustomerDncPolicy.blockReason(refused).contains("拒绝联系"));

        CustomerEntity flagged = new CustomerEntity();
        flagged.doNotCall = true;
        flagged.dncReason = "客户要求停止外呼";
        Assert.assertTrue(CustomerDncPolicy.isBlocked(flagged));
        Assert.assertTrue(CustomerDncPolicy.blockReason(flagged).contains("客户要求停止外呼"));

        CustomerEntity wrongNum = new CustomerEntity();
        wrongNum.followStatus = "错号/非本人";
        Assert.assertTrue(CustomerDncPolicy.isBlocked(wrongNum));
    }

    @Test
    public void callCostEstimatorFormatsMilliYuanAccurately() {
        Assert.assertEquals(0, CallCostEstimator.estimateMilliYuan(0, 0L, 0L, 0L));
        int milli = CallCostEstimator.estimateMilliYuan(60, 4000L, 300L, 240L);
        // 60*0.25 + 4000*0.0012 + 300*0.003 + 240*0.15 = 15 + 4.8 + 0.9 + 36 = 56.7 -> 57 毫元 -> ¥0.06
        Assert.assertEquals(57, milli);
        Assert.assertEquals("¥0.06", CallCostEstimator.formatYuan(milli));
        Assert.assertEquals("¥1.25", CallCostEstimator.formatYuan(1250L));
    }

    @Test
    public void ttsTaskFailedBeforeAudioRetriesOnceOnStandbyThenCompletesError() {
        AtomicInteger finished = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        BailianConfig cfg = BailianConfig.createForTest("sk-test", "cn-beijing",
                "fun-asr-flash-8k-realtime", "deepseek-v4.1-flash-1017", "qwen-audio-3.1-tts-flash");
        BailianTtsClient client = new BailianTtsClient(cfg, BailianAsrClient.defaultHttpClient(),
                new BailianTtsClient.Listener() {
                    @Override public void onRoundStarted(String taskId) {}
                    @Override public void onAudio(byte[] pcm) {}
                    @Override public void onSentenceBegin(String text) {}
                    @Override public void onSentenceEnd(String text) {}
                    @Override public void onRoundFinished() { finished.incrementAndGet(); }
                    @Override public void onError(String message) { errors.incrementAndGet(); }
                });
        client.setStandbyEnabled(false);

        RecordingSocket primary = new RecordingSocket();
        RecordingSocket standby = new RecordingSocket();
        client.attachSocketsForTest(primary, standby);

        client.beginRound(1L);
        client.appendChunk("您好，确认一下时间。");
        client.endRound();

        // 从 primary 发送过的 run-task 消息里取出当前 task_id
        Assert.assertEquals(1, primary.sent.size());
        String firstTaskId = extractTaskId(primary.sent.get(0));
        client.deliverTextEventForTest("{\"header\":{\"event\":\"task-failed\",\"task_id\":\""
                + firstTaskId + "\",\"error_message\":\"transient\"}}");

        // 首帧前失败：关闭旧 primary、无感切到 standby 重发 run-task，不提前触发 onError/onRoundFinished
        Assert.assertEquals(1, primary.closed.get());
        Assert.assertEquals(1, standby.sent.size());
        Assert.assertEquals(0, errors.get());
        Assert.assertEquals(0, finished.get());

        // 若备用轮次再次失败：必须终止并同时回调 onError + onRoundFinished，防止下游永久挂死
        String secondTaskId = extractTaskId(standby.sent.get(0));
        client.deliverTextEventForTest("{\"header\":{\"event\":\"task-failed\",\"task_id\":\""
                + secondTaskId + "\",\"error_message\":\"fatal\"}}");
        Assert.assertEquals(1, errors.get());
        Assert.assertEquals(1, finished.get());
        client.close();
    }

    @Test
    public void brainFlagsContradictionCorrectionCue() {
        AdaptiveConversationBrain brain = new AdaptiveConversationBrain();
        CustomerCallProfile profile = new CustomerCallProfile();
        AgentStageEntity stage = new AgentStageEntity();
        stage.stageName = "需求摸底";

        brain.onCustomerTurn("不是这意思，我刚才说的是下周二不是明天", profile, stage, false, false, false);
        Assert.assertTrue(brain.formatPromptBlock().contains("[系统推测·口径校准]"));
    }

    private static String extractTaskId(String json) {
        int idx = json.indexOf("\"task_id\":\"");
        int start = idx + "\"task_id\":\"".length();
        int end = json.indexOf('"', start);
        return json.substring(start, end);
    }
}
