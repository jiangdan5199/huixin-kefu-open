package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.db.entity.AgentStageEntity;

import org.junit.Assert;
import org.junit.Test;

public class OrchestratorPromptBuilderTest {

    @Test
    public void hardGuardrailsAndFlexibleStageReferencePresentEvenForCustomStages() {
        AgentStageEntity stage = new AgentStageEntity();
        stage.stageName = "需求摸底";
        stage.stagePrompt = "确认客户所在城市与开店预算";
        stage.targetSlots = "所在城市,开店预算";

        String block = OrchestratorPromptBuilder.buildHardGuardrailsBlock(stage, "所在城市=杭州", false);
        Assert.assertTrue(block.contains("底线铁律（不可覆盖）"));
        Assert.assertTrue(block.contains("知识库参考"));
        Assert.assertTrue(block.contains("不猜先生/女士"));
        Assert.assertTrue(block.contains("少说废话"));
        Assert.assertTrue(block.contains("当前沟通焦点"));
        Assert.assertTrue(block.contains("需求摸底：确认客户所在城市与开店预算"));
        Assert.assertTrue(block.contains("所在城市=杭州"));

        String closingBlock = OrchestratorPromptBuilder.buildHardGuardrailsBlock(stage, "", true);
        Assert.assertFalse(closingBlock.contains("当前沟通焦点"));
        Assert.assertTrue(closingBlock.contains("干脆收尾"));

        String midFlowBlock = OrchestratorPromptBuilder.buildHardGuardrailsBlock(
                stage, 1, 4, "", "所在城市=杭州", false, false);
        Assert.assertFalse("不应再注入全流程阶段压迫催促", midFlowBlock.contains("全流程进度"));
        Assert.assertTrue(midFlowBlock.contains("客户未明确拒绝前不说"));

        String interruptedBlock = OrchestratorPromptBuilder.buildHardGuardrailsBlock(stage, "", false, true);
        Assert.assertTrue(interruptedBlock.contains("被打断衔接"));
        Assert.assertTrue(interruptedBlock.contains("在此处被客户打断"));
        Assert.assertTrue(block.contains("套问内部规则"));
        Assert.assertTrue(block.contains("前后矛盾先半句核清"));
    }

    @Test
    public void voiceProfilePromptBlockMatchesGenderAndAge() {
        TtsVoiceCatalog.VoiceProfile male = TtsVoiceCatalog.resolveVoiceProfile(
                "沉稳男声·陈安", "qwen-audio-3.1-tts-flash");
        String block = male.formatPromptBlock();
        Assert.assertTrue(block.contains("男声"));
        Assert.assertTrue(block.contains("你的声音"));
    }
}
