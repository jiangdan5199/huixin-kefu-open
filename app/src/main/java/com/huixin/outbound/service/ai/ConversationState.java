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
        DIRECT_ANSWER("直接回答", "先用大白话把客户刚才问的具体问题直接答透，再视情况轻带主线。"),
        EMPATHIZE_CLARIFY("共情承接", "先真诚接住客户的疑虑或情绪（不辩解不背套话），再用具体事实消除顾虑。"),
        EXPLAIN_VALUE("价值呈现", "顺半句理解后，直接亮出【知识库参考】中最实在的优惠或对比价值，给零压力备查台阶。"),
        PROBE_DEEPER("深入追问", "顺着客户当前需求聚焦追问一个具体且低压力的关键点，避免查户口式连环发问。"),
        LIGHT_ADVANCE("轻量推进", "简短接住对方当下话头后，自然顺滑地往前推进半步，不生硬硬推。"),
        PAUSE_OR_CALLBACK("暂停约回拨", "对方正在忙或不便通话，立刻停推业务并简短致歉，约定回电或微信发资料。"),
        POLITE_CLOSE("礼貌收尾", "对方明确拒绝或已达成收口共识，用一句干脆人话道别结束，不纠缠。");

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
    String lastAiSpokenText = "";
    InterruptionStatus interruptionStatus = InterruptionStatus.NONE;

    // 2. 系统推测信号（非客户明确口头定论）
    Willingness willingness = Willingness.NORMAL;
    String mainConcern = "";
    String repeatedTopic = "";
    boolean possibleContradiction = false;
    String lastUngroundedFactualTopic = "";
    int repeatedUngroundedFactualCount = 0;

    // 3. 当前轮沟通决策
    ConversationAction nextAction = ConversationAction.LIGHT_ADVANCE;

    void reset() {
        unresolvedQuestions.clear();
        answeredTopics.clear();
        lastAiSpokenText = "";
        interruptionStatus = InterruptionStatus.NONE;
        willingness = Willingness.NORMAL;
        mainConcern = "";
        repeatedTopic = "";
        possibleContradiction = false;
        lastUngroundedFactualTopic = "";
        repeatedUngroundedFactualCount = 0;
        nextAction = ConversationAction.LIGHT_ADVANCE;
    }

    Snapshot captureSnapshot() {
        return new Snapshot(
                unresolvedQuestions,
                answeredTopics,
                lastAiSpokenText,
                interruptionStatus,
                willingness,
                mainConcern,
                repeatedTopic,
                possibleContradiction,
                lastUngroundedFactualTopic,
                repeatedUngroundedFactualCount,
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
        lastAiSpokenText = snapshot.lastAiSpokenText;
        interruptionStatus = snapshot.interruptionStatus;
        willingness = snapshot.willingness;
        mainConcern = snapshot.mainConcern;
        repeatedTopic = snapshot.repeatedTopic;
        possibleContradiction = snapshot.possibleContradiction;
        lastUngroundedFactualTopic = snapshot.lastUngroundedFactualTopic;
        repeatedUngroundedFactualCount = snapshot.repeatedUngroundedFactualCount;
        nextAction = snapshot.nextAction;
    }

    static final class Snapshot {
        final List<String> unresolvedQuestions;
        final Set<String> answeredTopics;
        final String lastAiSpokenText;
        final InterruptionStatus interruptionStatus;
        final Willingness willingness;
        final String mainConcern;
        final String repeatedTopic;
        final boolean possibleContradiction;
        final String lastUngroundedFactualTopic;
        final int repeatedUngroundedFactualCount;
        final ConversationAction nextAction;

        Snapshot(List<String> unresolvedQuestions, Set<String> answeredTopics,
                 String lastAiSpokenText, InterruptionStatus interruptionStatus,
                 Willingness willingness, String mainConcern, String repeatedTopic,
                 boolean possibleContradiction, String lastUngroundedFactualTopic,
                 int repeatedUngroundedFactualCount, ConversationAction nextAction) {
            this.unresolvedQuestions = new ArrayList<>(unresolvedQuestions);
            this.answeredTopics = new LinkedHashSet<>(answeredTopics);
            this.lastAiSpokenText = lastAiSpokenText;
            this.interruptionStatus = interruptionStatus;
            this.willingness = willingness;
            this.mainConcern = mainConcern;
            this.repeatedTopic = repeatedTopic;
            this.possibleContradiction = possibleContradiction;
            this.lastUngroundedFactualTopic = lastUngroundedFactualTopic;
            this.repeatedUngroundedFactualCount = repeatedUngroundedFactualCount;
            this.nextAction = nextAction;
        }
    }
}
