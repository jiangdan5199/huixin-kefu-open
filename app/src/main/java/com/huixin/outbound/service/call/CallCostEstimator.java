package com.huixin.outbound.service.call;

import java.util.Locale;

/**
 * 单通通话模型与语音参考成本估算器（纯本地按公开阶梯单价粗略估算，非财务对账单）。
 *
 * <p>估算基准（单位：毫元 = 0.001 元，以整数落库避免浮点误差）：
 * <ul>
 *   <li>实时 ASR：约 0.25 毫元/秒（约 0.015 元/分钟）</li>
 *   <li>LLM（qwen-plus 级别中文按约 1.5 字/token）：输入约 0.0012 毫元/字，输出约 0.0030 毫元/字</li>
 *   <li>流式 TTS（cosyvoice/qwen-tts 级别）：约 0.15 毫元/字</li>
 * </ul>
 */
public final class CallCostEstimator {

    private static final double ASR_MILLI_YUAN_PER_SEC = 0.25d;
    private static final double LLM_IN_MILLI_YUAN_PER_CHAR = 0.0012d;
    private static final double LLM_OUT_MILLI_YUAN_PER_CHAR = 0.0030d;
    private static final double TTS_MILLI_YUAN_PER_CHAR = 0.15d;

    private CallCostEstimator() {
    }

    /** 计算单通估算费用（单位：毫元，即 0.001 元）。未接通且无语音/大模型消耗时返回 0。 */
    public static int estimateMilliYuan(int connectedDurationSec, long llmInputChars,
                                        long llmOutputChars, long ttsInputChars) {
        long sec = Math.max(0, connectedDurationSec);
        long inChars = Math.max(0L, llmInputChars);
        long outChars = Math.max(0L, llmOutputChars);
        long ttsChars = Math.max(0L, ttsInputChars);
        if (sec == 0L && inChars == 0L && outChars == 0L && ttsChars == 0L) {
            return 0;
        }
        double milli = sec * ASR_MILLI_YUAN_PER_SEC
                + inChars * LLM_IN_MILLI_YUAN_PER_CHAR
                + outChars * LLM_OUT_MILLI_YUAN_PER_CHAR
                + ttsChars * TTS_MILLI_YUAN_PER_CHAR;
        return Math.max(1, (int) Math.round(milli));
    }

    /** 格式化毫元为人民币展示文案，例如 {@code ¥0.18}。 */
    public static String formatYuan(long milliYuan) {
        double yuan = Math.max(0L, milliYuan) / 1000.0d;
        return String.format(Locale.CHINA, "¥%.2f", yuan);
    }
}
