package com.huixin.outbound.service.ai;

import android.content.Context;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.service.ai.dto.IntentClassification;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 通话编排器：主线阶段分步提词 + 全局意图旁路路由 + 槽位提取 + 本地 RAG 注入。
 *
 * <p>每收到一句完整客户语句（ASR final）即按 4 步编排：
 * ① 全局意图快速拦截（本地关键词初筛 + 轻量语义分类）；
 * ② 主线阶段动态组装 Prompt（仅注入当前阶段提词、待采集槽位、耳语队列与最近 6 轮上下文）；
 * ③ VAD 打断与弱网兜底（由 {@link BailianDuplexVoiceEngine} 负责）；
 * ④ 实况 UI 联动（阶段进度条与橙色意图拦截横幅）。
 */
public class StageIntentOrchestrator {

    private static final String TAG = "StageOrchestrator";

    /** 内置系统意图的结束通话动作（是否结束通话完全由模型判断）。 */
    public static final String ACTION_END_CALL = "END_CALL";

    /** 播报闸门最长关闭时间：分类器超过该时间未返回则直接放行主回复。 */
    private static final long GATE_OPEN_TIMEOUT_MS = 450L;

    /** 单通电话最多做几次静默探测：超过后不再追问，避免对无应答客户反复打扰。 */
    public static final int MAX_SILENCE_PROBES = 3;

    private final android.os.Handler mainHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final AiRuntimeConfig aiConfig;

    /** 编排回调。 */
    public interface Callback {
        void onStageChanged(int index, int total, String stageName);

        /** 全局意图拦截横幅；空串表示隐藏。 */
        void onIntentBanner(String text);

        /** 播报完毕后需要挂断。 */
        void onHangupAfterSpeech(String reason);

        void onMarkCustomerGrade(String grade);

        void onCallbackReminderCreated(long remindAtMs, String reason);

        void onError(String message);
    }

    private final Context appContext;
    private final BailianDuplexVoiceEngine engine;
    private final LocalRagEngine ragEngine;
    private final Callback callback;
    private final long agentId;
    private final long customerId;
    private final String customerName;
    private final List<Long> kbDocIds = new ArrayList<>();
    private final int maxHistoryMessages;
    private final int maxTurnsPerStage;

    private final List<BailianLlmClient.Message> history = new ArrayList<>();
    private final Map<String, String> collectedSlots = new LinkedHashMap<>();
    private final Object turnLock = new Object();
    private final SmallTalkStateTracker smallTalkTracker = new SmallTalkStateTracker();

    private AgentEntity agent;
    private List<AgentStageEntity> stages = new ArrayList<>();
    private List<AgentGlobalIntentEntity> intents = new ArrayList<>();
    private int stageIndex;
    private int turnsInStage;
    private long turnSeq;
    private boolean turnAdvanceHint;
    private boolean turnStageAdvanced;
    private boolean turnMainlineCompleted;
    private boolean turnSuppressAdvance;
    private String lastAiSentence = "";
    private String pendingHangupReason;
    private String pendingCallbackTimeText;
    private volatile boolean prepared;
    private volatile boolean openingRequested;
    private volatile boolean stopped;

    public StageIntentOrchestrator(Context context, BailianDuplexVoiceEngine engine, long agentId,
                                   long customerId, String customerName, Callback callback) {
        this.appContext = context.getApplicationContext();
        this.engine = engine;
        this.ragEngine = new LocalRagEngine(appContext);
        this.agentId = agentId;
        this.customerId = customerId;
        this.customerName = customerName == null ? "" : customerName;
        this.callback = callback;
        this.aiConfig = AiRuntimeConfig.get(appContext);
        SlotExtractor.init(appContext);
        this.gateOpenRunnable = () -> engine.setSpeechGate(true);
        com.huixin.outbound.data.prefs.SecurePrefsManager prefs =
                com.huixin.outbound.data.prefs.SecurePrefsManager.get(appContext);
        this.maxHistoryMessages = Math.max(2, prefs.getDialogHistoryRounds() * 2);
        this.maxTurnsPerStage = Math.max(1, prefs.getMaxTurnsPerStage());
    }

