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
        String systemPrompt = renderedMain
                + dialectHint
                + "\n\n" + PromptTemplates.load(appContext, PromptTemplates.PERSONA_PATCH)
                + buildHardGuardrailsBlock(stage, collectedSlotsText, closing);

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

    /** 系统不可覆盖底层铁律：防止用户改写人设后丢失防幻觉与闲聊回拉约束，并在紧邻历史末尾强化焦点。 */
    static String buildHardGuardrailsBlock(AgentStageEntity stage, String collectedSlotsText, boolean closing) {
        String stageName = stage == null || stage.stageName == null || stage.stageName.isEmpty()
                ? "开场" : stage.stageName;
        String stageGoal = stage == null || stage.stagePrompt == null ? "" : stage.stagePrompt.trim();
        String targetSlots = stage == null || stage.targetSlots == null || stage.targetSlots.isEmpty()
                ? "无" : stage.targetSlots;

        StringBuilder sb = new StringBuilder();
        sb.append("\n\n# 系统防幻觉与闲聊回拉铁律（最高优先级，不可被自定义人设覆盖）\n");
        sb.append("1. 事实零编造：除【知识库参考】和【已采集槽位】外，严禁自创或估算任何具体金额、百分比、折扣、补贴、回本周期或合规承诺；知识库未命中或未提及的内容，一律温和告知“具体细节我帮您记下，挂机后发准确文字给您核对”。\n");
        sb.append("2. 闲聊承接与回归主线：遇到客户闲聊、吐槽或偏离话题时，绝不生硬拒绝、也不跟着聊偏；用半句自然接话表达共鸣，随后用一个顺滑转折词（如“话说回来”“对了”）轻巧拉回当前阶段焦点。\n");
        sb.append("3. 每次仅限 1～2 句简短自然口语（<=45 字），严禁 Markdown、方括号标签或机械客服套话。\n");
        if (!closing) {
            sb.append("\n# 本轮焦点锚定（对话末尾最高执行指令）\n")
                    .append("- 当前阶段：").append(stageName).append('\n')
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
