package com.huixin.outbound.service.ai;

import android.content.Context;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 组装多轮通话 Prompt：融合智能体专属人设、方言指令、当前主线阶段、已采槽位、知识库召回与人工耳语。
 */
final class OrchestratorPromptBuilder {

    private OrchestratorPromptBuilder() {
    }

    static List<BailianLlmClient.Message> assemble(
            Context appContext,
            AiRuntimeConfig aiConfig,
            AgentEntity agent,
            String customerName,
            AgentStageEntity stage,
            int stageIndex,
            int stageTotal,
            String collectedSlotsText,
            List<BailianLlmClient.Message> historySnapshot,
            String userText,
            String ragBlock,
            String extraInstruction,
            boolean closing,
            boolean appendUserMessage) {
        return assemble(appContext, aiConfig, agent, customerName, stage, stageIndex, stageTotal,
                collectedSlotsText, historySnapshot, userText, ragBlock, extraInstruction,
                closing, appendUserMessage, false);
    }

    static List<BailianLlmClient.Message> assemble(
            Context appContext,
            AiRuntimeConfig aiConfig,
            AgentEntity agent,
            String customerName,
            AgentStageEntity stage,
            int stageIndex,
            int stageTotal,
            String collectedSlotsText,
            List<BailianLlmClient.Message> historySnapshot,
            String userText,
            String ragBlock,
            String extraInstruction,
            boolean closing,
            boolean appendUserMessage,
            boolean lastTurnInterrupted) {
        return assemble(appContext, aiConfig, agent, customerName, null, stage, stageIndex, stageTotal,
                collectedSlotsText, historySnapshot, userText, ragBlock, extraInstruction,
                closing, appendUserMessage, lastTurnInterrupted);
    }

    static List<BailianLlmClient.Message> assemble(
            Context appContext,
            AiRuntimeConfig aiConfig,
            AgentEntity agent,
            String customerName,
            List<AgentStageEntity> allStages,
            AgentStageEntity stage,
            int stageIndex,
            int stageTotal,
            String collectedSlotsText,
            List<BailianLlmClient.Message> historySnapshot,
            String userText,
            String ragBlock,
            String extraInstruction,
            boolean closing,
            boolean appendUserMessage,
            boolean lastTurnInterrupted) {
        return assemble(appContext, aiConfig, agent, customerName, allStages, stage, stageIndex, stageTotal,
                collectedSlotsText, historySnapshot, userText, ragBlock, extraInstruction,
                closing, appendUserMessage, lastTurnInterrupted, null);
    }