    /** 加载智能体、阶段与全局意图配置。 */
    public void prepare(Runnable onReady) {
        AgentRepository.get(appContext).loadById(agentId, new RepositoryCallback<AgentEntity>() {
            @Override
            public void onSuccess(AgentEntity result) {
                agent = result;
                if (agent == null) {
                    notifyError("智能体不存在，无法发起通话");
                    return;
                }
                engine.configureForAgent(appContext, agent);
                kbDocIds.clear();
                for (String raw : com.huixin.outbound.util.JsonUtil.toStringList(agent.kbIdsJson)) {
                    try {
                        kbDocIds.add(Long.parseLong(raw.trim()));
                    } catch (NumberFormatException ignored) {
                        Logger.w(TAG, "忽略非法知识库 id: " + raw);
                    }
                }
                if (kbDocIds.isEmpty()) {
                    Logger.w(TAG, "智能体未关联任何知识库文档，本通通话将不注入知识库内容");
                }
                loadStagesAndIntents(onReady);
            }

            @Override
            public void onError(Throwable error) {
                notifyError("加载智能体失败：" + messageOf(error));
            }
        });
    }

    private void loadStagesAndIntents(Runnable onReady) {
        AgentRepository.get(appContext).loadStages(agentId, new RepositoryCallback<List<AgentStageEntity>>() {
            @Override
            public void onSuccess(List<AgentStageEntity> result) {
                stages = result == null ? new ArrayList<>() : new ArrayList<>(result);
                AgentRepository.get(appContext).loadEnabledIntents(agentId,
                        new RepositoryCallback<List<AgentGlobalIntentEntity>>() {
                            @Override
                            public void onSuccess(List<AgentGlobalIntentEntity> intentResult) {
                                intents = intentResult == null ? new ArrayList<>() : new ArrayList<>(intentResult);
                                prepared = true;
                                publishStage();
                                if (onReady != null) {
                                    onReady.run();
                                }
                                if (openingRequested && !stopped) {
                                    openingRequested = false;
                                    startWithOpening();
                                }
                            }

                            @Override
                            public void onError(Throwable error) {
                                intents = new ArrayList<>();
                                prepared = true;
                                publishStage();
                                if (onReady != null) {
                                    onReady.run();
                                }
                                if (openingRequested && !stopped) {
                                    openingRequested = false;
                                    startWithOpening();
                                }
                            }
                        });
            }

            @Override
            public void onError(Throwable error) {
                notifyError("加载阶段配置失败：" + messageOf(error));
            }
        });
    }

    /** 播报开场白（若配置尚在加载则挂起，加载完自动播报）。 */
    public void startWithOpening() {
        if (stopped) {
            return;
        }
        if (!prepared || agent == null) {
            openingRequested = true;
            return;
        }
        openingRequested = false;
        String opening = agent.openingText == null ? "" : agent.openingText.trim();
        if (opening.isEmpty()) {
            return;
        }
        engine.speakFixed(opening);
        synchronized (turnLock) {
            lastAiSentence = opening;
            history.add(BailianLlmClient.Message.assistant(opening));
            trimHistoryLocked();
        }
    }

    /** 客户完整语句入口。 */
    public void onCustomerSentence(String text) {
        if (stopped || text == null || text.trim().isEmpty()) {
            return;
        }
        String userText = text.trim();
        final long turnId;
        synchronized (turnLock) {
            history.add(BailianLlmClient.Message.user(userText));
            trimHistoryLocked();
            AgentStageEntity stage = currentStageLocked();
            SlotExtractor.update(collectedSlots, stage == null ? "" : stage.targetSlots, userText);
            turnId = ++turnSeq;
            turnAdvanceHint = false;
            turnStageAdvanced = false;
            turnMainlineCompleted = false;
            turnSuppressAdvance = false;
            turnsInStage++;
        }

        AgentGlobalIntentEntity localHit = IntentRoutingHelper.prefilter(userText, intents);
        if (localHit != null && !IntentRoutingHelper.isHangupAction(localHit.actionType)) {
            // 非挂断类意图可走本地快速通道（零网络开销）
            engine.setSpeechGate(true);
            applyIntent(localHit, null, userText, turnId);
            return;
        }
        // 并行：先关闭闸门等待最多 450ms（让意图与闲聊/跑题路由器优先裁决），避免未判断前先误播主回复。
        engine.setSpeechGate(false);
        scheduleGateOpen();
        mainlineTurn(userText, null, turnId);
        classifyIntent(userText, false, 0, 0, turnId);
    }

