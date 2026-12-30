package com.huixin.outbound.service.ai;

import android.content.Context;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.service.ai.dto.IntentClassification;
import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 通话编排器：主线阶段分步提词 + 全局意图旁路路由 + 槽位提取 + 本地 RAG 注入。
 */
public class StageIntentOrchestrator {

    private static final String TAG = "StageOrchestrator";
    public static final String ACTION_END_CALL = "END_CALL";
    public static final String ACTION_HUMAN_HANDOFF = "HUMAN_HANDOFF";
    public static final String ACTION_WRONG_NUMBER = "WRONG_NUMBER";
    private static final long GATE_OPEN_TIMEOUT_MS = 1150L;
    private static final long HANGUP_FALLBACK_TIMEOUT_MS = 8000L;
    public static final int MAX_SILENCE_PROBES = 3;

    private final android.os.Handler mainHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final AiRuntimeConfig aiConfig;

    public interface Callback {
        void onStageChanged(int index, int total, String stageName);
        void onIntentBanner(String text);
        void onHangupAfterSpeech(String reason);
        void onMarkCustomerGrade(String grade);
        void onCallbackReminderCreated(long remindAtMs, String reason);
        default void onHumanHandoffRequested(String reason) {}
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
    private final CustomerCallProfile customerProfile = new CustomerCallProfile();
    private final AdaptiveConversationBrain conversationBrain = new AdaptiveConversationBrain();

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
    private boolean turnAutoClosingArmed;
    private boolean turnClassified;
    private boolean lastTurnInterrupted;
    private long activeRoundTurnId = -1L;
    private boolean activeRoundIsSilenceProbe;
    private boolean activeRoundHasUserHistory;
    private int activeRoundHistoryIdx = -1;
    private String preRoundLastAiSentence = "";
    private int activeRoundPreStageIndex;
    private int activeRoundPreTurnsInStage;
    private boolean activeRoundAutoAdvanced;
    private boolean activeRoundPostOpeningPreset;
    private boolean activeRoundRetentionPreset;
    private Map<String, String> activeRoundPreSlots;
    private CustomerCallProfile.ProfileSnapshot activeRoundPreProfile;
    private ConversationState.Snapshot activeRoundPreBrain;
    private String activeRoundBrainBlock = "";
    private String lastAiSentence = "";
    private String pendingHangupReason;
    private String pendingCallbackTimeText;
    private int consecutiveReplyErrors;
    private int recoveryLineIndex;
    private static final String[] RECOVERY_LINES = new String[]{
            "喂，刚那一下声音断了，您接着说。",
            "哎，信号刚飘了一下，您再说一遍？",
            "刚没听全，您刚说的啥来着？",
            "这边刚卡了半秒，麻烦您再讲下。"
    };
    private volatile boolean hangupCommitted;
    private volatile boolean prepared;
    private volatile boolean openingRequested;
    private volatile boolean stopped;
    private volatile String previousCallMemory = "";
    private volatile String activeTtsModel = "";
    private volatile TurnPlan lastRoundPlan = TurnPlan.empty();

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
        this.customerProfile.reset(this.customerName);
        this.gateOpenRunnable = () -> engine.setSpeechGate(true);
        this.hangupFallbackRunnable = this::performHangupActions;
        com.huixin.outbound.data.prefs.SecurePrefsManager prefs = com.huixin.outbound.data.prefs.SecurePrefsManager.get(appContext);
        this.maxHistoryMessages = Math.max(2, prefs.getDialogHistoryRounds() * 2);
        this.maxTurnsPerStage = Math.max(1, prefs.getMaxTurnsPerStage());
        this.activeTtsModel = prefs.getTtsModel();
    }

    /** 加载智能体、阶段与全局意图配置，异步预取客户过往记忆/CRM自定义变量并预热知识库到内存。 */
    public void prepare(Runnable onReady) {
        CallMemoryLoader.loadAsyncWithVars(appContext, agentId, customerId, phoneHolder, data -> {
            if (data == null) return;
            previousCallMemory = data.memoryBlock;
            synchronized (turnLock) {
                if (!data.customVars.isEmpty()) {
                    for (Map.Entry<String, String> entry : data.customVars.entrySet()) {
                        collectedSlots.putIfAbsent(entry.getKey(), entry.getValue());
                    }
                }
                AgentStageEntity stage = currentStageLocked();
                customerProfile.seedCustomVars(data.customVars, stage == null ? "" : stage.targetSlots, collectedSlots);
            }
        });
        AgentBundleLoader.load(appContext, agentId, new AgentBundleLoader.Callback() {
            @Override
            public void onLoaded(AgentEntity loadedAgent, List<Long> loadedKbIds,
                                 List<AgentStageEntity> loadedStages,
                                 List<AgentGlobalIntentEntity> loadedIntents) {
                agent = loadedAgent;
                engine.configureForAgent(appContext, loadedAgent);
                kbDocIds.clear();
                kbDocIds.addAll(loadedKbIds);
                ragEngine.prewarm(new ArrayList<>(kbDocIds));
                stages = loadedStages;
                intents = loadedIntents;
                prepared = true;
                publishStage();
                if (onReady != null) onReady.run();
                if (openingRequested && !stopped) { openingRequested = false; startWithOpening(); }
            }

            @Override public void onError(String message) { notifyError(message); }
        });
    }

    /** 播报开场白（若配置尚在加载则挂起，加载完自动播报）。 */
    public void startWithOpening() {
        if (stopped) return;
        if (!prepared || agent == null) { openingRequested = true; return; }
        openingRequested = false;
        String rawOpening = agent.openingText == null ? "" : agent.openingText.trim();
        if (rawOpening.isEmpty()) return;
        String opening = PromptTemplates.render(rawOpening, PromptTemplates.vars(
                "ai_persona_name", agent.shortName == null ? "" : agent.shortName.trim(),
                "customer_name", customerName == null ? "" : customerName.trim(),
                "scenario", agent.scenario == null ? "" : agent.scenario.trim()));
        if (opening.trim().isEmpty()) return;
        opening = opening.trim();
        synchronized (turnLock) {
            preRoundLastAiSentence = lastAiSentence;
            lastAiSentence = opening;
            history.add(BailianLlmClient.Message.assistant(opening));
            activeRoundHistoryIdx = history.size() - 1;
            activeRoundTurnId = 0L;
            activeRoundAutoAdvanced = false;
            lastTurnInterrupted = false;
            customerProfile.onOpeningSpoken();
            trimHistoryLocked();
        }
        TtsVoiceCatalog.VoiceProfile vp = TtsVoiceCatalog.resolveVoiceProfile(
                agent == null ? "" : agent.voiceId, activeTtsModel);
        NaturalSpeechController.ProsodyPlan openingPlan = NaturalSpeechController.planForOpening(vp);
        engine.setRoundProsody(openingPlan.rate, openingPlan.pitch, openingPlan.sceneCue);
        engine.speakFixed(opening);
    }

