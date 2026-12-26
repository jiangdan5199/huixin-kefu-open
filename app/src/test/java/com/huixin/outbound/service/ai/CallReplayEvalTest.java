package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.service.call.TranscriptLine;
import com.huixin.outbound.ui.workbench.CallJsonParser;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Codex 式多轮对抗回放评测套件（零网络依赖，覆盖真实第 43/45 通刁钻场景全链路）：
 * 1) 无订单时从“忙碌克制”→“阻塞接管”→“防重复道歉”→“问号防误挂”的因果推演；
 * 2) CRM customVarsJson/tag 注入后，系统自动解除缺失前提阻塞并允许正常推荐；
 * 3) KV Prefix Cache 首段字节跨轮完全复用；
 * 4) TurnPlan 推理摘要持久化序列化/反序列化往返无损。
 */
public class CallReplayEvalTest {

    @Test
    public void offlineReplayCall45ScenarioMaintainsCausalityWithoutHallucination() {
        AgentEntity agent = new AgentEntity();
        agent.shortName = "周晴";
        agent.scenario = "老客续费 / 满意度回访";
        AgentStageEntity stage0 = new AgentStageEntity();
        stage0.stageName = "破冰确认";
        stage0.stagePrompt = "直接问最近用得顺不顺利。";

        AdaptiveConversationBrain brain = new AdaptiveConversationBrain();
        CustomerCallProfile profile = new CustomerCallProfile();
        profile.onOpeningSpoken();
        String policyRag = "[1] 老客续费政策：连续 12 个月无投诉的老客户续费可享 8 折优惠，并赠送一次上门巡检服务。";

        // 第 1 轮：客户开场拒推并追问“不方便。你要什么？”
        String u1 = "不方便。你要什么？";
        brain.onCustomerTurn(u1, profile, stage0, false, false, false);
        Assert.assertTrue(brain.isCallerBusyMode());
        String footer1 = OrchestratorPromptBuilder.buildLeanExecutionFooter(
                stage0, 0, 4, "", false, false, stage0.stagePrompt,
                brain.isVerificationBlocked(), brain.isCallerBusyMode(), brain.getCommittedActionsSnapshot());
        Assert.assertTrue(footer1.contains("客户忙碌克制模式"));
        Assert.assertFalse(profile.formatCompactLedgerLine(brain.shouldHideSalesStage()).contains("权益状态"));

        // 第 2 轮：客户问“什么设备呀？” → @plan 触发 VERIFY 阻塞且流式剥离不泄密
        String u2 = "什么设备呀？";
        brain.onCustomerTurn(u2, profile, stage0, false, false, false);
        StringBuilder spoken2 = new StringBuilder();
        List<TurnPlan> plans2 = new ArrayList<>();
        ThinkingStreamFilter filter = new ThinkingStreamFilter(true, new ThinkingStreamFilter.Listener() {
            @Override public void onPlan(TurnPlan plan) { plans2.add(plan); }
            @Override public void onSpokenDelta(String d) { spoken2.append(d); }
        });
        filter.onDelta("@plan{act=VERIFY,tone=质疑直答,gap=未接入订单购买型号,commit=先核对购买记录再回电,adv=false,end=false,chk=停推巡检先核对}\n>>>\n");
        filter.onDelta("不好意思，我手头没显示具体型号，我记下来对完购买记录再给您准话。");
        filter.finish();

        Assert.assertEquals(1, plans2.size());
        TurnPlan p2 = plans2.get(0);
        Assert.assertTrue(p2.isVerificationBlocker());
        Assert.assertFalse(spoken2.toString().contains("@plan"));
        Assert.assertFalse(p2.formatUiBadge().isEmpty());

        brain.onPlanUpdated(p2, u2);
        brain.onAiTurnCompleted(spoken2.toString(), true);
        Assert.assertTrue(brain.isVerificationBlocked());

        // 第 3 轮：客户追责 → 阻塞接管提示“严禁重复道歉或重说一遍”，且隐去销售剧本
        String u3 = "你都不知道为什么给我打电话";
        brain.onCustomerTurn(u3, profile, stage0, false, false, false);
        String footer3 = OrchestratorPromptBuilder.buildLeanExecutionFooter(
                stage0, 0, 4, "", false, false, stage0.stagePrompt,
                brain.isVerificationBlocked(), brain.isCallerBusyMode(), brain.getCommittedActionsSnapshot());
        Assert.assertTrue(footer3.contains("核实阻塞接管"));
        Assert.assertTrue(footer3.contains("严禁重复道歉或重说一遍"));
        Assert.assertFalse(footer3.contains("顺不顺利"));

        // 第 4 轮：“都不方便。”不得被 CALLBACK prefilter 误杀，问句不得误挂断
        AgentGlobalIntentEntity busyIntent = new AgentGlobalIntentEntity();
        busyIntent.actionType = AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP;
        Assert.assertFalse(AdaptiveConversationBrain.isUnambiguousHardRefusal("都不方便。", busyIntent));
        Assert.assertTrue(IntentRoutingHelper.endsWithQuestion("那您什么时候方便接，我就按您说的时间打。"));
        Assert.assertFalse(IntentRoutingHelper.isClosingFarewell("那您什么时候方便接，我就按您说的时间打。", true));

        // 推理摘要写入转写 JSON 并可无损反序列化回放
        TranscriptLine line = new TranscriptLine(
                TranscriptLine.ROLE_AI, spoken2.toString(), 18000L, TranscriptLine.MARKER_NONE, p2.formatUiBadge());
        String json = PostCallIntentAnalyzer.buildTranscriptJson(Collections.singletonList(line));
        List<TranscriptLine> decoded = CallJsonParser.parseTranscript(json);
        Assert.assertEquals(1, decoded.size());
        Assert.assertEquals(p2.formatUiBadge(), decoded.get(0).reasoning);
    }

