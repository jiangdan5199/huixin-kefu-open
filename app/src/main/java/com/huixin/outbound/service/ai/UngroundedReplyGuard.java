package com.huixin.outbound.service.ai;

import java.util.regex.Pattern;

/**
 * 播报前防幻觉校验：在「知识库未命中 + 客户问及价格/政策」高风险轮次，
 * 拦截未经知识库背书的具体报价、折扣、年限或收益承诺，防止口头乱报。
 */
public final class UngroundedReplyGuard {

    public static final String SAFE_FALLBACK =
            "具体的费用和政策标准我先帮您记下来，挂机后专员发准确文字明细给您核对。";

    private static final Pattern DIGIT_COMMITMENT = Pattern.compile(
            "\\d+(?:\\.\\d+)?\\s*(?:元|块|块钱|万|万元|w|W|千|百|%|折|年|个月|天内)");

    private static final Pattern CHINESE_MONEY_COMMITMENT = Pattern.compile(
            "(?:[半一二两三四五六七八九十百千万几]+)[成万千百块元折个月年]|百分之[一二两三四五六七八九十百几]+");

    private static final Pattern ABSOLUTE_CLAIM = Pattern.compile(
            "(?:百分百|百分之百|零风险|保本|包赚|包回本|肯定赚钱|肯定回本|绝对不会亏|免费送|全额退|无条件退)");

    private UngroundedReplyGuard() {
    }

    /**
     * 判断句子是否包含未在知识库出现的具体数值或绝对化承诺。
     * 注意：允许询问对方预算区间的问题句（如“您大概预算多少”），只拦截肯定式承诺或具体数字报价。
     */
    public static boolean containsUngroundedCommitment(String sentence) {
        if (sentence == null || sentence.trim().isEmpty()) {
            return false;
        }
        String text = sentence.trim();
        if (ABSOLUTE_CLAIM.matcher(text).find()) {
            return true;
        }
        if (text.endsWith("？") || text.endsWith("?") || text.contains("您看") || text.contains("大概")) {
            // 纯询问客户预期（不含具体自报数字）放行；若既问又带具体报价数值仍拦截
            if (!DIGIT_COMMITMENT.matcher(text).find() && !CHINESE_MONEY_COMMITMENT.matcher(text).find()) {
                return false;
            }
        }
        return DIGIT_COMMITMENT.matcher(text).find()
                || CHINESE_MONEY_COMMITMENT.matcher(text).find();
    }
}