    /** 闸门兜底：分类器过慢时按时开门，避免拖慢首字延迟。 */
    private void scheduleGateOpen() {
        mainHandler.removeCallbacks(gateOpenRunnable);
        mainHandler.postDelayed(gateOpenRunnable, GATE_OPEN_TIMEOUT_MS);
    }

    private final Runnable gateOpenRunnable;

    /**
     * 客户长时间静默：按探测次数阶梯式承接，由模型判断是继续引导还是结束通话。
     *
     * <p>第 1 次只确认线路与是否在听；第 2 次收窄成是否题并给出回拨台阶；
     * 第 3 次由模型决定礼貌收尾还是继续。客户一旦开口，阶梯从第 1 次重新开始。
     *
     * @param silentSeconds 客户已静默的秒数
     * @param probeIndex    本通电话第几次静默探测（从 1 开始）
     */
    public void onSilenceDetected(int silentSeconds, int probeIndex) {
        if (stopped || pendingHangupReason != null) {
            return;
        }
        final long baselineTurn;
        synchronized (turnLock) {
            baselineTurn = turnSeq;
        }
        engine.setSpeechGate(false);
        scheduleGateOpen();
        classifyIntent(silenceProbeText(silentSeconds, probeIndex), true, silentSeconds, probeIndex, baselineTurn);
    }

    /** 静默探测的合成输入：带上探测次数，让分类器按阶梯决策。 */
    private static String silenceProbeText(int silentSeconds, int probeIndex) {
        return "（客户已静默 " + silentSeconds + " 秒未说话，本通电话第 " + probeIndex + " 次静默探测）";
    }

    /** 客户静默且模型判断继续时，由模型主动承接一句；指令文案按阶梯取自 assets。 */
    private void proactiveFollowUp(int silentSeconds, int probeIndex) {
        int level = Math.max(1, Math.min(MAX_SILENCE_PROBES, probeIndex));
        String instruction = aiConfig.instruction("silenceFollowUp" + level, "");
        if (instruction.isEmpty()) {
            instruction = aiConfig.instruction("silenceFollowUp",
                    "客户长时间未回应，请用一句简短口语自然承接，并把话头重新抛给客户");
        }
        List<BailianLlmClient.Message> messages = assembleMessages(silenceProbeText(silentSeconds, probeIndex),
                "无（本轮未召回到知识库内容，严禁编造价格与政策）",
                instruction, false, true);
        requestReply(messages, 0L);
    }

