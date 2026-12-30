package com.huixin.outbound.service.ai;

import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

public class LowCostHumanizationTest {

    private static byte[] constantFrame(int samples, short value) {
        byte[] pcm = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            pcm[i * 2] = (byte) (value & 0xFF);
            pcm[i * 2 + 1] = (byte) ((value >> 8) & 0xFF);
        }
        return pcm;
    }

    private static byte[] sineFrame(int samples, int sampleRate, double freqHz, double amp) {
        byte[] pcm = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            short v = (short) Math.round(Math.sin(2.0 * Math.PI * freqHz * i / sampleRate) * amp);
            pcm[i * 2] = (byte) (v & 0xFF);
            pcm[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return pcm;
    }

    @Test
    public void asrSilenceGatePreservesHangoverPreRollAndKeepalive() {
        AsrSilenceGate gate = new AsrSilenceGate(8000, 300L, 1800L, 5000L);
        byte[] silence = constantFrame(160, (short) 0); // 20ms at 8kHz
        byte[] voice = sineFrame(160, 8000, 400.0, 2000.0);

        // 通话初始 1800ms 内放行
        for (long t = 0; t <= 1800L; t += 20L) {
            Assert.assertEquals(1, gate.filter(silence, 500.0, t).size());
        }
        // 超过 hangover 后进入关门静音裁剪态
        Assert.assertTrue(gate.filter(silence, 500.0, 1820L).isEmpty());
        Assert.assertTrue(gate.filter(silence, 500.0, 2000L).isEmpty());
        Assert.assertFalse(gate.isOpen());

        // 连续静默达到 keepaliveMs 时放行 1 帧心跳
        Assert.assertEquals(1, gate.filter(silence, 500.0, 6800L).size());

        // 模拟 20 帧带序号静音后突发人声：应先按序补发最近 15 帧(300ms) pre-roll 再发当前语音帧
        for (int i = 1; i <= 20; i++) {
            byte[] markerSilence = constantFrame(160, (short) i);
            Assert.assertTrue(gate.filter(markerSilence, 500.0, 6800L + i * 20L).isEmpty());
        }
        List<byte[]> resumed = gate.filter(voice, 500.0, 7220L);
        Assert.assertTrue(gate.isOpen());
        Assert.assertEquals(16, resumed.size());
        Assert.assertEquals(6, resumed.get(0)[0]); // 第 1~5 帧被环形缓冲淘汰，保留第 6~20 帧
        Assert.assertEquals(20, resumed.get(14)[0]);
        Assert.assertSame(voice, resumed.get(15));
        Assert.assertTrue(gate.savedPercent() > 0);
    }

    @Test
    public void listenerClipCacheKeyAndMasteringWorkCleanly() {
        String k1 = ListenerBackchannelController.cacheFileName("m1", 8000, "v1", "ins", "bc", "嗯。");
        String k2 = ListenerBackchannelController.cacheFileName("m1", 8000, "v1", "ins", "filler", "嗯。");
        String k3 = ListenerBackchannelController.cacheFileName("m1", 16000, "v1", "ins", "bc", "嗯。");
        Assert.assertTrue(k1.endsWith(".pcm"));
        Assert.assertNotEquals(k1, k2);
        Assert.assertNotEquals(k1, k3);

        // 直流偏置在高通后应显著衰减
        byte[] dc = constantFrame(800, (short) 10000);
        byte[] hp = ListenerBackchannelController.masterPcm16(dc, 8000, 3200.0, 0.90);
        short tailSample = (short) ((hp[hp.length - 1] << 8) | (hp[hp.length - 2] & 0xFF));
        Assert.assertTrue("high-pass should suppress DC tail, got=" + tailSample, Math.abs(tailSample) < 500);

        // 满幅度信号经归一化与软限幅后不得发生整数溢出回绕
        byte[] loud = sineFrame(800, 8000, 500.0, 30000.0);
        byte[] limited = ListenerBackchannelController.masterPcm16(loud, 8000, 3200.0, 1.0);
        double outRms = AudioEnergyVad.rmsOf(limited);
        Assert.assertTrue("normalized output rms should be bounded, got=" + outRms,
                outRms > 1000.0 && outRms < 12000.0);

        // 垫场 clip 命中与未命中
        BailianConfig config = BailianConfig.createForTest("k", "cn-beijing", "asr", "llm", "tts");
        ListenerBackchannelController ctrl = new ListenerBackchannelController(config, new okhttp3.OkHttpClient());
        byte[] fillerPcm = sineFrame(160, 8000, 400.0, 2000.0);
        ctrl.setClipForTest("filler:哎，稍等。", fillerPcm);
        Assert.assertArrayEquals(fillerPcm, ctrl.getFillerClip("哎，稍等。"));
        Assert.assertNull(ctrl.getFillerClip("不存在的垫场"));
    }

    @Test
    public void updatedPromptsAvoidRoboticFillerAndUseOralBudget() throws Exception {
        Path fillerPath = Paths.get("src/main/assets/prompts/filler_lines.txt");
        List<String> fillerLines = Files.readAllLines(fillerPath, StandardCharsets.UTF_8);
        StringBuilder activeFillers = new StringBuilder();
        for (String line : fillerLines) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                activeFillers.append(trimmed).append('\n');
            }
        }
        String fillers = activeFillers.toString();
        Assert.assertFalse(fillers.contains("我看一下记录"));
        Assert.assertFalse(fillers.contains("我帮您看看"));
        Assert.assertTrue(fillers.contains("哎，稍等。"));

        Path mainPath = Paths.get("src/main/assets/prompts/system_prompt_main.txt");
        String mainPrompt = new String(Files.readAllBytes(mainPath), StandardCharsets.UTF_8);
        Assert.assertTrue(mainPrompt.contains("每轮最多用一次且不连续重复"));
        Assert.assertTrue(mainPrompt.contains("那我换个说法"));
    }

    @Test
    public void callMemorySkipsZeroResponseFaultCalls() {
        long now = System.currentTimeMillis();
        com.huixin.outbound.data.db.entity.CallAttemptEntity fault =
                new com.huixin.outbound.data.db.entity.CallAttemptEntity();
        fault.status = com.huixin.outbound.data.db.entity.CallAttemptEntity.STATUS_CONNECTED;
        fault.calledAt = now - 86_400_000L;
        fault.durationSec = 9;
        fault.customerTurnCount = 0;
        fault.summary = "AI自报身份并请求回访使用情况，客户全程无应答，通话无有效信息";
        fault.slotsJson = "{}";

        com.huixin.outbound.data.db.entity.CallAttemptEntity real =
                new com.huixin.outbound.data.db.entity.CallAttemptEntity();
        real.status = com.huixin.outbound.data.db.entity.CallAttemptEntity.STATUS_CONNECTED;
        real.calledAt = now - 172_800_000L;
        real.durationSec = 60;
        real.customerTurnCount = 3;
        real.intentGrade = "C";
        real.summary = "客户询问续费优惠，要求核实购买记录后回电";
        real.slotsJson = "{}";

        String memOnlyFault = CallMemoryLoader.formatMemoryBlock(
                java.util.Collections.singletonList(fault), null, now);
        Assert.assertEquals("", memOnlyFault);

        String memMixed = CallMemoryLoader.formatMemoryBlock(
                java.util.Arrays.asList(real, fault), null, now);
        Assert.assertTrue(memMixed.contains("询问续费优惠"));
        Assert.assertFalse(memMixed.contains("全程无应答"));
    }
}
