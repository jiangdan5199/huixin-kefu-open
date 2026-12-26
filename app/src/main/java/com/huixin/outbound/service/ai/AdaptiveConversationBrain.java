package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.service.ai.dto.IntentClassification;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 零串行延迟的高情商自适应对话大脑：
 * <ol>
 *   <li>在发起流式 LLM 前用毫秒级本地规则更新 {@link ConversationState}，零额外模型排队耗时；</li>
 *   <li>追踪「客户未解决疑问」与「本通已讲过话题」，防止连续发问丢题、反复车轱辘；</li>
 *   <li>严格区分客户客观事实与系统推测，给出清晰的本轮沟通动作（回答 / 共情 / 价值 / 追问 / 推进 / 回拨 / 收尾）。</li>
 * </ol>
 */
final class AdaptiveConversationBrain {

    private static final int MAX_UNRESOLVED_QUESTIONS = 3;

    private static final Pattern INTERROGATIVE_CUE = Pattern.compile(
            "(?:[?？]|多少钱|多少费|怎么收|收费|价格|费用|几折|折扣|补贴|回本|周期|多久|什么时候|哪天|"
                    + "在哪|哪里|地址|哪家|哪位|谁呀|谁啊|找谁|凭什么|凭啥|怎么用|有什么区别|真的吗|靠谱吗|"
                    + "啥事|什么事|干嘛|干啥|干什么|什么意思|啥意思|包含什么|送什么|怎么办|"
                    + "什么设备|啥设备|什么产品|啥产品|什么型号|啥型号|买啥|买什么|哪款|什么东西|啥东西|是啥|是什么|为啥|为什么|到底)");

    private static final Pattern PURE_CONFIRMATION_RHETORIC = Pattern.compile(
            "^(?:喂|你好|您好|嗯|哦|好|好的|行|可以|对|是吗|对吧|行吧|可以吧|方便|在听)[?？]*$");

    private static final Pattern BUSY_PATTERN = Pattern.compile(
            "(?:在开车|在开会|正忙|忙着呢|这会儿忙|不方便接|待会打|晚点打|过会儿打|晚点联系|一会儿打)");

    private static final Pattern UNSAFE_PRODUCT_ISSUE_WORD = Pattern.compile(
            "(?:用着|用起来|操作|系统|软件|功能|界面|使用|效果|地方)");

    private static final Pattern REVERSAL_MARKER = Pattern.compile(
            "(?:不过|但是|刚才|现在方便|现在可以|这会儿可以|你讲吧|你说吧)");

    private static final Pattern PRICE_CONCERN_PATTERN = Pattern.compile(
            "(?:太贵|贵了|收费|多少钱|价格|费用|预算|成本|划不划算|值不值|回本)");

    private static final Pattern TRUST_EFFECT_PATTERN = Pattern.compile(
            "(?:靠谱|真的吗|没效果|能带来客户|骗人|骚扰|机器人|天天打)");

    private static final Pattern IDENTITY_QUERY_PATTERN = Pattern.compile(
            "(?:哪家|哪位|找谁|谁呀|谁啊|哪里打来的|什么公司)");

    private static final Pattern USAGE_CONCERN_PATTERN = Pattern.compile(
            "(?:不好用|别扭|卡壳|报错|太麻烦|不顺手|改进)");

    private static final Pattern AI_IDENTITY_ANSWER_CUE = Pattern.compile(
            "(?:慧欣|我是|这边是|顾问|客服|帮您对接)");

    private static final Pattern AI_PRICE_POLICY_ANSWER_CUE = Pattern.compile(
            "(?:折|元|万|补贴|回本|巡检|费用|价格|标准|政策|优惠|测算|文字明细|对照)");

    private static final Pattern AI_ADMITTED_UNKNOWN_DETAIL = Pattern.compile(
            "(?:没法给您说准|核实一下|不太清楚|说不准|对照订单|对着您的购买记录|手头资料里暂时没列全)");