    /** 语义分类与阶段完成判定（temperature = 0）。 */
    private void classifyIntent(String userText, boolean silenceProbe, int silentSeconds, int probeIndex,
                                long expectedTurnSeq) {
        AgentStageEntity stage = currentStage();
        String stageName = stage == null || stage.stageName.isEmpty() ? "开场" : stage.stageName;
        String targetSlots = stage == null || stage.targetSlots.isEmpty() ? "无" : stage.targetSlots;
        String advanceCond = silenceProbe
                ? "静默探测中（advanceStage 必须为 false）"
                : (stage == null || stage.advanceCondition.isEmpty() ? "完成本阶段提问与确认" : stage.advanceCondition);
        String aiText = lastAiSentence == null || lastAiSentence.isEmpty()
                ? "无" : lastAiSentence.replace('\n', ' ');

        String prompt = PromptTemplates.render(
                PromptTemplates.load(appContext, PromptTemplates.INTENT_CLASSIFIER),
                PromptTemplates.vars(
                        "stage_name", stageName,
                        "target_slots", targetSlots,
                        "advance_condition", advanceCond,
                        "last_ai_text", aiText,
                        "enabled_intents_json", IntentRoutingHelper.buildEnabledIntentsJson(aiConfig, intents),
                        "user_text", userText));
        List<BailianLlmClient.Message> messages = new ArrayList<>();
        messages.add(BailianLlmClient.Message.system("你是电话外呼实时意图路由器，只输出合法 JSON。"));
        messages.add(BailianLlmClient.Message.user(prompt));

        engine.completeOnce(messages, 0.0f, 200, new BailianLlmClient.Callback() {
            @Override
            public void onToken(String delta) {
                // 非流式调用不使用增量
            }

            @Override
            public void onComplete(String fullText) {
                if (isTurnStale(expectedTurnSeq)) {
                    return;
                }
                IntentClassification classification = IntentRoutingHelper.parseClassification(fullText);
                mainHandler.removeCallbacks(gateOpenRunnable);
                int smallTalkTier = smallTalkTracker.onClassification(classification, silenceProbe);
                boolean consumeStageTurn = SmallTalkStateTracker.shouldConsumeStageTurn(classification);
                boolean modelAdvance = !silenceProbe && IntentRoutingHelper.shouldAdvanceStage(classification);
                synchronized (turnLock) {
                    if (expectedTurnSeq == turnSeq) {
                        if (!silenceProbe && !consumeStageTurn) {
                            turnsInStage = Math.max(0, turnsInStage - 1);
                            turnSuppressAdvance = true;
                        } else if (modelAdvance) {
                            turnAdvanceHint = true;
                        }
                    }
                }
                if (!IntentRoutingHelper.shouldIntercept(classification)) {
                    boolean mainlineDone;
                    synchronized (turnLock) {
                        mainlineDone = (expectedTurnSeq == turnSeq) && turnMainlineCompleted;
                    }
                    if (!silenceProbe && smallTalkTier >= 1 && !mainlineDone) {
                        engine.cancelAndFlushReply();
                        engine.setSpeechGate(true);
                        if (callback != null) {
                            callback.onIntentBanner(aiConfig.instruction("smallTalkBanner", "闲聊承接 · 正在拉回主线"));
                        }
                        smallTalkBridgeTurn(userText, smallTalkTier, expectedTurnSeq);
                        return;
                    }
                    engine.setSpeechGate(true);
                    if (silenceProbe) {
                        proactiveFollowUp(silentSeconds, probeIndex);
                    } else if (modelAdvance) {
                        advanceIfMainlineDone(expectedTurnSeq);
                    }
                    return;
                }
                boolean mainlineDone;
                synchronized (turnLock) {
                    mainlineDone = (expectedTurnSeq == turnSeq) && turnMainlineCompleted;
                }
                boolean isHangup = IntentRoutingHelper.isHangupAction(classification.actionType);
                if (mainlineDone && !isHangup) {
                    // 主线已完成播报，仅静默执行阶段跳转，不再打断或重播一次非挂断回复
                    engine.setSpeechGate(true);
                    AgentGlobalIntentEntity intent = IntentRoutingHelper.findIntent(intents, classification.intentId);
                    if (intent != null && AgentGlobalIntentEntity.ACTION_JUMP_STAGE.equals(intent.actionType)) {
                        jumpToStage(intent.targetStageId);
                    }
                    return;
                }
                // 命中拦截：丢弃已生成的主回复并清空残留播放缓冲，改用意图专属话术
                engine.cancelAndFlushReply();
                engine.setSpeechGate(true);
                if (ACTION_END_CALL.equals(classification.actionType)
                        || IntentRoutingHelper.isSystemIntentId(aiConfig, classification.intentId)) {
                    applyEndCall(userText, expectedTurnSeq);
                    return;
                }
                AgentGlobalIntentEntity intent = IntentRoutingHelper.findIntent(intents, classification.intentId);
                if (intent == null) {
                    if (isHangup) {
                        applyEndCall(userText, expectedTurnSeq);
                        return;
                    }
                    mainlineTurn(userText, null, expectedTurnSeq);
                    return;
                }
                applyIntent(intent, classification, userText, expectedTurnSeq);
            }

            @Override
            public void onError(Throwable error) {
                if (isTurnStale(expectedTurnSeq)) {
                    return;
                }
                Logger.w(TAG, "intent classify failed, keep mainline reply", error);
                mainHandler.removeCallbacks(gateOpenRunnable);
                engine.setSpeechGate(true);
                if (silenceProbe) {
                    proactiveFollowUp(silentSeconds, probeIndex);
                }
            }
        });
    }