    /** 客户完整语句入口。 */
    public void onCustomerSentence(String text) {
        if (stopped || text == null || text.trim().isEmpty()) return;
        String userText = text.trim();
        final long turnId;
        final boolean postOpeningGreeting;
        final boolean proxyAnswererTurn;
        final boolean softDeclinePreset;
        synchronized (turnLock) {
            activeRoundPreSlots = new LinkedHashMap<>(collectedSlots);
            activeRoundPreProfile = customerProfile.captureSnapshot();
            activeRoundPreBrain = conversationBrain.captureSnapshot();
            history.add(BailianLlmClient.Message.user(userText));
            trimHistoryLocked();
            AgentStageEntity stage = currentStageLocked();
            String slotsSpec = stage == null ? "" : stage.targetSlots;
            if (!customerProfile.isProxyMode() && !CustomerCallProfile.looksLikeProxyAnswerer(userText)) {
                SlotExtractor.update(collectedSlots, slotsSpec, userText);
            }
            customerProfile.onCustomerSentence(userText, slotsSpec, collectedSlots);
            postOpeningGreeting = customerProfile.isPostOpeningGreetingOnly(userText);
            proxyAnswererTurn = customerProfile.isProxyMode() && !CustomerCallProfile.isHardRefusalOrGoodbye(userText);
            boolean isLast = !stages.isEmpty() && stageIndex >= stages.size() - 1;
            softDeclinePreset = !postOpeningGreeting
                    && !proxyAnswererTurn
                    && !conversationBrain.isCallerBusyMode()
                    && !conversationBrain.isVerificationBlocked()
                    && CustomerCallProfile.looksLikeMildDecline(userText)
                    && customerProfile.tryConsumeSoftDeclineRetention(userText, isLast, turnAutoClosingArmed);
            updateBrainTurnLocked(userText, turnAutoClosingArmed, softDeclinePreset);
            turnId = ++turnSeq;
            turnAdvanceHint = false;
            turnStageAdvanced = false;
            turnMainlineCompleted = false;
            turnSuppressAdvance = false;
            turnAutoClosingArmed = false;
            if (!hangupCommitted) {
                pendingHangupReason = null;
                pendingCallbackTimeText = null;
                mainHandler.removeCallbacks(hangupFallbackRunnable);
            }
            turnClassified = false;
            activeRoundTurnId = turnId;
            activeRoundIsSilenceProbe = false;
            activeRoundHasUserHistory = true;
            activeRoundHistoryIdx = -1;
            activeRoundAutoAdvanced = false;
            activeRoundPostOpeningPreset = postOpeningGreeting;
            activeRoundRetentionPreset = softDeclinePreset;
            activeRoundPreStageIndex = stageIndex;
            activeRoundPreTurnsInStage = turnsInStage;
            preRoundLastAiSentence = lastAiSentence;
            turnsInStage++;
        }

        if (engine.consumeRecentTimeoutBackchannel(userText)) {
            Logger.i(TAG, "timeout barge-in confirmed as pure backchannel: " + userText);
            synchronized (turnLock) {
                turnsInStage = activeRoundPreTurnsInStage;
                turnSuppressAdvance = true;
                turnClassified = true;
                lastTurnInterrupted = false;
            }
            engine.setSpeechGate(true);
            String resumeInstr = postOpeningGreeting ? customerProfile.buildPostOpeningInstruction()
                    : IntentRoutingHelper.fillerResumeInstruction(aiConfig);
            mainlineTurn(userText, resumeInstr, turnId, false);
            return;
        }
        if (!postOpeningGreeting && CustomerCallProfile.isPureMinimalFiller(userText)
                && !IntentRoutingHelper.endsWithQuestion(preRoundLastAiSentence)) {
            Logger.i(TAG, "fast-path minimal filler after statement: " + userText);
            synchronized (turnLock) {
                turnsInStage = activeRoundPreTurnsInStage;
                turnSuppressAdvance = true;
                turnClassified = true;
            }
            engine.setSpeechGate(true);
            mainlineTurn(userText, "对方只轻应了一声，不必硬推新卖点；极简接半句（可顺势轻确认或只给一个小点，20字内）就留白。",
                    turnId, false);
            return;
        }
        if (proxyAnswererTurn) {
            Logger.i(TAG, "proxy answerer detected, suppressing stage advance/wrong-number DNC");
            synchronized (turnLock) {
                turnsInStage = activeRoundPreTurnsInStage;
                turnSuppressAdvance = true;
                turnClassified = true;
            }
            notifyBanner("他人代接 · 说明来意或询问转告");
            engine.setSpeechGate(true);
            mainHandler.removeCallbacks(gateOpenRunnable);
            mainlineTurn(userText, aiConfig.instruction("proxyAnswerer",
                    "对方目前是同事/家人/前台等他人代接，客户本人不在。禁止误记代接人性别/姓氏，也不要直接当成错号拒绝，简短说明来意问何时方便联系本人或请转告即可。"),
                    turnId, false);
            return;
        }
        AgentGlobalIntentEntity localHit = IntentRoutingHelper.prefilter(userText, intents, aiConfig);
        boolean shortCallbackAfterQuestion = localHit != null
                && AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP.equals(localHit.actionType)
                && IntentRoutingHelper.endsWithQuestion(preRoundLastAiSentence)
                && !userText.contains("在开车") && !userText.contains("在开会") && !userText.contains("正忙");
        if (localHit != null && !shortCallbackAfterQuestion
                && (!IntentRoutingHelper.isHangupAction(localHit.actionType)
                || AdaptiveConversationBrain.isUnambiguousHardRefusal(userText, localHit))) {
            if (IntentRoutingHelper.isHangupAction(localHit.actionType)) {
                synchronized (turnLock) { if (turnId == turnSeq) turnClassified = true; }
            }
            engine.setSpeechGate(true);
            applyIntent(localHit, null, userText, turnId);
            return;
        }
        engine.setSpeechGate(true);
        mainHandler.removeCallbacks(gateOpenRunnable);
        String initExtra = postOpeningGreeting ? customerProfile.buildPostOpeningInstruction()
                : (softDeclinePreset ? customerProfile.buildSoftDeclineRetentionInstruction(agent) : null);
        // 单脑 Think-First 主流式链路：由看过完整历史、事实账本与知识库的主模型在 @plan{...} 中先思后说并统一裁决阶段/意图，
        // 避免旁路盲分类器抢先乱跳阶段或引发取消重生成的 2.6 秒沉默。
        mainlineTurn(userText, initExtra, turnId, softDeclinePreset);
    }