    private static final Pattern PRODUCT_INSPECTION_CONFUSION = Pattern.compile(
            "(?:什么设备|啥设备|什么产品|啥产品|什么型号|啥型号|买啥|买什么|哪款|什么东西|啥东西|是啥|是什么|听不明白|凭啥|凭什么|为什么上门|干嘛上门)");

    private static final Pattern SEVERE_ABUSE_PATTERN = Pattern.compile(
            "(?:滚蛋?|去死|神经病|有病|脑残|傻逼|智障|骗子|骚扰电话|报警|投诉到底)");

    private static final Pattern CONTRADICTION_CUE = Pattern.compile(
            "(?:我没说|我刚才说|我说错了|不是这意思|记错了吧|其实不是|准确来说)");

    private final ConversationState state = new ConversationState();

    synchronized void reset() {
        state.reset();
    }

    synchronized ConversationState.Snapshot captureSnapshot() {
        return state.captureSnapshot();
    }

    synchronized void restoreSnapshot(ConversationState.Snapshot snapshot) {
        state.restoreSnapshot(snapshot);
    }

    /**
     * 判断是否属于无歧义、无反转词的明确拒绝/挂断或忙碌回拨触发，避免先漏出主线语音再自掐。
     */
    static boolean isUnambiguousHardRefusal(String userText, AgentGlobalIntentEntity localHit) {
        if (localHit == null || userText == null || userText.trim().isEmpty()) {
            return false;
        }
        String text = userText.trim();
        if (REVERSAL_MARKER.matcher(text).find()) {
            return false;
        }
        String action = localHit.actionType;
        if (AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP.equals(action)) {
            if (UNSAFE_PRODUCT_ISSUE_WORD.matcher(text).find()) {
                return false;
            }
            if (text.contains("都不") || text.contains("都不行") || text.contains("都不方便")) {
                return false;
            }
            if (BUSY_PATTERN.matcher(text).find()) {
                return true;
            }
            String compact = BargeInSpeechTracker.normalizeForBargeIn(text);
            return compact.length() <= 6 && (compact.contains("不方便") || compact.contains("没空")
                    || compact.contains("稍后") || compact.contains("改天") || compact.contains("忙"));
        }
        boolean rejectOrEnd = AgentGlobalIntentEntity.ACTION_REJECT_HANGUP.equals(action)
                || StageIntentOrchestrator.ACTION_END_CALL.equals(action)
                || StageIntentOrchestrator.ACTION_WRONG_NUMBER.equals(action);
        if (!rejectOrEnd) {
            return false;
        }
        return CustomerCallProfile.isHardRefusalOrGoodbye(text) || SEVERE_ABUSE_PATTERN.matcher(text).find();
    }

    synchronized ConversationState.ConversationAction onCustomerTurn(
            String userText,
            CustomerCallProfile profile,
            AgentStageEntity stage,
            boolean isLastStage,
            boolean closing,
            boolean softDeclineRetention) {
        String text = userText == null ? "" : userText.trim();
        state.repeatedTopic = "";
        state.possibleContradiction = CONTRADICTION_CUE.matcher(text).find();
        updateCallerBusyModeLocked(text);
        extractUnresolvedQuestionsLocked(text);
        inferSignalsLocked(text, profile);
        detectRepeatedTopicLocked(text);
        if (!state.mainConcern.isEmpty() && state.mainConcern.equals(state.lastUngroundedFactualTopic)) {
            state.repeatedTopic = "";
        }

        ConversationState.ConversationAction action;
        if (closing || state.willingness == ConversationState.Willingness.UNWILLING) {
            action = ConversationState.ConversationAction.POLITE_CLOSE;
        } else if (state.willingness == ConversationState.Willingness.BUSY) {
            action = ConversationState.ConversationAction.PAUSE_OR_CALLBACK;
        } else if (softDeclineRetention) {
            action = ConversationState.ConversationAction.EXPLAIN_VALUE;
        } else if (!state.unresolvedQuestions.isEmpty()) {
            action = ConversationState.ConversationAction.DIRECT_ANSWER;
        } else if ("价格成本".equals(state.mainConcern)
                || "效果与信任".equals(state.mainConcern)
                || (profile != null && profile.getMoodLevel() >= 1)) {
            action = ConversationState.ConversationAction.EMPATHIZE_CLARIFY;
        } else if (!isLastStage && stage != null && stage.stageName != null
                && (stage.stageName.contains("摸底") || stage.stageName.contains("需求"))) {
            action = ConversationState.ConversationAction.PROBE_DEEPER;
        } else {
            action = ConversationState.ConversationAction.LIGHT_ADVANCE;
        }
        state.nextAction = action;
        return action;
    }

