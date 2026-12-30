package com.huixin.outbound.service.ai;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 通话级动态对话状态：严格区分「已确认客观事实」、「系统推测信号」与「本轮沟通决策」。
 *
 * <p>避免模型把自己的情绪/关切推测当成客户已经确认的承诺。
 */
final class ConversationState {

    enum Willingness {
        UNWILLING("明确拒绝/停止联系"),
        BUSY("忙碌不便/约回拨"),
        HESITANT("犹豫戒备/观望"),
        NORMAL("正常交流"),
        PROACTIVE("主动咨询/高配合");

        final String label;

        Willingness(String label) {
            this.label = label;
        }
    }

    enum InterruptionStatus {
        NONE("正常衔接"),
        BARGE_IN_MID_SENTENCE("客户插话打断未说完"),
        THINKING_YIELDED("思考未出声期间客户续说");

        final String label;

        InterruptionStatus(String label) {
            this.label = label;
        }
    }

    enum ConversationAction {
        DIRECT_ANSWER("直接回答", "只用大白话直接答透客户刚问的事，说完停下不硬塞推销。"),
        EMPATHIZE_CLARIFY("共情澄清", "可抓对方1~2个关键词接半句（不整句照抄、不辩解、不反复道歉），再给一条实在事实。"),
        EXPLAIN_VALUE("说明价值", "顺半句理解后只点出一项【知识库参考】核心实惠，询问有需要再展开。"),
        PROBE_DEEPER("精准追问", "仅问 1 个具体且必要的问题，拿信息前不铺垫废话。"),
        LIGHT_ADVANCE("自然接话", "简短接住对方当下话头，给 1 个有用信息后把话权交回客户，不强行发问。"),
        PAUSE_OR_CALLBACK("忙碌结束", "对方在忙或不便，简短致歉并陈述改日联系即可，不反问具体时间。"),
        POLITE_CLOSE("干脆收尾", "对方拒绝或已说清，一句简短道别结束，绝不反复告别。");

        final String title;
        final String guidance;

        ConversationAction(String title, String guidance) {
            this.title = title;
            this.guidance = guidance;
        }
    }

    // 1. 已确认客观事实
    final List<String> unresolvedQuestions = new ArrayList<>();
    final Set<String> answeredTopics = new LinkedHashSet<>();
    final List<String> activeGaps = new ArrayList<>();
    final List<String> committedActions = new ArrayList<>();
    String lastAiSpokenText = "";
    InterruptionStatus interruptionStatus = InterruptionStatus.NONE;

    // 2. 系统推测信号（非客户明确口头定论）
    Willingness willingness = Willingness.NORMAL;
    String mainConcern = "";
    String repeatedTopic = "";
    boolean possibleContradiction = false;
    String lastUngroundedFactualTopic = "";
    int repeatedUngroundedFactualCount = 0;
    boolean admittedProductUnknown = false;
    boolean verificationBlockerActive = false;
    boolean callerBusyMode = false;

    // 3. 当前轮沟通决策
    ConversationAction nextAction = ConversationAction.LIGHT_ADVANCE;

    void reset() {
        unresolvedQuestions.clear();
        answeredTopics.clear();
        activeGaps.clear();
        committedActions.clear();
        lastAiSpokenText = "";
        interruptionStatus = InterruptionStatus.NONE;
        willingness = Willingness.NORMAL;
        mainConcern = "";
        repeatedTopic = "";
        possibleContradiction = false;
        lastUngroundedFactualTopic = "";
        repeatedUngroundedFactualCount = 0;
        admittedProductUnknown = false;
        verificationBlockerActive = false;
        callerBusyMode = false;
        nextAction = ConversationAction.LIGHT_ADVANCE;
    }

    Snapshot captureSnapshot() {
        return new Snapshot(
                unresolvedQuestions,
                answeredTopics,
                activeGaps,
                committedActions,
                lastAiSpokenText,
                interruptionStatus,
                willingness,
                mainConcern,
                repeatedTopic,
                possibleContradiction,
                lastUngroundedFactualTopic,
                repeatedUngroundedFactualCount,
                admittedProductUnknown,
                verificationBlockerActive,
                callerBusyMode,
                nextAction);
    }

    void restoreSnapshot(Snapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        unresolvedQuestions.clear();
        unresolvedQuestions.addAll(snapshot.unresolvedQuestions);
        answeredTopics.clear();
        answeredTopics.addAll(snapshot.answeredTopics);
        activeGaps.clear();
        activeGaps.addAll(snapshot.activeGaps);
        committedActions.clear();
        committedActions.addAll(snapshot.committedActions);
        lastAiSpokenText = snapshot.lastAiSpokenText;
        interruptionStatus = snapshot.interruptionStatus;
        willingness = snapshot.willingness;
        mainConcern = snapshot.mainConcern;
        repeatedTopic = snapshot.repeatedTopic;
        possibleContradiction = snapshot.possibleContradiction;
        lastUngroundedFactualTopic = snapshot.lastUngroundedFactualTopic;
        repeatedUngroundedFactualCount = snapshot.repeatedUngroundedFactualCount;
        admittedProductUnknown = snapshot.admittedProductUnknown;
        verificationBlockerActive = snapshot.verificationBlockerActive;
        callerBusyMode = snapshot.callerBusyMode;
        nextAction = snapshot.nextAction;
    }

    static final class Snapshot {
        final List<String> unresolvedQuestions;
        final Set<String> answeredTopics;
        final List<String> activeGaps;
        final List<String> committedActions;
        final String lastAiSpokenText;
        final InterruptionStatus interruptionStatus;
        final Willingness willingness;
        final String mainConcern;
        final String repeatedTopic;
        final boolean possibleContradiction;
        final String lastUngroundedFactualTopic;
        final int repeatedUngroundedFactualCount;
        final boolean admittedProductUnknown;
        final boolean verificationBlockerActive;
        final boolean callerBusyMode;
        final ConversationAction nextAction;

        Snapshot(List<String> unresolvedQuestions, Set<String> answeredTopics,
                 List<String> activeGaps, List<String> committedActions,
                 String lastAiSpokenText, InterruptionStatus interruptionStatus,
                 Willingness willingness, String mainConcern, String repeatedTopic,
                 boolean possibleContradiction, String lastUngroundedFactualTopic,
                 int repeatedUngroundedFactualCount, boolean admittedProductUnknown,
                 boolean verificationBlockerActive, boolean callerBusyMode,
                 ConversationAction nextAction) {
            this.unresolvedQuestions = new ArrayList<>(unresolvedQuestions);
            this.answeredTopics = new LinkedHashSet<>(answeredTopics);
            this.activeGaps = new ArrayList<>(activeGaps);
            this.committedActions = new ArrayList<>(committedActions);
            this.lastAiSpokenText = lastAiSpokenText;
            this.interruptionStatus = interruptionStatus;
            this.willingness = willingness;
            this.mainConcern = mainConcern;
            this.repeatedTopic = repeatedTopic;
            this.possibleContradiction = possibleContradiction;
            this.lastUngroundedFactualTopic = lastUngroundedFactualTopic;
            this.repeatedUngroundedFactualCount = repeatedUngroundedFactualCount;
            this.admittedProductUnknown = admittedProductUnknown;
            this.verificationBlockerActive = verificationBlockerActive;
            this.callerBusyMode = callerBusyMode;
            this.nextAction = nextAction;
        }
    }
}