    /**
     * 检测到手机来电助手/电话秘书代接时，仅用一句简短陈述说明身份与来意（供机主看屏幕转写决定是否接起），
     * 不推进业务阶段、不向助手发问、不触发推销或软拒绝挽留。
     */
    public void onPhoneAssistantDetected(String assistantText) {
        if (stopped || assistantText == null || assistantText.trim().isEmpty()) {
            return;
        }
        String text = assistantText.trim();
        final long turnId;
        synchronized (turnLock) {
            history.add(BailianLlmClient.Message.user("（电话助手代接）" + text));
            trimHistoryLocked();
            turnId = ++turnSeq;
            turnAdvanceHint = false;
            turnStageAdvanced = false;
            turnMainlineCompleted = false;
            turnSuppressAdvance = true;
            turnAutoClosingArmed = false;
            turnClassified = true;
            activeRoundTurnId = turnId;
            activeRoundIsSilenceProbe = false;
            activeRoundHasUserHistory = true;
            activeRoundHistoryIdx = -1;
            activeRoundAutoAdvanced = false;
            activeRoundPostOpeningPreset = false;
            activeRoundRetentionPreset = false;
            preRoundLastAiSentence = lastAiSentence;
        }
        engine.setSpeechGate(true);
        mainHandler.removeCallbacks(gateOpenRunnable);
        String instruction = aiConfig.instruction("phoneAssistant",
                "对方目前是手机电话助手代接，机主正看着屏幕实时转写。请仅用一句简短陈述（22字以内）说清我是谁以及联系事由（方便机主决定是否接起），严禁发问、严禁追问称呼或继续推销。");
        notifyBanner("电话助手代接 · 说明来意等待机主");
        runRagReply(text, instruction, false, false, false, turnId);
    }

    private void scheduleGateOpen() {
        mainHandler.removeCallbacks(gateOpenRunnable);
        mainHandler.postDelayed(gateOpenRunnable, GATE_OPEN_TIMEOUT_MS);
    }

    private final Runnable gateOpenRunnable;
    private final Runnable hangupFallbackRunnable;

    private String updateBrainTurnLocked(String userText, boolean closing, boolean softDeclineRetention) {
        boolean isLast = !stages.isEmpty() && stageIndex >= stages.size() - 1;
        conversationBrain.onCustomerTurn(userText, customerProfile, currentStageLocked(),
                isLast, closing, softDeclineRetention);
        activeRoundBrainBlock = conversationBrain.formatPromptBlock();
        return activeRoundBrainBlock;
    }

    /** 客户静默按探测阶梯承接（1 确认在听 → 2 回拨台阶 → 3 收尾挂断）。 */
    public void onSilenceDetected(int silentSeconds, int probeIndex) {
        if (stopped || pendingHangupReason != null) return;
        final long baselineTurn;
        synchronized (turnLock) { baselineTurn = turnSeq; }
        engine.setSpeechGate(false);
        scheduleGateOpen();
        classifyIntent(IntentRoutingHelper.silenceProbeText(silentSeconds, probeIndex),
                true, silentSeconds, probeIndex, baselineTurn);
    }

    private void proactiveFollowUp(int silentSeconds, int probeIndex) {
        TurnMetrics.disarm();
        String instruction = IntentRoutingHelper.silenceInstruction(aiConfig, probeIndex);
        List<BailianLlmClient.Message> messages = assembleMessages(
                IntentRoutingHelper.silenceProbeText(silentSeconds, probeIndex),
                "无（本轮未召回到知识库内容，严禁编造价格与政策）", instruction, false, true);
        final long probeTurnId;
        synchronized (turnLock) {
            probeTurnId = ++turnSeq;
            activeRoundTurnId = probeTurnId;
            activeRoundIsSilenceProbe = true;
            activeRoundHasUserHistory = false;
            activeRoundHistoryIdx = -1;
            activeRoundAutoAdvanced = false;
            activeRoundPostOpeningPreset = false;
            activeRoundRetentionPreset = false;
            preRoundLastAiSentence = lastAiSentence;
        }
        if (probeIndex >= MAX_SILENCE_PROBES && pendingHangupReason == null) {
            pendingHangupReason = "MODEL_END";
            turnAutoClosingArmed = false;
            mainHandler.removeCallbacks(hangupFallbackRunnable);
            mainHandler.postDelayed(hangupFallbackRunnable, HANGUP_FALLBACK_TIMEOUT_MS);
        }
        requestReply("", messages, probeTurnId, true, probeIndex);
    }