    synchronized void onAiTurnCompleted(String aiReply, boolean fullCompletion) {
        String reply = aiReply == null ? "" : aiReply.trim();
        if (reply.isEmpty()) {
            return;
        }
        state.lastAiSpokenText = reply;
        if (AI_IDENTITY_ANSWER_CUE.matcher(reply).find()) {
            state.answeredTopics.add("公司身份");
        }
        if (AI_PRICE_POLICY_ANSWER_CUE.matcher(reply).find()) {
            state.answeredTopics.add("政策与费用");
        }
        if (reply.contains("微信") || reply.contains("资料") || reply.contains("明细")) {
            state.answeredTopics.add("加微发资料");
        }
        if (reply.contains("顺手") || reply.contains("用着") || reply.contains("体验")) {
            state.answeredTopics.add("使用体验");
        }
        if (AI_ADMITTED_UNKNOWN_DETAIL.matcher(reply).find()) {
            state.admittedProductUnknown = true;
            state.verificationBlockerActive = true;
        }
        if ((reply.contains("核实") || reply.contains("核对") || reply.contains("对完"))
                && (reply.contains("购买记录") || reply.contains("订单") || reply.contains("型号") || reply.contains("回电") || reply.contains("再打"))) {
            appendUniqueBounded(state.committedActions, "已承诺先核对购买记录/订单后再回电说明", 3);
            state.verificationBlockerActive = true;
        }
        if (fullCompletion) {
            state.interruptionStatus = ConversationState.InterruptionStatus.NONE;
            resolveAddressedQuestionsLocked(reply);
        }
    }

    synchronized void onBargeIn(BargeInSpeechTracker.InterruptedSpeech speech) {
        state.interruptionStatus = ConversationState.InterruptionStatus.BARGE_IN_MID_SENTENCE;
        if (speech != null && speech.spokenPrefix != null && !speech.spokenPrefix.trim().isEmpty()) {
            state.lastAiSpokenText = speech.spokenPrefix.trim();
        }
    }

    synchronized void onThinkingYield(ConversationState.Snapshot preRoundSnapshot) {
        restoreSnapshot(preRoundSnapshot);
        state.interruptionStatus = ConversationState.InterruptionStatus.THINKING_YIELDED;
    }

    synchronized void onPlanUpdated(TurnPlan plan, String userText) {
        if (plan == null || !plan.parsed) {
            return;
        }
        if (!plan.concern.isEmpty() && !"无".equals(plan.concern)) {
            state.mainConcern = plan.concern;
        }
        if ("negative".equals(plan.sentiment)
                && state.willingness != ConversationState.Willingness.UNWILLING
                && state.willingness != ConversationState.Willingness.BUSY) {
            state.willingness = ConversationState.Willingness.HESITANT;
        } else if ("positive".equals(plan.sentiment)
                && state.willingness == ConversationState.Willingness.NORMAL
                && userText != null && userText.length() >= 4) {
            state.willingness = ConversationState.Willingness.PROACTIVE;
        }
        if (plan.hasUnresolvedGap()) {
            appendUniqueBounded(state.activeGaps, plan.gap, 3);
        }
        if (plan.hasCommitment()) {
            appendUniqueBounded(state.committedActions, plan.commit, 3);
        }
        if (plan.isVerificationBlocker() || state.admittedProductUnknown) {
            state.verificationBlockerActive = true;
        }
        if (plan.hasUnresolvedGap() && state.nextAction != ConversationState.ConversationAction.POLITE_CLOSE) {
            state.nextAction = ConversationState.ConversationAction.DIRECT_ANSWER;
        }
    }