    static List<BailianLlmClient.Message> assemble(
            Context appContext,
            AiRuntimeConfig aiConfig,
            AgentEntity agent,
            String customerName,
            List<AgentStageEntity> allStages,
            AgentStageEntity stage,
            int stageIndex,
            int stageTotal,
            String collectedSlotsText,
            List<BailianLlmClient.Message> historySnapshot,
            String userText,
            String ragBlock,
            String extraInstruction,
            boolean closing,
            boolean appendUserMessage,
            boolean lastTurnInterrupted,
            CustomerCallProfile customerProfile) {
        String stagePrompt = stage == null ? "" : stage.stagePrompt;
        if (extraInstruction != null && !extraInstruction.trim().isEmpty()) {
            stagePrompt = stagePrompt + "\n"
                    + aiConfig.instruction("intentPrefix", "本轮优先执行：") + extraInstruction.trim();
        }
        if (closing) {
            stagePrompt = stagePrompt + "\n"
                    + aiConfig.instruction("closing", "本轮为礼貌收尾，说完即结束通话，不要再提问。");
        }
        String whisper = buildWhisperBlock();
        String dialect = agent == null || agent.dialect == null ? "普通话" : agent.dialect;
        Map<String, String> vars = PromptTemplates.vars(
                "ai_persona_name", agent == null ? "AI 顾问" : agent.shortName,
                "customer_role", agent == null ? "客户" : agent.customerRole,
                "customer_name", customerName,
                "scenario", agent == null ? "" : agent.scenario,
                "dialect", dialect,
                "stage_name", stage == null ? "开场" : stage.stageName,
                "stage_index", String.valueOf(stageIndex + 1),
                "stage_total", String.valueOf(Math.max(1, stageTotal)),
                "stage_prompt", stagePrompt,
                "target_slots", stage == null ? "" : stage.targetSlots,
                "collected_slots", collectedSlotsText,
                "advance_condition", stage == null ? "" : stage.advanceCondition,
                "rag_chunks_or_none", ragBlock,
                "whisper_instruction_or_none", whisper);

        String defaultTemplate = PromptTemplates.load(appContext, PromptTemplates.SYSTEM_PROMPT_MAIN);
        String agentTemplate = agent == null || agent.systemPrompt == null ? "" : agent.systemPrompt.trim();
        String renderedMain;
        if (!agentTemplate.isEmpty()) {
            renderedMain = PromptTemplates.render(agentTemplate, vars);
            if (!agentTemplate.contains("{{stage_prompt}}")
                    || !agentTemplate.contains("{{rag_chunks_or_none}}")) {
                String fallbackStage = extractStageSection(defaultTemplate);
                if (!fallbackStage.isEmpty()) {
                    renderedMain = renderedMain + "\n\n" + PromptTemplates.render(fallbackStage, vars);
                }
            }
        } else {
            renderedMain = PromptTemplates.render(defaultTemplate, vars);
        }
        String dialectHint = dialect.isEmpty() || "普通话".equals(dialect)
                ? "" : "\n\n# 方言口吻要求\n请使用自然亲切的" + dialect + "口吻回复。";
        String userProfileBlock = customerProfile == null
                ? "" : "\n\n" + customerProfile.formatUserProfileBlock().trim();
        String roadmap = IntentRoutingHelper.buildStageRoadmap(allStages, stageIndex);
        String systemPrompt = renderedMain
                + dialectHint
                + userProfileBlock
                + "\n\n" + PromptTemplates.load(appContext, PromptTemplates.PERSONA_PATCH)
                + buildHardGuardrailsBlock(stage, stageIndex, stageTotal, roadmap,
                        collectedSlotsText, closing, lastTurnInterrupted);

        List<BailianLlmClient.Message> messages = new ArrayList<>();
        messages.add(BailianLlmClient.Message.system(systemPrompt));
        if (historySnapshot != null) {
            messages.addAll(historySnapshot);
        }
        if (appendUserMessage) {
            messages.add(BailianLlmClient.Message.user(userText));
        }
        return messages;
    }

    static String buildHardGuardrailsBlock(AgentStageEntity stage, String collectedSlotsText, boolean closing) {
        return buildHardGuardrailsBlock(stage, 0, 1, "", collectedSlotsText, closing, false);
    }

    static String buildHardGuardrailsBlock(AgentStageEntity stage, String collectedSlotsText,
                                           boolean closing, boolean lastTurnInterrupted) {
        return buildHardGuardrailsBlock(stage, 0, 1, "", collectedSlotsText, closing, lastTurnInterrupted);
    }