    /** 语义分类与阶段完成判定（temperature = 0）。 */
    private void classifyIntent(String userText, boolean silenceProbe, int silentSeconds, int probeIndex,
                                long expectedTurnSeq) {
        List<BailianLlmClient.Message> messages = IntentRoutingHelper.buildClassifierMessages(
                appContext, aiConfig, currentStage(), lastAiSentenceSnapshot(), intents, userText, silenceProbe);
        engine.completeOnce(messages, 0.0f, 200, new BailianLlmClient.Callback() {
            @Override
            public void onToken(String delta) {}

            @Override
            public void onComplete(String fullText) {
                if (hangupCommitted || isTurnStale(expectedTurnSeq)) return;
                IntentClassification classification = IntentRoutingHelper.parseClassification(fullText);
                mainHandler.removeCallbacks(gateOpenRunnable);
                int smallTalkTier = smallTalkTracker.onClassification(classification, silenceProbe);
                boolean isFiller = !silenceProbe && IntentRoutingHelper.isFiller(classification);
                boolean consumeStageTurn = SmallTalkStateTracker.shouldConsumeStageTurn(classification);
                boolean modelAdvance = !silenceProbe && IntentRoutingHelper.shouldAdvanceStage(classification);
                final boolean mainlineDone;
                final boolean gatedUnplayed = engine.hasBufferedGatedSpeech();
                Logger.i(TAG, "classify type=" + (classification == null ? "null" : classification.utteranceType)
                        + " adv=" + modelAdvance + " match=" + (classification != null && classification.matched)
                        + " act=" + (classification == null ? "NONE" : classification.actionType) + " stg=" + stageIndex);
                synchronized (turnLock) {
                    if (expectedTurnSeq == turnSeq) {
                        turnClassified = true;
                        customerProfile.updateMoodSignal(
                                classification == null ? null : classification.sentiment, userText);
                        conversationBrain.onClassifierUpdated(classification, userText);
                        activeRoundBrainBlock = conversationBrain.formatPromptBlock();
                        if (!silenceProbe && !consumeStageTurn) {
                            turnsInStage = Math.max(0, turnsInStage - 1);
                            turnSuppressAdvance = true;
                            disarmAutoClosingLocked();
                        } else if (modelAdvance) {
                            turnAdvanceHint = true;
                        }
                    }
                    mainlineDone = (expectedTurnSeq == turnSeq) && turnMainlineCompleted;
                }
                if (!IntentRoutingHelper.shouldIntercept(classification)) {
                    if (!silenceProbe && (smallTalkTier >= 1 || isFiller) && (!mainlineDone || gatedUnplayed) && !turnAutoClosingArmed) {
                        if (isFiller && activeRoundPostOpeningPreset) {
                            engine.setSpeechGate(true);
                            return;
                        }
                        rollbackUnplayedMainline(expectedTurnSeq);
                        engine.cancelAndFlushReply();
                        engine.setSpeechGate(true);
                        if (smallTalkTier >= 1) {
                            notifyBanner(aiConfig.instruction("smallTalkBanner", "闲聊承接 · 正在拉回主线"));
                            mainlineTurn(userText, SmallTalkStateTracker.bridgeInstruction(aiConfig, smallTalkTier),
                                    expectedTurnSeq, false);
                        } else {
                            mainlineTurn(userText, IntentRoutingHelper.resumeAfterFillerInstruction(
                                    aiConfig, customerProfile, userText), expectedTurnSeq, false);
                        }
                        return;
                    }
                    engine.setSpeechGate(true);
                    if (silenceProbe) {
                        proactiveFollowUp(silentSeconds, probeIndex);
                    } else {
                        advanceIfMainlineDone(expectedTurnSeq);
                    }
                    return;
                }
                boolean isHangup = IntentRoutingHelper.isHangupAction(classification.actionType);
                boolean isEndCall = IntentRoutingHelper.isEndCallClassification(aiConfig, classification);
                boolean isHumanHandoff = IntentRoutingHelper.isHumanHandoffClassification(classification);
                boolean isWrongNumber = IntentRoutingHelper.isWrongNumberClassification(classification);
                boolean isRejectOrEnd = isEndCall
                        || AgentGlobalIntentEntity.ACTION_REJECT_HANGUP.equals(classification.actionType);
                if (!silenceProbe && !isHumanHandoff && !isWrongNumber
                        && isRejectOrEnd && tryHandleSoftDeclineRetention(expectedTurnSeq, userText)) {
                    return;
                }
                if (mainlineDone && !gatedUnplayed && !isHangup && !isHumanHandoff) {
                    // 主线已完成播报，仅静默执行阶段跳转，不再打断或重播一次非挂断回复
                    engine.setSpeechGate(true);
                    AgentGlobalIntentEntity intent = IntentRoutingHelper.findIntent(intents, classification.intentId);
                    if (intent != null && AgentGlobalIntentEntity.ACTION_JUMP_STAGE.equals(intent.actionType)) {
                        jumpToStage(intent.targetStageId);
                    } else if (intent != null && AgentGlobalIntentEntity.ACTION_RETURN_STAGE.equals(intent.actionType)) {
                        synchronized (turnLock) { disarmAutoClosingLocked(); }
                    }
                    return;
                }
                if (mainlineDone && "MODEL_END".equals(pendingHangupReason) && isEndCall) {
                    engine.setSpeechGate(true);
                    triggerOrScheduleHangup();
                    return;
                }
                rollbackUnplayedMainline(expectedTurnSeq);
                engine.cancelAndFlushReply();
                engine.setSpeechGate(true);
                if (isHumanHandoff) { applyHumanHandoff(userText, expectedTurnSeq); return; }
                if (isWrongNumber) { applyWrongNumber(userText, expectedTurnSeq); return; }
                if (isEndCall) { applyEndCall(userText, expectedTurnSeq); return; }
                AgentGlobalIntentEntity intent = IntentRoutingHelper.findIntent(intents, classification.intentId);
                if (intent == null) {
                    if (isHangup) applyEndCall(userText, expectedTurnSeq);
                    else mainlineTurn(userText, null, expectedTurnSeq, false);
                    return;
                }
                applyIntent(intent, classification, userText, expectedTurnSeq);
            }

            @Override
            public void onError(Throwable error) {
                if (hangupCommitted || isTurnStale(expectedTurnSeq)) return;
                Logger.w(TAG, "intent classify failed, keep mainline reply", error);
                mainHandler.removeCallbacks(gateOpenRunnable);
                engine.setSpeechGate(true);
                synchronized (turnLock) { if (expectedTurnSeq == turnSeq) turnClassified = true; }
                if (silenceProbe) proactiveFollowUp(silentSeconds, probeIndex);
                else advanceIfMainlineDone(expectedTurnSeq);
            }
        });
    }

    private boolean isTurnStale(long expectedTurnSeq) {
        synchronized (turnLock) { return stopped || expectedTurnSeq != turnSeq; }
    }

    private void advanceIfMainlineDone(long turnId) {
        boolean ready;
        synchronized (turnLock) {
            ready = !stopped && turnId > 0L && turnId == turnSeq && turnMainlineCompleted && !turnStageAdvanced;
        }
        if (ready) maybeAdvanceStage(turnId);
    }

    private void rollbackUnplayedMainline(long expectedTurnSeq) {
        synchronized (turnLock) {
            if (expectedTurnSeq != turnSeq || !turnMainlineCompleted) return;
            turnMainlineCompleted = false;
            disarmAutoClosingLocked();
            lastAiSentence = BargeInSpeechTracker.removeHistoryEntry(
                    history, activeRoundHistoryIdx, preRoundLastAiSentence);
            activeRoundHistoryIdx = -1;
        }
    }

    private void applyIntent(AgentGlobalIntentEntity intent, IntentClassification classification,
                             String userText, long turnId) {
        notifyBanner("全局意图拦截：" + intent.intentName);
        Logger.i(TAG, "intent intercepted: " + intent.intentName + " action=" + intent.actionType);

        switch (intent.actionType) {
            case AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP:
                pendingHangupReason = "CALLBACK";
                turnAutoClosingArmed = false;
                pendingCallbackTimeText = classification == null ? null : classification.extractedCallbackTime;
                runRagReply(userText, intent.responsePrompt, true, true, false, turnId);
                break;
            case AgentGlobalIntentEntity.ACTION_REJECT_HANGUP:
                pendingHangupReason = "REJECT";
                turnAutoClosingArmed = false;
                runRagReply(userText, intent.responsePrompt, true, true, false, turnId);
                break;
            case ACTION_HUMAN_HANDOFF:
                applyHumanHandoff(userText, turnId);
                break;
            case ACTION_WRONG_NUMBER:
                applyWrongNumber(userText, turnId);
                break;
            case ACTION_END_CALL:
                applyEndCall(userText, turnId);
                break;
            case AgentGlobalIntentEntity.ACTION_JUMP_STAGE:
                jumpToStage(intent.targetStageId);
                runRagReply(userText, intent.responsePrompt, false, true, false, turnId);
                break;
            case AgentGlobalIntentEntity.ACTION_RETURN_STAGE:
            default:
                synchronized (turnLock) {
                    turnSuppressAdvance = true;
                    disarmAutoClosingLocked();
                }
                runRagReply(userText, intent.responsePrompt, false, true, false, turnId);
                break;
        }
    }