    private boolean isTurnStale(long expectedTurnSeq) {
        if (stopped) {
            return true;
        }
        synchronized (turnLock) {
            return expectedTurnSeq != turnSeq;
        }
    }

    private void advanceIfMainlineDone(long turnId) {
        boolean ready;
        synchronized (turnLock) {
            ready = !stopped && turnId > 0L && turnId == turnSeq
                    && turnMainlineCompleted && !turnStageAdvanced;
        }
        if (ready) {
            maybeAdvanceStage(turnId);
        }
    }

    private void applyIntent(AgentGlobalIntentEntity intent, IntentClassification classification,
                             String userText, long turnId) {
        String banner = "全局意图拦截：" + intent.intentName;
        if (callback != null) {
            callback.onIntentBanner(banner);
        }
        Logger.i(TAG, "intent intercepted: " + intent.intentName + " action=" + intent.actionType);

        switch (intent.actionType) {
            case AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP:
                pendingHangupReason = "CALLBACK";
                pendingCallbackTimeText = classification == null ? null : classification.extractedCallbackTime;
                speakIntentReply(intent, userText, turnId);
                break;
            case AgentGlobalIntentEntity.ACTION_REJECT_HANGUP:
                pendingHangupReason = "REJECT";
                speakIntentReply(intent, userText, turnId);
                break;
            case ACTION_END_CALL:
                applyEndCall(userText, turnId);
                break;
            case AgentGlobalIntentEntity.ACTION_JUMP_STAGE:
                jumpToStage(intent.targetStageId);
                mainlineTurn(userText, intent.responsePrompt, turnId);
                break;
            case AgentGlobalIntentEntity.ACTION_RETURN_STAGE:
            default:
                synchronized (turnLock) {
                    turnSuppressAdvance = true;
                }
                mainlineTurn(userText, intent.responsePrompt, turnId);
                break;
        }
    }

    /** 模型判定应当结束通话：生成礼貌收尾话术，播报完毕后挂断。 */
    private void applyEndCall(String userText, long turnId) {
        if (callback != null) {
            callback.onIntentBanner("全局意图拦截：" + IntentRoutingHelper.systemIntentName(aiConfig, ACTION_END_CALL));
        }
        Logger.i(TAG, "model decided to end the call");
        pendingHangupReason = "MODEL_END";
        pendingCallbackTimeText = null;
        ragEngine.recall(userText, 3, kbDocIdsSnapshot(), lastAiSentenceSnapshot(), (chunks, ragBlock) -> {
            if (isTurnStale(turnId)) {
                return;
            }
            engine.setUngroundedFactGuard(false);
            List<BailianLlmClient.Message> messages = assembleMessages(userText, ragBlock,
                    aiConfig.instruction("endCall", "礼貌收尾并结束通话"), true, false);
            requestReply(messages, turnId);
        });
    }

    /** 意图触发的简短回复（安抚 / 礼貌收尾）。 */
    private void speakIntentReply(AgentGlobalIntentEntity intent, String userText, long turnId) {
        ragEngine.recall(userText, 3, kbDocIdsSnapshot(), lastAiSentenceSnapshot(), (chunks, ragBlock) -> {
            if (isTurnStale(turnId)) {
                return;
            }
            boolean noRagFactual = (chunks == null || chunks.isEmpty())
                    && ragEngine.isFactualPolicyQuestion(userText);
            engine.setUngroundedFactGuard(noRagFactual);
            List<BailianLlmClient.Message> messages = assembleMessages(userText, ragBlock,
                    intent.responsePrompt, true, false);
            requestReply(messages, turnId);
        });
    }