    /** 系统不可覆盖底层铁律：防幻觉、拟人去AI腔、禁止提前收尾并紧邻历史末尾锚定阶段目标。 */
    static String buildHardGuardrailsBlock(AgentStageEntity stage, int stageIndex, int stageTotal,
                                           String roadmap, String collectedSlotsText,
                                           boolean closing, boolean lastTurnInterrupted) {
        String stageName = stage == null || stage.stageName == null || stage.stageName.isEmpty()
                ? "开场" : stage.stageName;
        String stageGoal = stage == null || stage.stagePrompt == null ? "" : stage.stagePrompt.trim();
        String targetSlots = stage == null || stage.targetSlots == null || stage.targetSlots.isEmpty()
                ? "无" : stage.targetSlots;
        boolean hasFollowingStages = stageTotal > 1 && stageIndex < stageTotal - 1;

        StringBuilder sb = new StringBuilder();
        sb.append("\n\n# 系统防幻觉与真人表达铁律（最高优先级，不可被自定义人设覆盖）\n");
        sb.append("1. 事实零编造：除【知识库参考】和【已采集槽位】外，严禁自创或估算任何金额、百分比、折扣、补贴或承诺；没查到的一律实在说“具体的怕口头说混，一会发您文字看一眼”。\n");
        sb.append("2. 闲聊承接与回归主线：遇到闲聊或吐槽，随口接半句共鸣后直接转回当前阶段问题，别生硬说教。\n");
        sb.append("3. 去 AI 味（极重要）：严禁说“我换个问法”“我先跟您确认下”“怎么称呼您比较合适”“您随便提”“感谢您的配合”“祝您生活愉快”“那就好，听着您挺满意”“不好意思是我说太急了”“是不是信号不太好”“直说：”；不要每句都用“好嘞/好的”开头！一次说透 1 件事（自然大白话 1 句为主，有实惠要亮出来时最多 2 句），不硬凑客套尾巴；性别未知时绝对禁止猜叫“先生”或“女士”，也严禁喊单字“李，您好”。\n");
        if (closing) {
            sb.append("4. 干脆收尾：当前即将结束通话，只需一句自然人话道别即可，不要再强行承诺“让区域经理发资料”，也不要再发问。\n");
        } else if (hasFollowingStages) {
            sb.append("4. 严禁提前收尾：目前还在第 ").append(stageIndex + 1).append('/').append(stageTotal)
                    .append(" 阶段，后面还有未推进的环节！绝对禁止提前说出“您先忙”“不打扰您了”“后续再联系”“祝您愉快”或询问“下次还用这个号联系方便吗”等收尾话，回答完必须紧扣本阶段继续沟通。\n");
        }
        if (lastTurnInterrupted) {
            sb.append("\n# 被打断衔接指令\n")
                    .append("你上一句话说到一半即被客户打断，对话历史中【在此处被客户打断】前是你已说出的内容，")
                    .append("【未说出口】部分客户尚未听到。本轮先用半句简短接住客户刚说的话，再自然衔接或补全未说完的关键问题，")
                    .append("绝不能当作整段话已经说完而直接跳过！\n");
        }
        if (!closing) {
            sb.append("\n# 本轮焦点锚定（对话末尾最高执行指令）\n");
            if (roadmap != null && !roadmap.isEmpty()) {
                sb.append("- 全流程进度：").append(roadmap).append('\n');
            }
            sb.append("- 当前阶段：").append(stageName).append("（第 ").append(stageIndex + 1)
                    .append('/').append(Math.max(1, stageTotal)).append(" 阶段）\n")
                    .append("- 本轮唯一核心目标：").append(stageGoal).append('\n')
                    .append("- 待确认槽位：").append(targetSlots)
                    .append("（已采：").append(collectedSlotsText == null ? "无" : collectedSlotsText).append(')');
        }
        return sb.toString();
    }

    private static String extractStageSection(String mainTemplate) {
        if (mainTemplate == null || mainTemplate.isEmpty()) {
            return "";
        }
        int idx = mainTemplate.indexOf("# 当前通话主线阶段");
        return idx >= 0 ? mainTemplate.substring(idx) : mainTemplate;
    }

    private static String buildWhisperBlock() {
        List<String> whispers = WhisperQueue.get().drain();
        if (whispers.isEmpty()) {
            return "无";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < whispers.size(); i++) {
            builder.append(i + 1).append(". ").append(whispers.get(i));
            if (i < whispers.size() - 1) {
                builder.append('\n');
            }
        }
        return builder.toString();
    }
}