    /** 客户要求转人工：如实告知正在呼叫专员接听，并立即震动与高亮通知操作员点击人工接管，不挂断也不假装已接通。 */
    private void applyHumanHandoff(String userText, long turnId) {
        synchronized (turnLock) {
            turnSuppressAdvance = true;
            disarmAutoClosingLocked();
        }
        notifyBanner("客户要求转人工 · 请点击「人工接管」");
        Logger.i(TAG, "human handoff requested");
        if (callback != null) {
            callback.onHumanHandoffRequested(userText);
        }
        runRagReply(userText, aiConfig.instruction("humanHandoff",
                "如实说明正在呼叫人工专员接听，请对方稍等几秒不要挂机，绝不假装已经转接成功、也不继续推销。"),
                false, false, false, turnId);
    }

    /** 客户反馈打错号码/非本人：核实致歉并一句道别挂断，同时标记为错号而非继续推销。 */
    private void applyWrongNumber(String userText, long turnId) {
        notifyBanner("全局意图拦截：打错号码");
        Logger.i(TAG, "wrong number detected, apologizing and ending call");
        pendingHangupReason = "WRONG_NUMBER";
        turnAutoClosingArmed = false;
        pendingCallbackTimeText = null;
        runRagReply(userText, aiConfig.instruction("wrongNumber",
                "确认打错或非本人后立刻简短致歉，说明会核实修改号码后一句道别挂断，绝不继续推销。"),
                true, false, false, turnId);
    }

    /** 模型判定应当结束通话：生成礼貌收尾话术，播报完毕后挂断。 */
    private void applyEndCall(String userText, long turnId) {
        notifyBanner("全局意图拦截：" + IntentRoutingHelper.systemIntentName(aiConfig, ACTION_END_CALL));
        Logger.i(TAG, "model decided to end the call");
        pendingHangupReason = "MODEL_END";
        turnAutoClosingArmed = false;
        pendingCallbackTimeText = null;
        runRagReply(userText, aiConfig.instruction("endCall", "礼貌收尾并结束通话"), true, false, false, turnId);
    }

    private boolean tryHandleSoftDeclineRetention(long expectedTurnSeq, String userText) {
        final boolean alreadyPreset;
        synchronized (turnLock) {
            boolean isLast = !stages.isEmpty() && stageIndex >= stages.size() - 1;
            boolean prevAiWasClosing = IntentRoutingHelper.isClosingFarewell(preRoundLastAiSentence, isLast);
            if (!customerProfile.tryConsumeSoftDeclineRetention(userText, isLast, prevAiWasClosing)) {
                return false;
            }
            if (expectedTurnSeq == turnSeq) {
                turnSuppressAdvance = true;
                disarmAutoClosingLocked();
            }
            alreadyPreset = activeRoundRetentionPreset;
        }
        notifyBanner("异议留资 · 先亮权益再确认");
        engine.setSpeechGate(true);
        if (alreadyPreset) {
            return true;
        }
        rollbackUnplayedMainline(expectedTurnSeq);
        engine.cancelAndFlushReply();
        runRagReply(userText, customerProfile.buildSoftDeclineRetentionInstruction(agent),
                false, true, true, expectedTurnSeq);
        return true;
    }

    private void mainlineTurn(String userText, String extraInstruction, long turnId, boolean retentionPitch) {
        runRagReply(userText, extraInstruction, false, true, retentionPitch, turnId);
    }

    private void runRagReply(String userText, String extraInstruction, boolean closing,
                             boolean guardFacts, boolean retentionPitch, long turnId) {
        final AgentStageEntity curStage;
        final AgentStageEntity nextStage;
        synchronized (turnLock) {
            curStage = currentStageLocked();
            nextStage = (stageIndex + 1 < stages.size()) ? stages.get(stageIndex + 1) : null;
        }
        String ragQuery = closing
                ? userText
                : CustomerCallProfile.buildRagQuery(userText, curStage, nextStage, retentionPitch);
        final String lastAi = lastAiSentenceSnapshot();
        ragEngine.recall(ragQuery, 3, new ArrayList<>(kbDocIds), lastAi, (chunks, ragBlock) -> {
            if (isTurnStale(turnId)) return;
            boolean factual = ragEngine.isFactualPolicyQuestion(userText);
            boolean directMatched = ragEngine.hasDirectMatchForUserQuestion(userText, lastAi, chunks);
            boolean noRagFactual = guardFacts && factual && !directMatched;
            String effectiveRagBlock = noRagFactual
                    ? LocalRagEngine.formatForPrompt(chunks, true, false)
                    : ragBlock;
            if (factual) {
                synchronized (turnLock) {
                    conversationBrain.noteFactualRecallOutcome(userText, directMatched);
                    activeRoundBrainBlock = conversationBrain.formatPromptBlock();
                }
            }
            engine.setUngroundedFactGuard(noRagFactual);
            requestReply(userText, assembleMessages(userText, effectiveRagBlock, extraInstruction, closing, false), turnId);
        });
    }

    private String lastAiSentenceSnapshot() {
        synchronized (turnLock) {
            return lastAiSentence;
        }
    }

    private void requestReply(List<BailianLlmClient.Message> messages, long turnId) {
        requestReply("", messages, turnId, false, 0);
    }

    private void requestReply(String userText, List<BailianLlmClient.Message> messages, long turnId) {
        requestReply(userText, messages, turnId, false, 0);
    }

