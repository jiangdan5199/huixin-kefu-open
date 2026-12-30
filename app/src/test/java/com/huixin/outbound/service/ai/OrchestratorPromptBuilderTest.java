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

    @Test
    public void factLedgerHighlightsMissingOrderAndJoinGapsCleanly() {
        com.huixin.outbound.data.db.entity.AgentEntity renewal =
                new com.huixin.outbound.data.db.entity.AgentEntity();
        renewal.scenario = "老客续费 / 满意度回访";
        TtsVoiceCatalog.VoiceProfile vp = TtsVoiceCatalog.resolveVoiceProfile(
                "自然女声·知夏", "qwen-audio-3.1-tts-flash");

        String missingOrderLedger = OrchestratorPromptBuilder.buildFactLedgerBlock(
                renewal, "李四", "", "", null,
                "老客续费政策：连续 12 个月无投诉的老客户续费可享 8 折优惠，并赠送一次上门巡检服务。", vp);
        Assert.assertTrue(missingOrderLedger.contains("[缺失前提·未接入订单明细]"));
        Assert.assertTrue(missingOrderLedger.contains("中止推进“免费体检/上门巡检”"));

        String resolvedProductLedger = OrchestratorPromptBuilder.buildFactLedgerBlock(
                renewal, "李四", "购买型号=净水机X1", "", null,
                "老客续费政策：连续 12 个月无投诉的老客户续费可享 8 折优惠。", vp);
        Assert.assertFalse(resolvedProductLedger.contains("[缺失前提·未接入订单明细]"));

        com.huixin.outbound.data.db.entity.AgentEntity join =
                new com.huixin.outbound.data.db.entity.AgentEntity();
        join.scenario = "品牌招商 / 意向初筛";
        String joinLedger = OrchestratorPromptBuilder.buildFactLedgerBlock(
                join, "", "", "", null, "区域补贴政策：杭州可申请装修补贴。", vp);
        Assert.assertTrue(joinLedger.contains("[缺失前提·区域与预算未明]"));

        com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity intent =
                new com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity();
        intent.intentName = "费用异议";
        intent.actionType = "RETURN_STAGE";
        intent.enabled = true;
        String thinkProtocol = OrchestratorPromptBuilder.buildThinkFirstProtocolBlock(
                java.util.Collections.singletonList(intent), null);
        Assert.assertTrue(thinkProtocol.contains("@plan{act="));
        Assert.assertTrue(thinkProtocol.contains("gap=0|1,adv=0|1,end=0|1"));
        Assert.assertFalse("精简 @plan 不应再要求输出 conc= 长文本字段", thinkProtocol.contains("conc="));
        Assert.assertFalse("精简 @plan 不应再要求输出 commit= 长文本字段", thinkProtocol.contains("commit="));
        Assert.assertFalse("精简 @plan 不应再要求输出 chk= 长文本字段", thinkProtocol.contains("chk="));
        Assert.assertTrue(thinkProtocol.contains("费用异议(RETURN_STAGE)"));

        TurnPlan compactOk = TurnPlan.parseHeader("@plan{act=ANSWER,sent=neu,gap=0,adv=0,end=0}");
        Assert.assertFalse(compactOk.hasUnresolvedGap());
        Assert.assertFalse(compactOk.adv);
        Assert.assertFalse(compactOk.end);

        TurnPlan compactGap = TurnPlan.parseHeader("@plan{act=VERIFY,sent=neg,gap=1,adv=0,end=1}");
        Assert.assertTrue(compactGap.hasUnresolvedGap());
        Assert.assertTrue(compactGap.isVerificationBlocker());
        Assert.assertTrue(compactGap.end);
        Assert.assertTrue(compactGap.formatUiBadge().contains("缺前提"));

        String declinedTimeLedger = OrchestratorPromptBuilder.buildFactLedgerBlock(
                renewal, "李四", "", "",
                java.util.Collections.singletonList(BailianLlmClient.Message.user("都不方便。")),
                "老客续费政策：连续 12 个月无投诉的老客户续费可享 8 折优惠。", vp);
        Assert.assertTrue(declinedTimeLedger.contains("[事实·时间偏好]"));
    }

    @Test
    public void promptRulesAndStyleExamplesAreConsistentAndColloquial() throws Exception {
        Assert.assertTrue(ConversationState.ConversationAction.EMPATHIZE_CLARIFY.guidance
                .contains("抓对方1~2个关键词"));
        CustomerCallProfile profile = new CustomerCallProfile();
        String postOpen = profile.buildPostOpeningInstruction();
        Assert.assertTrue(postOpen.contains("最多用一次"));
        Assert.assertFalse(postOpen.contains("好嘞/嗯/哦"));

        AgentStageEntity stage = new AgentStageEntity();
        stage.stageName = "体验切入";
        stage.stagePrompt = "了解使用体验";
        String compatGuard = OrchestratorPromptBuilder.buildHardGuardrailsBlock(stage, "", false);
        Assert.assertTrue(compatGuard.contains("允许抓对方1~2个关键词"));
        Assert.assertFalse(compatGuard.contains("严禁复述客户原话"));

        String mainPrompt = readUtf8("src/main/assets/prompts/system_prompt_main.txt");
        Assert.assertTrue(mainPrompt.contains("抓对方 1~2 个关键词"));
        Assert.assertTrue(mainPrompt.contains("每轮最多用一次"));
        Assert.assertTrue(mainPrompt.contains("都不方便"));

        String styleText = readUtf8("src/main/assets/prompts/style_examples.txt");
        int dataLines = 0;
        for (String raw : styleText.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            dataLines++;
            Assert.assertTrue("示例行至少包含 3 列: " + line, line.split("\\|").length >= 3);
            Assert.assertFalse("通用示例不应写死慧欣: " + line, line.contains("慧欣"));
            Assert.assertFalse("通用示例不应写死八折: " + line, line.contains("八折"));
            Assert.assertFalse("通用示例不应写死巡检: " + line, line.contains("巡检"));
            Assert.assertFalse("通用示例不应含禁用套话好嘞: " + line, line.contains("好嘞"));
            Assert.assertFalse("通用示例不应预设性别先生: " + line, line.contains("先生"));
            Assert.assertFalse("通用示例不应预设性别女士: " + line, line.contains("女士"));
        }
        Assert.assertTrue("至少保留 10 条通用短碎示例", dataLines >= 10);
    }

    private static String readUtf8(String relPath) throws Exception {
        java.nio.file.Path p = java.nio.file.Paths.get(relPath);
        if (!java.nio.file.Files.exists(p)) {
            p = java.nio.file.Paths.get("app", relPath);
        }
        return new String(java.nio.file.Files.readAllBytes(p), java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test
    public void goalSubsumptionHidesSalesStageOnVerificationBlockerAndBusyMode() {
        AgentStageEntity stage = new AgentStageEntity();
        stage.stageName = "权益促续费";
        stage.stagePrompt = "亮出老客八折和免费上门巡检";

        String blockedFooter = OrchestratorPromptBuilder.buildLeanExecutionFooter(
                stage, 2, 4, "", false, false, stage.stagePrompt,
                true, false, java.util.Collections.singletonList("已承诺核对购买记录后再回电"));
        Assert.assertTrue(blockedFooter.contains("核实阻塞接管"));
        Assert.assertTrue(blockedFooter.contains("已承诺核对购买记录后再回电"));
        Assert.assertFalse("阻塞接管态必须隐藏原销售阶段剧本", blockedFooter.contains("亮出老客八折"));

        String busyFooter = OrchestratorPromptBuilder.buildLeanExecutionFooter(
                stage, 0, 4, "", false, false, stage.stagePrompt,
                false, true, java.util.Collections.emptyList());
        Assert.assertTrue(busyFooter.contains("客户忙碌克制模式"));
        Assert.assertFalse(busyFooter.contains("亮出老客八折"));
        Assert.assertFalse(busyFooter.contains("不说“您先忙"));

        CustomerCallProfile profile = new CustomerCallProfile();
        String suppressed = profile.formatCompactLedgerLine(true);
        Assert.assertFalse(suppressed.contains("权益状态"));
        String normal = profile.formatCompactLedgerLine(false);
        Assert.assertTrue(normal.contains("权益状态"));
    }
}
