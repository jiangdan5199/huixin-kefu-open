package com.huixin.outbound.service.ai;

import com.huixin.outbound.service.ai.dto.IntentClassification;

/**
 * 闲聊/偏题状态跟踪器：
 * 1) 识别为 SMALL_TALK 或 FILLER 时不计入阶段推进有效轮数，防止未完成阶段被提前跳过；
 * 2) 随连续闲聊次数递增输出 1/2/3 阶拉回指令（共情接话 → 收敛聚焦 → 温和给台阶）。
 */
final class SmallTalkStateTracker {

    private int consecutiveSmallTalk;
    private int totalSmallTalk;

    synchronized void reset() {
        consecutiveSmallTalk = 0;
        totalSmallTalk = 0;
    }

    /**
     * 更新分类状态。
     *
     * @return 0=回到主线，-1=纯语气词/空白附和，1/2/3=闲聊阶梯档位
     */
    synchronized int onClassification(IntentClassification classification, boolean silenceProbe) {
        if (silenceProbe || classification == null) {
            return 0;
        }
        if (IntentRoutingHelper.isSmallTalk(classification)) {
            consecutiveSmallTalk++;
            totalSmallTalk++;
            return Math.min(3, consecutiveSmallTalk);
        }
        if (IntentRoutingHelper.isFiller(classification)) {
            return -1;
        }
        consecutiveSmallTalk = 0;
        return 0;
    }

    /** 仅正面业务回复计入阶段推进轮数；闲聊与纯附和均不消耗主线推进配额。 */
    static boolean shouldConsumeStageTurn(IntentClassification classification) {
        return classification == null
                || (!IntentRoutingHelper.isSmallTalk(classification)
                && !IntentRoutingHelper.isFiller(classification));
    }

    synchronized int getConsecutiveSmallTalk() {
        return consecutiveSmallTalk;
    }

    synchronized int getTotalSmallTalk() {
        return totalSmallTalk;
    }

    static String bridgeInstruction(AiRuntimeConfig aiConfig, int tier) {
        if (tier <= 1) {
            return aiConfig.instruction("smallTalkBridge1",
                    "客户当前开启了轻松闲聊。请先用半句自然接住对方话头并简短共鸣，随后用顺滑转折词轻巧拉回本阶段任务。");
        }
        if (tier == 2) {
            return aiConfig.instruction("smallTalkBridge2",
                    "客户已连续两次偏离主线。请一句话极简认可带过闲聊，绝不继续展开新话题，立即礼貌拉回本阶段核心提问。");
        }
        return aiConfig.instruction("smallTalkBridge3",
                "客户已多次闲聊未进入正题。温柔礼貌结束闲聊，给客户提供一个改约时间或先发简版资料的台阶。");
    }
}