    private void requestReply(String userText, List<BailianLlmClient.Message> messages, long turnId,
                              boolean silenceProbe, int silenceProbeIdx) {
        AgentStageEntity stg = currentStage();
        String stgName = stg == null ? "" : stg.stageName;
        String voiceId = agent == null ? "" : agent.voiceId;
        TtsVoiceCatalog.VoiceProfile vp = TtsVoiceCatalog.resolveVoiceProfile(voiceId, activeTtsModel);
        NaturalSpeechController.ProsodyPlan prosodyPlan = NaturalSpeechController.planForTurn(
                pendingHangupReason, stgName, customerProfile, conversationBrain, vp, (int) turnId);
        engine.setRoundProsody(prosodyPlan.rate, prosodyPlan.pitch, prosodyPlan.sceneCue);
        int tokenCap = pendingHangupReason != null ? 55 : 0;
        final boolean[] planEndRequested = new boolean[]{false};
        final TurnPlan[] roundPlanHolder = new TurnPlan[]{TurnPlan.empty()};
        engine.requestReply(messages, tokenCap, true, new BailianDuplexVoiceEngine.ReplyCallback() {
            @Override
            public void onPlan(TurnPlan plan) {
                if (stopped || (turnId > 0L && isTurnStale(turnId)) || plan == null) {
                    return;
                }
                roundPlanHolder[0] = plan;
                handleTurnPlan(plan, userText, turnId, planEndRequested);
            }

            @Override
            public void onComplete(String fullText) {
                if (stopped || (turnId > 0L && isTurnStale(turnId))) {
                    return;
                }
                consecutiveReplyErrors = 0;
                String reply = TurnPlan.stripHeader(fullText == null ? "" : fullText.trim());
                boolean usedEmptyFallback = false;
                if (reply.isEmpty()) {
                    usedEmptyFallback = true;
                    reply = pendingHangupReason != null
                            ? "行，那先不打扰您忙啦，再见！"
                            : "哎，您刚才那句我这边稍微卡顿了一下，方便再确认一句吗？";
                    Logger.w(TAG, "llm returned empty reply, speaking safe fallback");
                    engine.speakFixed(reply);
                }
                boolean endsWithQ = IntentRoutingHelper.endsWithQuestion(reply);
                boolean allowPlanEnd = !silenceProbe || silenceProbeIdx >= MAX_SILENCE_PROBES;
                if (allowPlanEnd && planEndRequested[0] && pendingHangupReason == null && !endsWithQ) {
                    pendingHangupReason = "MODEL_END";
                } else if (endsWithQ && !turnAutoClosingArmed
                        && ("MODEL_END".equals(pendingHangupReason) || "CALLBACK".equals(pendingHangupReason))) {
                    Logger.i(TAG, "withhold hangup because reply ended with question: " + reply);
                    pendingHangupReason = null;
                }
                boolean farewellClosing;
                boolean canEvaluateStageNow;
                synchronized (turnLock) {
                    preRoundLastAiSentence = lastAiSentence;
                    lastAiSentence = reply;
                    lastRoundPlan = roundPlanHolder[0];
                    history.add(BailianLlmClient.Message.assistant(reply));
                    activeRoundHistoryIdx = history.size() - 1;
                    customerProfile.onAiSentenceCompleted(reply);
                    conversationBrain.onAiTurnCompleted(reply, !usedEmptyFallback);
                    trimHistoryLocked();
                    activeRoundTurnId = turnId;
                    activeRoundAutoAdvanced = false;
                    lastTurnInterrupted = false;
                    if (usedEmptyFallback) {
                        turnsInStage = Math.max(0, activeRoundPreTurnsInStage);
                    }
                    if (turnId > 0L && turnId == turnSeq) {
                        turnMainlineCompleted = true;
                        turnClassified = true;
                    }
                    boolean isLastStage = !stages.isEmpty() && stageIndex >= stages.size() - 1;
                    farewellClosing = !silenceProbe && !usedEmptyFallback && turnId > 0L
                            && IntentRoutingHelper.isClosingFarewell(reply, isLastStage);
                    canEvaluateStageNow = !silenceProbe && !usedEmptyFallback
                            && (turnId <= 0L || turnClassified || !isLastStage);
                }
                if (pendingHangupReason == null) {
                    if (farewellClosing) armAutoClosingHangup();
                    else if (canEvaluateStageNow) maybeAdvanceStage(turnId);
                } else {
                    triggerOrScheduleHangup();
                }
            }

            @Override
            public void onError(Throwable error) {
                Logger.w(TAG, "reply failed", error);
                consecutiveReplyErrors++;
                if (pendingHangupReason != null) {
                    performHangupActions();
                } else if (consecutiveReplyErrors >= 2 && !stopped) {
                    Logger.w(TAG, "consecutive reply errors reached threshold, ending call gracefully");
                    pendingHangupReason = "MODEL_END";
                    performHangupActions();
                } else if (!stopped) {
                    String recoveryLine = RECOVERY_LINES[(recoveryLineIndex++ & 0x7fffffff) % RECOVERY_LINES.length];
                    Logger.w(TAG, "first reply error, speaking recovery line to prevent dead air");
                    engine.speakFixed(recoveryLine);
                    synchronized (turnLock) {
                        lastAiSentence = recoveryLine;
                        history.add(BailianLlmClient.Message.assistant(recoveryLine));
                        trimHistoryLocked();
                    }
                }
                if (callback != null) callback.onError("AI 回复失败：" + messageOf(error));
            }
        });
    }

    /** TTS 本轮播报结束。 */
    public void onAiRoundFinished() {
        if (stopped) return;
        if (pendingHangupReason != null) performHangupActions();
        notifyBanner("");
    }

    /** 客户在 AI 播报期间插话：把实际已说出口前缀与未说完部分写回历史，并在播报未充分展开时回滚阶段与轮次。 */
    public void onBargeIn(BargeInSpeechTracker.InterruptedSpeech speech) {
        if (stopped) return;
        boolean publishRollback;
        synchronized (turnLock) {
            lastAiSentence = BargeInSpeechTracker.applyBargeInToHistory(
                    history, activeRoundHistoryIdx, preRoundLastAiSentence, speech);
            conversationBrain.onBargeIn(speech);
            if (speech != null && speech.anythingSpoken && speech.spokenPrefix != null
                    && !speech.spokenPrefix.trim().isEmpty()) {
                conversationBrain.onAiTurnCompleted(speech.spokenPrefix, false);
            }
            trimHistoryLocked();
            boolean actuallySpoken = speech != null && speech.anythingSpoken;
            boolean interruptedEarly = !actuallySpoken || speech.spokenRatio < 0.75d;
            publishRollback = rollbackActiveRoundLocked(interruptedEarly, actuallySpoken);
        }
        engine.setSpeechGate(true);
        if (publishRollback) publishStage();
        notifyBanner("");
    }

    /** AI 尚在思考/合成未出声时客户继续说话：静默回退该未出声轮次，让语音引擎合并后续话语再响应。 */
    public void onThinkingYield() {
        if (stopped) return;
        boolean publishRollback;
        synchronized (turnLock) {
            if (activeRoundTurnId <= 0L) return;
            turnMainlineCompleted = false;
            lastAiSentence = BargeInSpeechTracker.removeHistoryEntry(
                    history, activeRoundHistoryIdx, preRoundLastAiSentence);
            if (activeRoundHasUserHistory && !activeRoundIsSilenceProbe
                    && !history.isEmpty() && "user".equals(history.get(history.size() - 1).role)) {
                history.remove(history.size() - 1);
            }
            if (activeRoundPreSlots != null) { collectedSlots.clear(); collectedSlots.putAll(activeRoundPreSlots); activeRoundPreSlots = null; }
            if (activeRoundPreProfile != null) { customerProfile.restoreSnapshot(activeRoundPreProfile); activeRoundPreProfile = null; }
            if (activeRoundPreBrain != null) {
                conversationBrain.onThinkingYield(activeRoundPreBrain);
                activeRoundPreBrain = null;
                activeRoundBrainBlock = conversationBrain.formatPromptBlock();
            }
            publishRollback = rollbackActiveRoundLocked(true, false);
        }
        engine.setSpeechGate(true);
        if (publishRollback) publishStage();
    }