    /** 闲聊阶梯回拉回合：按连续偏离次数注入 1/2/3 阶自然承接与回拉主线指令。 */
    private void smallTalkBridgeTurn(String userText, int tier, long turnId) {
        String bridge = SmallTalkStateTracker.bridgeInstruction(aiConfig, tier);
        mainlineTurn(userText, bridge, turnId);
    }

    /** 主线阶段回合。 */
    private void mainlineTurn(String userText, String extraInstruction, long turnId) {
        ragEngine.recall(userText, 3, kbDocIdsSnapshot(), lastAiSentenceSnapshot(), (chunks, ragBlock) -> {
            if (isTurnStale(turnId)) {
                return;
            }
            boolean noRagFactual = (chunks == null || chunks.isEmpty())
                    && ragEngine.isFactualPolicyQuestion(userText);
            engine.setUngroundedFactGuard(noRagFactual);
            List<BailianLlmClient.Message> messages = assembleMessages(userText, ragBlock,
                    extraInstruction, false, false);
            requestReply(messages, turnId);
        });
    }

    private String lastAiSentenceSnapshot() {
        synchronized (turnLock) {
            return lastAiSentence;
        }
    }

    private List<Long> kbDocIdsSnapshot() {
        return new ArrayList<>(kbDocIds);
    }

    private void requestReply(List<BailianLlmClient.Message> messages, long turnId) {
        engine.requestReply(messages, new BailianDuplexVoiceEngine.ReplyCallback() {
            @Override
            public void onComplete(String fullText) {
                if (stopped || (turnId > 0L && isTurnStale(turnId))) {
                    return;
                }
                if (fullText != null && !fullText.trim().isEmpty()) {
                    String reply = fullText.trim();
                    synchronized (turnLock) {
                        lastAiSentence = reply;
                        history.add(BailianLlmClient.Message.assistant(reply));
                        trimHistoryLocked();
                    }
                }
                synchronized (turnLock) {
                    if (turnId > 0L && turnId == turnSeq) {
                        turnMainlineCompleted = true;
                    }
                }
                if (pendingHangupReason == null) {
                    maybeAdvanceStage(turnId);
                } else if (!engine.isSpeaking()) {
                    performHangupActions();
                }
            }

            @Override
            public void onError(Throwable error) {
                Logger.w(TAG, "reply failed", error);
                if (callback != null) {
                    callback.onError("AI 回复失败：" + messageOf(error));
                }
            }
        });
    }

    /** TTS 本轮播报结束。 */
    public void onAiRoundFinished() {
        if (stopped) {
            return;
        }
        if (pendingHangupReason != null) {
            performHangupActions();
        }
        if (callback != null) {
            callback.onIntentBanner("");
        }
    }

    private void performHangupActions() {
        String reason = pendingHangupReason;
        pendingHangupReason = null;
        if (reason == null) {
            return;
        }
        if ("MODEL_END".equals(reason)) {
            // 模型主动结束通话：不写回拨提醒、不改客户等级
            if (callback != null) {
                callback.onHangupAfterSpeech(reason);
            }
            return;
        }
        if ("CALLBACK".equals(reason)) {
            StageOutcomePersister.recordCallbackReminder(appContext, aiConfig,
                    customerId, customerName, phoneHolder, pendingCallbackTimeText, callback);
        } else if ("REJECT".equals(reason)) {
            StageOutcomePersister.markCustomerGrade(appContext, aiConfig, customerId, "D", callback);
        }
        if (callback != null) {
            callback.onHangupAfterSpeech(reason);
        }
    }

    private volatile String phoneHolder = "";

    /** 由会话层在发起通话时注入客户手机号（用于回拨提醒）。 */
    public void setCustomerPhone(String phone) {
        this.phoneHolder = phone == null ? "" : phone;
    }