    @Test
    public void crmCustomVarsInjectResolvedProductFactAndUnlockKvPrefixCache() {
        CustomerEntity crm = new CustomerEntity();
        crm.name = "张先生";
        crm.tag = "老客VIP";
        crm.customVarsJson = "{\"购买型号\":\"净水器Pro\",\"下单日期\":\"2026-11-15\"}";
        Map<String, String> vars = CallMemoryLoader.extractCustomerProfileVars(crm);
        Assert.assertEquals("净水器Pro", vars.get("购买型号"));
        Assert.assertEquals("老客VIP", vars.get("客户标签"));

        String memBlock = CallMemoryLoader.formatMemoryBlock(
                Collections.<CallAttemptEntity>emptyList(), crm, System.currentTimeMillis());
        Assert.assertTrue(memBlock.contains("已登记CRM档案"));
        Assert.assertTrue(memBlock.contains("净水器Pro"));

        AgentEntity renewal = new AgentEntity();
        renewal.scenario = "老客续费 / 满意度回访";
        TtsVoiceCatalog.VoiceProfile vp = TtsVoiceCatalog.resolveVoiceProfile("自然女声·知夏", "qwen-audio-3.1-tts-flash");
        String ledgerWithCrm = OrchestratorPromptBuilder.buildFactLedgerBlock(
                renewal, "张先生", "购买型号=净水器Pro", memBlock, null,
                "老客续费政策：连续 12 个月无投诉享 8 折。", vp);
        Assert.assertFalse("CRM 已登记购买型号时不得误报未接入订单明细",
                ledgerWithCrm.contains("[缺失前提·未接入订单明细]"));

        // KV Prefix Cache 首段稳定性检验：不同轮次仅动态尾部变化，静态前缀字节完全一致
        String staticMain = "# 角色与逻辑原则\n你是周晴，像真人顾问一样思考再回答。";
        String thinkSpec = OrchestratorPromptBuilder.buildThinkFirstProtocolBlock(Collections.emptyList(), null);
        String turn1Prompt = OrchestratorPromptBuilder.assemblePrefixCachePrompt(
                staticMain, "", thinkSpec, "# 动态尾\n第1轮焦点：开场确认");
        String turn2Prompt = OrchestratorPromptBuilder.assemblePrefixCachePrompt(
                staticMain, "", thinkSpec, "# 动态尾\n第2轮焦点：权益介绍\n知识库：8折优惠");
        int prefixCut = turn1Prompt.indexOf("# 动态尾");
        Assert.assertTrue(prefixCut > 200);
        Assert.assertEquals(turn1Prompt.substring(0, prefixCut), turn2Prompt.substring(0, prefixCut));

        // 精细规则验证：通用开场应声提示不得再泄漏单一场景的“最近用着还顺利吗”，且瞬态槽位不得污染持久 CRM 档案
        CustomerCallProfile postOpenProfile = new CustomerCallProfile();
        postOpenProfile.onOpeningSpoken();
        String postInstr = postOpenProfile.buildPostOpeningInstruction();
        Assert.assertFalse(postInstr.contains("最近用着还顺利吗"));
        Assert.assertTrue(com.huixin.outbound.data.repository.CustomerRepository.isDurableProfileSlot("购买型号"));
        Assert.assertTrue(com.huixin.outbound.data.repository.CustomerRepository.isDurableProfileSlot("所在城市"));
        Assert.assertFalse(com.huixin.outbound.data.repository.CustomerRepository.isDurableProfileSlot("下一步动作"));
        Assert.assertFalse(com.huixin.outbound.data.repository.CustomerRepository.isDurableProfileSlot("核心关切"));
    }
}