    private boolean rollbackActiveRoundLocked(boolean rollbackStageIfAutoAdvanced, boolean interrupted) {
        turnSeq++;
        mainHandler.removeCallbacks(gateOpenRunnable);
        boolean publishRollback = false;
        if (activeRoundTurnId > 0L) {
            turnsInStage = Math.max(0, activeRoundPreTurnsInStage);
            if (activeRoundAutoAdvanced && rollbackStageIfAutoAdvanced && stageIndex != activeRoundPreStageIndex) {
                stageIndex = activeRoundPreStageIndex;
                publishRollback = true;
            }
        }
        pendingHangupReason = null;
        turnAutoClosingArmed = false;
        hangupCommitted = false;
        mainHandler.removeCallbacks(hangupFallbackRunnable);
        clearRoundPointersLocked(interrupted);
        return publishRollback;
    }

    private void clearRoundPointersLocked(boolean interrupted) {
        activeRoundTurnId = -1L;
        activeRoundIsSilenceProbe = false;
        activeRoundHasUserHistory = false;
        activeRoundHistoryIdx = -1;
        activeRoundAutoAdvanced = false;
        lastTurnInterrupted = interrupted;
    }

    private void notifyBanner(String text) { if (callback != null) callback.onIntentBanner(text); }
    private void notifyError(String message) { if (callback != null) callback.onError(message); }
    private static String messageOf(Throwable error) { return error == null || error.getMessage() == null ? "未知错误" : error.getMessage(); }
    public void setCustomerPhone(String phone) { this.phoneHolder = phone == null ? "" : phone; }
    private volatile String phoneHolder = "";

    private void armAutoClosingHangup() {
        if (stopped || hangupCommitted || pendingHangupReason != null) return;
        Logger.i(TAG, "arm auto closing hangup stage=" + stageIndex);
        pendingHangupReason = "MODEL_END";
        turnAutoClosingArmed = true;
        triggerOrScheduleHangup();
    }

    private void disarmAutoClosingLocked() {
        if (turnAutoClosingArmed) {
            pendingHangupReason = null;
            turnAutoClosingArmed = false;
            mainHandler.removeCallbacks(hangupFallbackRunnable);
        }
    }

    private void triggerOrScheduleHangup() {
        if (stopped || pendingHangupReason == null) return;
        if (!engine.isSynthesisPending()) {
            performHangupActions();
        } else {
            mainHandler.removeCallbacks(hangupFallbackRunnable);
            mainHandler.postDelayed(hangupFallbackRunnable, HANGUP_FALLBACK_TIMEOUT_MS);
        }
    }

    private void performHangupActions() {
        mainHandler.removeCallbacks(hangupFallbackRunnable);
        String reason = pendingHangupReason;
        pendingHangupReason = null;
        turnAutoClosingArmed = false;
        if (reason != null) {
            hangupCommitted = true;
            Logger.i(TAG, "perform hangup actions reason=" + reason);
            StageOutcomePersister.dispatchHangupOutcome(appContext, aiConfig, reason,
                    customerId, customerName, phoneHolder, pendingCallbackTimeText, callback);
        }
    }

    private void jumpToStage(long targetStageId) {
        if (stages.isEmpty()) return;
        int target = IntentRoutingHelper.findStageIndex(stages, targetStageId);
        synchronized (turnLock) {
            stageIndex = Math.max(0, Math.min(target, stages.size() - 1));
            turnsInStage = 0;
            turnStageAdvanced = true;
            activeRoundAutoAdvanced = stageIndex != activeRoundPreStageIndex;
        }
        publishStage();
    }

    private void handleTurnPlan(TurnPlan plan, String userText, long turnId, boolean[] planEndRequested) {
        Logger.i(TAG, "TurnPlan turn=" + turnId + " stg=" + stageIndex + " " + plan.toLogString());
        AgentGlobalIntentEntity matchedIntent = (!plan.intent.isEmpty() && !"无".equals(plan.intent))
                ? IntentRoutingHelper.findIntent(intents, plan.intent) : null;
        boolean handoff = "HANDOFF".equals(plan.act)
                || (matchedIntent != null && ACTION_HUMAN_HANDOFF.equals(matchedIntent.actionType));
        if (handoff) {
            synchronized (turnLock) {
                if (turnId == turnSeq) {
                    turnSuppressAdvance = true;
                    turnClassified = true;
                    disarmAutoClosingLocked();
                }
            }
            notifyBanner("客户要求转人工 · 请点击「人工接管」");
            if (callback != null) {
                callback.onHumanHandoffRequested(userText);
            }
            return;
        }
        boolean wrongNumber = "WRONG_NUM".equals(plan.act)
                || (matchedIntent != null && ACTION_WRONG_NUMBER.equals(matchedIntent.actionType));
        boolean callbackAct = "CALLBACK".equals(plan.act)
                || (matchedIntent != null && AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP.equals(matchedIntent.actionType));
        boolean rejectAct = "REJECT".equals(plan.act)
                || (matchedIntent != null && AgentGlobalIntentEntity.ACTION_REJECT_HANGUP.equals(matchedIntent.actionType));

        if (pendingHangupReason == null) {
            if (wrongNumber && (plan.end || matchedIntent != null)) {
                pendingHangupReason = "WRONG_NUMBER";
                turnAutoClosingArmed = false;
                pendingCallbackTimeText = null;
                notifyBanner("全局意图拦截：打错号码");
            } else if (callbackAct && plan.end) {
                pendingHangupReason = "CALLBACK";
                turnAutoClosingArmed = false;
                pendingCallbackTimeText = plan.cbTime.isEmpty() ? null : plan.cbTime;
                notifyBanner("预约回拨后挂断");
            } else if (rejectAct && plan.end) {
                pendingHangupReason = "REJECT";
                turnAutoClosingArmed = false;
                notifyBanner("客户明确拒绝 · 收尾挂断");
            } else if (plan.end || "END".equals(plan.act)) {
                planEndRequested[0] = true;
            }
        }
        if (matchedIntent != null && !IntentRoutingHelper.isHangupAction(matchedIntent.actionType)) {
            notifyBanner("意图路由：" + matchedIntent.intentName);
            if (AgentGlobalIntentEntity.ACTION_JUMP_STAGE.equals(matchedIntent.actionType)) {
                jumpToStage(matchedIntent.targetStageId);
            } else if (AgentGlobalIntentEntity.ACTION_RETURN_STAGE.equals(matchedIntent.actionType)) {
                synchronized (turnLock) {
                    if (turnId == turnSeq) {
                        turnSuppressAdvance = true;
                        disarmAutoClosingLocked();
                    }
                }
            }
        }
        synchronized (turnLock) {
            if (turnId > 0L && turnId == turnSeq) {
                turnClassified = true;
                customerProfile.updateMoodSignal(plan.sentiment, userText);
                conversationBrain.onPlanUpdated(plan, userText);
                activeRoundBrainBlock = conversationBrain.formatPromptBlock();
                boolean blocked = plan.isFillerOrSmallTalk()
                        || plan.blocksStageAdvance()
                        || conversationBrain.hasUnresolvedQuestions();
                if (blocked) {
                    turnsInStage = activeRoundPreTurnsInStage;
                    turnSuppressAdvance = true;
                    disarmAutoClosingLocked();
                } else if (plan.adv) {
                    turnAdvanceHint = true;
                }
            }
        }
    }

