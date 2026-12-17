package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.db.entity.AgentStageEntity;

import org.junit.Assert;
import org.junit.Test;

public class OrchestratorPromptBuilderTest {

    @Test
    public void hardGuardrailsAndFocusAnchorPresentEvenForCustomStages() {
        AgentStageEntity stage = new AgentStageEntity();
        stage.stageName = "需求摸底";
        stage.stagePrompt = "确认客户所在城市与开店预算";
        stage.targetSlots = "所在城市,开店预算";

        String block = OrchestratorPromptBuilder.buildHardGuardrailsBlock(stage, "所在城市=杭州", false);
        Assert.assertTrue(block.contains("系统防幻觉与真人表达铁律"));
        Assert.assertTrue(block.contains("事实零编造"));
        Assert.assertTrue(block.contains("闲聊承接与回归主线"));
        Assert.assertTrue(block.contains("去 AI 味"));
        Assert.assertTrue(block.contains("您随便提"));
        Assert.assertTrue(block.contains("本轮焦点锚定"));
        Assert.assertTrue(block.contains("需求摸底"));
        Assert.assertTrue(block.contains("确认客户所在城市与开店预算"));
        Assert.assertTrue(block.contains("所在城市=杭州"));

        String closingBlock = OrchestratorPromptBuilder.buildHardGuardrailsBlock(stage, "", true);
        Assert.assertFalse(closingBlock.contains("本轮焦点锚定"));
        Assert.assertTrue(closingBlock.contains("干脆收尾"));

        String midFlowBlock = OrchestratorPromptBuilder.buildHardGuardrailsBlock(
                stage, 1, 4, "1.身份确认[已过] -> 【当前 2/4:需求摸底】 -> 3.方案 -> 4.收口",
                "所在城市=杭州", false, false);
        Assert.assertTrue(midFlowBlock.contains("全流程进度"));
        Assert.assertTrue(midFlowBlock.contains("严禁提前收尾"));

        String interruptedBlock = OrchestratorPromptBuilder.buildHardGuardrailsBlock(stage, "", false, true);
        Assert.assertTrue(interruptedBlock.contains("被打断衔接指令"));
        Assert.assertTrue(interruptedBlock.contains("在此处被客户打断"));
    }
}