    synchronized boolean hasUnresolvedQuestions() {
        return !state.unresolvedQuestions.isEmpty();
    }

    synchronized boolean isVerificationBlocked() {
        return state.verificationBlockerActive || state.admittedProductUnknown;
    }

    synchronized boolean isCallerBusyMode() {
        return state.callerBusyMode;
    }

    synchronized boolean shouldHideSalesStage() {
        return isVerificationBlocked() || state.callerBusyMode;
    }

    synchronized List<String> getCommittedActionsSnapshot() {
        return new ArrayList<>(state.committedActions);
    }

    synchronized List<String> getActiveGapsSnapshot() {
        return new ArrayList<>(state.activeGaps);
    }

    private void updateCallerBusyModeLocked(String text) {
        if (text.isEmpty()) {
            return;
        }
        boolean explicitAvailable = REVERSAL_MARKER.matcher(text).find()
                || "可以".equals(text) || "可以呀".equals(text) || "方便".equals(text);
        if (explicitAvailable && !text.contains("不方便")) {
            state.callerBusyMode = false;
            return;
        }
        if (BUSY_PATTERN.matcher(text).find() || text.contains("不方便") || text.contains("没空")
                || text.contains("别耽误") || text.contains("都不方便")) {
            state.callerBusyMode = true;
        }
    }

    private static void appendUniqueBounded(List<String> target, String item, int maxSize) {
        if (item == null || item.trim().isEmpty()) {
            return;
        }
        String clean = item.trim();
        if (!target.contains(clean)) {
            while (target.size() >= maxSize) {
                target.remove(0);
            }
            target.add(clean);
        }
    }

    synchronized void onClassifierUpdated(IntentClassification classification, String userText) {
        if (classification == null) {
            return;
        }
        if (classification.customerConcern != null) {
            String concern = classification.customerConcern.trim();
            if (!concern.isEmpty() && !"无".equals(concern)) {
                state.mainConcern = concern;
            }
        }
        if (classification.isNegativeSentiment()
                && state.willingness != ConversationState.Willingness.UNWILLING
                && state.willingness != ConversationState.Willingness.BUSY) {
            state.willingness = ConversationState.Willingness.HESITANT;
        } else if (classification.isPositiveSentiment()
                && state.willingness == ConversationState.Willingness.NORMAL
                && userText != null && userText.length() >= 4) {
            state.willingness = ConversationState.Willingness.PROACTIVE;
        }
    }