    private void maybeAdvanceStage(long turnId) {
        IntentRoutingHelper.StageTransitionAction action;
        synchronized (turnLock) {
            AgentStageEntity stage = currentStageLocked();
            if (stopped || stages.isEmpty() || stage == null
                    || (turnId > 0L && turnId == turnSeq && (turnStageAdvanced || turnSuppressAdvance))) {
                return;
            }
            TurnPlan roundPlan = lastRoundPlan;
            if (conversationBrain.hasUnresolvedQuestions()
                    || (roundPlan != null && roundPlan.parsed && roundPlan.blocksStageAdvance())) {
                return;
            }
            boolean isLastStage = stageIndex >= stages.size() - 1;
            boolean slotsDone = SlotExtractor.allCollected(stage.targetSlots, collectedSlots);
            boolean modelAdvance = turnId > 0L && turnId == turnSeq && turnAdvanceHint && turnsInStage >= 1;
            action = IntentRoutingHelper.evaluateStageTransition(isLastStage, stage.targetSlots,
                    slotsDone, modelAdvance, turnsInStage, maxTurnsPerStage, lastAiSentence);
            if (action == IntentRoutingHelper.StageTransitionAction.ADVANCE_NEXT) {
                stageIndex++;
                turnsInStage = 0;
                activeRoundAutoAdvanced = true;
            }
            if (action != IntentRoutingHelper.StageTransitionAction.STAY && turnId > 0L && turnId == turnSeq) {
                turnStageAdvanced = true;
            }
        }
        if (action == IntentRoutingHelper.StageTransitionAction.CLOSE_CALL) {
            armAutoClosingHangup();
        } else if (action == IntentRoutingHelper.StageTransitionAction.ADVANCE_NEXT) {
            Logger.i(TAG, "stage advance -> " + (stageIndex + 1));
            publishStage();
        }
    }

    private void publishStage() {
        if (callback == null) return;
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

    private AgentStageEntity currentStage() { synchronized (turnLock) { return currentStageLocked(); } }
    private AgentStageEntity currentStageLocked() { return stages.isEmpty() || stageIndex < 0 || stageIndex >= stages.size() ? null : stages.get(stageIndex); }

    private List<BailianLlmClient.Message> assembleMessages(String userText, String ragBlock,
                                                            String extraInstruction, boolean closing,
                                                            boolean appendUserMessage) {
        synchronized (turnLock) {
            if (closing) updateBrainTurnLocked(userText, true, false);
            return OrchestratorPromptBuilder.assemble(appContext, aiConfig, agent, customerName,
                    new ArrayList<>(stages), currentStageLocked(), stageIndex, stages.size(),
                    SlotExtractor.format(collectedSlots), new ArrayList<>(history),
                    userText, ragBlock, extraInstruction, closing, appendUserMessage,
                    lastTurnInterrupted, customerProfile, previousCallMemory, activeTtsModel,
                    activeRoundBrainBlock, new ArrayList<>(intents), true, conversationBrain);
        }
    }

    private void trimHistoryLocked() {
        while (history.size() > maxHistoryMessages) {
            history.remove(0);
            if (activeRoundHistoryIdx >= 0) activeRoundHistoryIdx--;
        }
    }

    /** 返回挂断后需回写进客户 CRM 跟进记录的待核实待办（无则返回空串）。 */
    public String buildPendingTodoNote() {
        if (!conversationBrain.isVerificationBlocked()) {
            return "";
        }
        List<String> commits = conversationBrain.getCommittedActionsSnapshot();
        if (!commits.isEmpty()) {
            return "待跟进核实：" + String.join("；", commits);
        }
        List<String> gaps = conversationBrain.getActiveGapsSnapshot();
        if (!gaps.isEmpty()) {
            return "待补齐资料后跟进：" + String.join("；", gaps);
        }
        return "";
    }

    /** 客户抢先挂断导致未等到 AI 播完时，补充落地尚未提交的拒绝/错号/明确回拨结果（不触发二次挂断）。 */
    public void flushPendingHangupOnEarlyDisconnect() {
        mainHandler.removeCallbacks(hangupFallbackRunnable);
        if (hangupCommitted) {
            return;
        }
        String reason = pendingHangupReason;
        pendingHangupReason = null;
        turnAutoClosingArmed = false;
        if (reason != null && ("REJECT".equals(reason) || "WRONG_NUMBER".equals(reason)
                || ("CALLBACK".equals(reason) && CallbackTimeParser.hasExplicitTime(pendingCallbackTimeText)))) {
            hangupCommitted = true;
            Logger.i(TAG, "flush pending hangup outcome on early disconnect reason=" + reason);
            StageOutcomePersister.dispatchHangupOutcome(appContext, aiConfig, reason,
                    customerId, customerName, phoneHolder, pendingCallbackTimeText, null);
        }
    }

    public void stop() {
        stopped = true;
        hangupCommitted = false;
        pendingHangupReason = null;
        turnAutoClosingArmed = false;
        mainHandler.removeCallbacks(gateOpenRunnable);
        mainHandler.removeCallbacks(hangupFallbackRunnable);
        engine.setSpeechGate(true);
        ragEngine.clearCache();
        smallTalkTracker.reset();
        customerProfile.reset(customerName);
        conversationBrain.reset();
        synchronized (turnLock) {
            history.clear();
            collectedSlots.clear();
            activeRoundPreBrain = null;
            activeRoundBrainBlock = "";
            lastRoundPlan = TurnPlan.empty();
            clearRoundPointersLocked(false);
        }
        WhisperQueue.get().clear();
    }

    public int getStageIndex() { return stageIndex; }
    public int getStageTotal() { return stages.size(); }
    public Map<String, String> getCollectedSlots() { synchronized (turnLock) { return new LinkedHashMap<>(collectedSlots); } }
}
