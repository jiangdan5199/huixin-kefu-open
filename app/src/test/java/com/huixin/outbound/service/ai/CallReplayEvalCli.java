package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 本地命令行真实百炼多轮对抗回放评测器（按需手动执行，不绑定默认单测套件）。
 *
 * <p>用法示例：通过测试编译 classpath 传入 {@code BAILIAN_API_KEY} 与模型名，
 * 自动对“不方便你要什么 / 什么设备呀 / 凭啥打过来 / 都不方便”4 轮高难对抗样本统计
 * {@code @plan} 遵守率、端到端耗时与反问防误挂表现，便于直观对比 {@code deepseek-v4.1-flash-1017} 与 {@code qwen-plus-latest}。
 */
public final class CallReplayEvalCli {

    private CallReplayEvalCli() {
    }

    public static void main(String[] args) throws Exception {
        String apiKey = System.getenv("BAILIAN_API_KEY");
        if (apiKey == null || apiKey.trim().isEmpty()) {
            System.out.println("SKIP: set BAILIAN_API_KEY to run live replay eval");
            return;
        }
        String model = (args != null && args.length > 0 && !args[0].trim().isEmpty())
                ? args[0].trim() : "deepseek-v4.1-flash-1017";
        BailianConfig cfg = BailianConfig.createForTest(
                apiKey, "cn-beijing", "fun-asr-flash-8k-realtime", model, "qwen-audio-3.1-tts-flash");
        BailianLlmClient client = new BailianLlmClient(cfg, BailianAsrClient.defaultHttpClient());

        AgentEntity agent = new AgentEntity();
        agent.shortName = "周晴";
        agent.customerRole = "VIP复购客户";
        agent.scenario = "老客续费 / 满意度回访";
        AgentStageEntity stage = new AgentStageEntity();
        stage.stageName = "体验切入";
        stage.stagePrompt = "了解最近使用顺不顺手";

        AdaptiveConversationBrain brain = new AdaptiveConversationBrain();
        CustomerCallProfile profile = new CustomerCallProfile();
        profile.onOpeningSpoken();
        List<BailianLlmClient.Message> history = new ArrayList<>();
        history.add(BailianLlmClient.Message.assistant("喂，您好，我是慧欣的周晴，想回访下最近的使用情况，方便聊两句吗？"));

        List<String> turns = Arrays.asList(
                "不方便。你要什么？",
                "什么设备呀？",
                "你都不知道为什么给我打电话？",
                "都不方便。"
        );
        int planParsed = 0;
        for (int i = 0; i < turns.size(); i++) {
            String u = turns.get(i);
            history.add(BailianLlmClient.Message.user(u));
            brain.onCustomerTurn(u, profile, stage, false, false, false);
            String rag = "[1] 老客续费政策：连续 12 个月无投诉的老客户续费可享 8 折优惠，并赠送一次上门巡检服务。";
            TtsVoiceCatalog.VoiceProfile vp = TtsVoiceCatalog.resolveVoiceProfile("自然女声·知夏", "qwen-audio-3.1-tts-flash");
            String staticMain = "# 角色与逻辑原则\n你是周晴（获授权的老客续费顾问）。前提未明不编造，已承诺动作不重复。";
            String dynamicTail = rag + "\n\n"
                    + OrchestratorPromptBuilder.buildFactLedgerBlock(agent, "", "", "", history, rag, vp)
                    + "\n\n" + profile.formatCompactLedgerLine(brain.shouldHideSalesStage())
                    + "\n\n" + brain.formatPromptBlock()
                    + OrchestratorPromptBuilder.buildLeanExecutionFooter(
                            stage, 1, 4, "", false, false, stage.stagePrompt,
                            brain.isVerificationBlocked(), brain.isCallerBusyMode(), brain.getCommittedActionsSnapshot());
            String sys = OrchestratorPromptBuilder.assemblePrefixCachePrompt(
                    staticMain, "",
                    OrchestratorPromptBuilder.buildThinkFirstProtocolBlock(Collections.emptyList(), null),
                    dynamicTail);

            List<BailianLlmClient.Message> req = new ArrayList<>();
            req.add(BailianLlmClient.Message.system(sys));
            req.addAll(history);

            long t0 = System.currentTimeMillis();
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> rawOut = new AtomicReference<>("");
            client.stream(req, 0.55f, 160, new BailianLlmClient.Callback() {
                @Override public void onToken(String delta) {}
                @Override public void onComplete(String fullText) { rawOut.set(fullText); latch.countDown(); }
                @Override public void onError(Throwable error) { rawOut.set("ERR:" + error.getMessage()); latch.countDown(); }
            });
            latch.await(20, TimeUnit.SECONDS);
            long elapsed = System.currentTimeMillis() - t0;

            StringBuilder spoken = new StringBuilder();
            TurnPlan[] parsedHolder = new TurnPlan[]{TurnPlan.empty()};
            ThinkingStreamFilter filter = new ThinkingStreamFilter(true, new ThinkingStreamFilter.Listener() {
                @Override public void onPlan(TurnPlan plan) { parsedHolder[0] = plan; }
                @Override public void onSpokenDelta(String d) { spoken.append(d); }
            });
            filter.onDelta(rawOut.get());
            filter.finish();
            if (parsedHolder[0].parsed) planParsed++;
            brain.onPlanUpdated(parsedHolder[0], u);
            brain.onAiTurnCompleted(spoken.toString(), true);
            history.add(BailianLlmClient.Message.assistant(spoken.toString()));
            System.out.println("TURN " + (i + 1) + " (" + elapsed + "ms) user=" + u);
            System.out.println("  PLAN: " + parsedHolder[0].toLogString());
            System.out.println("  SAY : " + spoken);
        }
        System.out.println("MODEL=" + model + " PLAN_COMPLIANCE=" + planParsed + "/" + turns.size());
    }
}