    private void jumpToStage(long targetStageId) {
        if (stages.isEmpty()) {
            return;
        }
        int target = stages.size() - 1;
        for (int i = 0; i < stages.size(); i++) {
            if (stages.get(i).id == targetStageId) {
                target = i;
                break;
            }
        }
        synchronized (turnLock) {
            stageIndex = Math.max(0, Math.min(target, stages.size() - 1));
            turnsInStage = 0;
            turnStageAdvanced = true;
        }
        publishStage();
    }

    private void maybeAdvanceStage(long turnId) {
        boolean advanced = false;
        synchronized (turnLock) {
            if (stopped || stages.isEmpty() || stageIndex >= stages.size() - 1) {
                return;
            }
            if (turnId > 0L && turnId == turnSeq && (turnStageAdvanced || turnSuppressAdvance)) {
                return;
            }
            AgentStageEntity stage = currentStageLocked();
            if (stage == null) {
                return;
            }
            boolean slotsDone = SlotExtractor.allCollected(stage.targetSlots, collectedSlots);
            boolean modelAdvance = turnId > 0L && turnId == turnSeq && turnAdvanceHint && turnsInStage >= 1;
            if (modelAdvance || slotsDone || turnsInStage >= maxTurnsPerStage) {
                stageIndex++;
                turnsInStage = 0;
                if (turnId > 0L && turnId == turnSeq) {
                    turnStageAdvanced = true;
                }
                advanced = true;
            }
        }
        if (advanced) {
            publishStage();
        }
    }

    private void publishStage() {
        if (callback == null) {
            return;
        }
        final int idx;
        final int total;
        final String name;
        synchronized (turnLock) {
            idx = stageIndex;
            total = stages.size();
            AgentStageEntity stage = currentStageLocked();
            name = stage == null ? "" : stage.stageName;
        }
        callback.onStageChanged(idx, total, name);
    }

    private AgentStageEntity currentStage() {
        synchronized (turnLock) {
            return currentStageLocked();
        }
    }

    private AgentStageEntity currentStageLocked() {
        if (stages.isEmpty() || stageIndex < 0 || stageIndex >= stages.size()) {
            return null;
        }
        return stages.get(stageIndex);
    }

    private List<BailianLlmClient.Message> assembleMessages(String userText, String ragBlock,
                                                            String extraInstruction, boolean closing,
                                                            boolean appendUserMessage) {
        final AgentStageEntity stage;
        final int idxSnapshot;
        final int totalSnapshot;
        final String slotsText;
        final List<BailianLlmClient.Message> historySnapshot;
        synchronized (turnLock) {
            stage = currentStageLocked();
            idxSnapshot = stageIndex;
            totalSnapshot = stages.size();
            slotsText = SlotExtractor.format(collectedSlots);
            historySnapshot = new ArrayList<>(history);
        }
        return OrchestratorPromptBuilder.assemble(appContext, aiConfig, agent, customerName,
                stage, idxSnapshot, totalSnapshot, slotsText, historySnapshot,
                userText, ragBlock, extraInstruction, closing, appendUserMessage);
    }

    private void trimHistoryLocked() {
        while (history.size() > maxHistoryMessages) {
            history.remove(0);
        }
    }

    private void notifyError(String message) {
        if (callback != null) {
            callback.onError(message);
        }
    }

    private static String messageOf(Throwable error) {
        return error == null || error.getMessage() == null ? "未知错误" : error.getMessage();
    }

    public void stop() {
        stopped = true;
        pendingHangupReason = null;
        mainHandler.removeCallbacks(gateOpenRunnable);
        engine.setSpeechGate(true);
        smallTalkTracker.reset();
        synchronized (turnLock) {
            history.clear();
            collectedSlots.clear();
        }
        WhisperQueue.get().clear();
    }

    public int getStageIndex() {
        return stageIndex;
    }

    public int getStageTotal() {
        return stages.size();
    }

    public Map<String, String> getCollectedSlots() {
        synchronized (turnLock) {
            return new LinkedHashMap<>(collectedSlots);
        }
    }
}