    synchronized String formatPromptBlock() {
        StringBuilder sb = new StringBuilder();
        sb.append("# 对话大脑动态态势\n");
        if (!state.unresolvedQuestions.isEmpty()) {
            sb.append("- [事实·待解答问题] ")
                    .append(String.join(" / ", state.unresolvedQuestions))
                    .append("（必须在本轮优先直答，不可遗漏）\n");
        }
        if (!state.answeredTopics.isEmpty()) {
            sb.append("- [事实·本通已讲过] ")
                    .append(String.join("、", state.answeredTopics))
                    .append("（已说明的勿重复背诵）\n");
        }
        if (!state.activeGaps.isEmpty()) {
            sb.append("- [跨轮账本·已确认阻塞] ")
                    .append(String.join(" / ", state.activeGaps))
                    .append("（未补齐前勿推进依赖此信息的销售步骤）\n");
        }
        if (!state.committedActions.isEmpty()) {
            sb.append("- [跨轮账本·已承诺动作] ")
                    .append(String.join("；", state.committedActions))
                    .append("（禁止反复道歉或原话重承诺，直接确认具体安排或礼貌收尾）\n");
        }
        if (!state.repeatedTopic.isEmpty()) {
            sb.append("- [事实·客户重复追问] 对方再次问及「").append(state.repeatedTopic)
                    .append("」，说明前面没听明白；用更直白的大白话举例讲清，严禁一字不差复读原话，严禁说“那我换个说法”“换个问法”，也严禁编造知识库没有的操作细节（如清洁、紧螺丝）。\n");
        }
        if (state.admittedProductUnknown && state.unresolvedQuestions.stream()
                .anyMatch(q -> PRODUCT_INSPECTION_CONFUSION.matcher(q).find())
                || (state.admittedProductUnknown && "使用体验".equals(state.mainConcern))) {
            sb.append("- [事实·购买记录与产品未知] 你已承认手头缺少对方具体购买设备或订单详情！严禁再推“免费体检/上门巡检”或说“不用管具体是啥”，立刻诚实致歉，说明先核实清楚具体产品款式后再回电。\n");
        }
        if (state.repeatedUngroundedFactualCount >= 2) {
            sb.append("- [事实·无依据连环追问] 对方已连续追问多次但知识库仍无明确数值或政策依据：")
                    .append("严禁绕弯或猜数，请直接坦诚告知“这一块手头资料里暂时没列全，先记下来让专员核实完发您文字明细”。\n");
        }
        if (state.possibleContradiction) {
            sb.append("- [系统推测·口径校准] 客户正在纠偏或表述与前文有出入；先用半句轻松确认清楚当前真实口径再推进，别擅自替客户下定论。\n");
        }
        if (state.interruptionStatus != ConversationState.InterruptionStatus.NONE) {
            sb.append("- [事实·打断状态] ").append(state.interruptionStatus.label).append('\n');
        }
        sb.append("- [系统推测·仅供参考] 沟通意愿：").append(state.willingness.label);
        if (!state.mainConcern.isEmpty()) {
            sb.append(" | 当前主关切：").append(state.mainConcern);
        }
        sb.append('\n');
        sb.append("- [本轮建议动作] ").append(state.nextAction.title)
                .append("：").append(state.nextAction.guidance);
        return sb.toString();
    }

    synchronized void noteFactualRecallOutcome(String userText, boolean directMatch) {
        String topic = topicKeyForFactual(userText);
        if (directMatch || topic.isEmpty()) {
            if (directMatch) {
                state.lastUngroundedFactualTopic = "";
                state.repeatedUngroundedFactualCount = 0;
            }
            return;
        }
        if (topic.equals(state.lastUngroundedFactualTopic) || hasOverlap(topic, state.lastUngroundedFactualTopic)) {
            state.repeatedUngroundedFactualCount++;
        } else {
            state.lastUngroundedFactualTopic = topic;
            state.repeatedUngroundedFactualCount = 1;
        }
    }

    private static String topicKeyForFactual(String userText) {
        if (userText == null) {
            return "";
        }
        String compact = userText.replaceAll("[\\s，。！？、,.!?嗯啊哦那请问您我你们的呢吧吗呀]+", "");
        return compact.length() < 2 ? "" : compact;
    }

    private static boolean hasOverlap(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
            return false;
        }
        for (int i = 0; i + 2 <= a.length(); i++) {
            if (b.contains(a.substring(i, i + 2))) {
                return true;
            }
        }
        return false;
    }

    synchronized List<String> getUnresolvedQuestionsSnapshot() {
        return new ArrayList<>(state.unresolvedQuestions);
    }

    synchronized Set<String> getAnsweredTopicsSnapshot() {
        return new java.util.LinkedHashSet<>(state.answeredTopics);
    }

    synchronized ConversationState.ConversationAction getLastAction() {
        return state.nextAction;
    }

    private void extractUnresolvedQuestionsLocked(String userText) {
        if (userText.isEmpty()) {
            return;
        }
        for (String rawClause : userText.split("[，,。！？!?；;\n]+")) {
            String clause = rawClause.trim();
            if (clause.length() < 2) {
                continue;
            }
            String compact = clause.replaceAll("[\\s，,。！？!?~～…]+", "");
            if (PURE_CONFIRMATION_RHETORIC.matcher(compact).matches()) {
                continue;
            }
            if (INTERROGATIVE_CUE.matcher(clause).find() || clause.endsWith("吗") || clause.endsWith("呢")) {
                if (!state.unresolvedQuestions.contains(clause)) {
                    while (state.unresolvedQuestions.size() >= MAX_UNRESOLVED_QUESTIONS) {
                        state.unresolvedQuestions.remove(0);
                    }
                    state.unresolvedQuestions.add(clause);
                }
            }
        }
    }

    private void inferSignalsLocked(String userText, CustomerCallProfile profile) {
        boolean severeAbuse = SEVERE_ABUSE_PATTERN.matcher(userText).find();
        if ((severeAbuse || CustomerCallProfile.isHardRefusalOrGoodbye(userText))
                && !REVERSAL_MARKER.matcher(userText).find()) {
            state.willingness = ConversationState.Willingness.UNWILLING;
        } else if (BUSY_PATTERN.matcher(userText).find() && !REVERSAL_MARKER.matcher(userText).find()) {
            state.willingness = ConversationState.Willingness.BUSY;
            state.mainConcern = "时间不便";
        } else if (CustomerCallProfile.looksLikeMildDecline(userText)
                || (profile != null && profile.getMoodLevel() >= 1)) {
            state.willingness = ConversationState.Willingness.HESITANT;
        } else if (!state.unresolvedQuestions.isEmpty()) {
            state.willingness = ConversationState.Willingness.PROACTIVE;
        } else {
            state.willingness = ConversationState.Willingness.NORMAL;
        }

        if (PRICE_CONCERN_PATTERN.matcher(userText).find()) {
            state.mainConcern = "价格成本";
        } else if (TRUST_EFFECT_PATTERN.matcher(userText).find()) {
            state.mainConcern = "效果与信任";
        } else if (IDENTITY_QUERY_PATTERN.matcher(userText).find()) {
            state.mainConcern = "身份核实";
        } else if (USAGE_CONCERN_PATTERN.matcher(userText).find()) {
            state.mainConcern = "使用体验";
        }
    }

    private void detectRepeatedTopicLocked(String userText) {
        if (state.answeredTopics.isEmpty() || userText.isEmpty()) {
            return;
        }
        if (state.answeredTopics.contains("政策与费用") && PRICE_CONCERN_PATTERN.matcher(userText).find()) {
            state.repeatedTopic = "政策与费用";
        } else if (state.answeredTopics.contains("公司身份") && IDENTITY_QUERY_PATTERN.matcher(userText).find()) {
            state.repeatedTopic = "公司身份";
        } else if (state.answeredTopics.contains("使用体验") && USAGE_CONCERN_PATTERN.matcher(userText).find()) {
            state.repeatedTopic = "使用体验";
        }
    }

    private void resolveAddressedQuestionsLocked(String aiReply) {
        if (state.unresolvedQuestions.isEmpty()) {
            return;
        }
        int speakable = aiReply.replaceAll("[\\s，。！？、,.!?~～…]+", "").length();
        if (speakable < 5) {
            return;
        }
        Iterator<String> it = state.unresolvedQuestions.iterator();
        while (it.hasNext()) {
            String q = it.next();
            if (IDENTITY_QUERY_PATTERN.matcher(q).find()) {
                if (AI_IDENTITY_ANSWER_CUE.matcher(aiReply).find()) {
                    it.remove();
                }
            } else if (PRICE_CONCERN_PATTERN.matcher(q).find()) {
                if (AI_PRICE_POLICY_ANSWER_CUE.matcher(aiReply).find()) {
                    it.remove();
                }
            } else if (!IntentRoutingHelper.endsWithQuestion(aiReply) || speakable >= 10) {
                it.remove();
            }
        }
    }
}
