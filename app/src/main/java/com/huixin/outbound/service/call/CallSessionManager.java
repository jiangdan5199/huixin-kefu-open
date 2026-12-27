package com.huixin.outbound.service.call;

import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.os.Handler;
import android.os.Looper;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.hardware.hfp.HfpBridgeController;
import com.huixin.outbound.hardware.hfp.HfpNativeEvent;
import com.huixin.outbound.hardware.hfp.PcmResampler;
import com.huixin.outbound.hardware.hfp.RawUsbTransport;
import com.huixin.outbound.hardware.hfp.ScoAudioRouter;
import com.huixin.outbound.hardware.hfp.UsbBtDongleManager;
import com.huixin.outbound.service.ai.BailianConfig;
import com.huixin.outbound.service.ai.BailianDuplexVoiceEngine;
import com.huixin.outbound.service.ai.BargeInSpeechTracker;
import com.huixin.outbound.service.ai.CustomerCallProfile;
import com.huixin.outbound.service.ai.StageIntentOrchestrator;
import com.huixin.outbound.service.ai.TurnMetrics;
import com.huixin.outbound.service.ai.WhisperQueue;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 单通通话会话编排：把 USB/HFP 硬件链路、SCO 音频路由、百炼语音引擎、阶段编排与通话档案串成一条闭环。
 *
 * <p>生命周期：{@link #startCall} → HFP 接通 → 录音 + AI 开场 → 客户/AI 往返（含打断与敏感词预警）
 * → 挂断 → 写回 call_attempts → 触发挂断后意向分析。
 */
public class CallSessionManager {

    private static final String TAG = "CallSession";
    private static final long TICK_INTERVAL_MS = 50L;

    /** 会话事件回调（UI 与服务使用）。 */
    public interface Listener {
        void onSensitiveWord(String word);

        void onCallEnded(long recordId, long attemptId);

        void onError(String message);
    }

    private static volatile CallSessionManager instance;

    private final Object lock = new Object();
    private final ScheduledExecutorService tickExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(() -> {
            AppExecutors.boostThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO, Thread.MAX_PRIORITY);
            runnable.run();
        }, "hx-hfp-tick");
        return thread;
    });
    private final ScheduledExecutorService supervisorExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "hx-link-supervise");
        thread.setPriority(Thread.NORM_PRIORITY);
        thread.setDaemon(true);
        return thread;
    });
    private ScheduledFuture<?> tickFuture;
    private ScheduledFuture<?> supervisorFuture;
    private int earlyMediaVoicedFrames;
    private int idleTickDivider;
    private long lastIncomingAlertAtMs;

    private Context appContext;
    private SecurePrefsManager prefs;
    private HfpBridgeController hfpController;
    private CallLinkSupervisor linkSupervisor;
    private RawUsbTransport usbTransport;
    private ScoAudioRouter audioRouter;
    private SensitiveWordFilter sensitiveWordFilter;
    private Listener listener;

    private volatile BailianDuplexVoiceEngine voiceEngine;
    private volatile StageIntentOrchestrator orchestrator;
    private volatile WavRecorder recorder;
    private volatile File recordingFile;
    private volatile BailianConfig bailianConfig;
    private volatile long connectedAtMs;
    /** 本通拨号起始时间；接通或结束后清零，供拨号看门狗使用。 */
    private volatile long dialStartedAtMs;
    private volatile boolean lastCallConnected;
    private volatile boolean lastCallInvalidNumber;
    private volatile boolean lastCallErrorAborted;
    private volatile int lastCallDurationSec;
    private volatile String nonHumanMissReason = "";
    private volatile boolean nonHumanInvalidNumber;
    private volatile boolean nonHumanAbortArmed;
    private volatile boolean phoneAssistantActive;
    private volatile int realHumanTurnCount;
    private volatile long lastCustomerSpeechAtMs;
    /** 本通电话已做的静默探测次数（客户一开口即归零）。 */
    private volatile int silenceProbeCount;
    private volatile int totalSilenceProbes;
    private volatile int silenceRecoveredCount;
    private volatile int bargeInCount;
    private volatile int customerTurnCount;
    private volatile boolean episodeHadSilenceProbe;
    private volatile long lastSilenceCheckAtMs;
    private volatile long lastTranscriptMs;
    private volatile boolean silenceFinalHangupArmed;
    private volatile long silenceHangupDeadlineMs;
    private volatile long silenceForceEndDeadlineMs;
    private volatile long humanHandoffPendingAtMs;
    private volatile boolean errorHangupTriggered;
    private volatile int consecutiveEngineErrors;
    private volatile long activeRecordId;
    private volatile long activeAttemptId;
    private volatile long activeCustomerId;
    private volatile String activeCustomerName = "";
    private volatile String activePhone = "";
    private volatile boolean callActive;
    private volatile boolean tickRunning;
    private volatile String deferredMidSpeechAnswer = "";
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CallMarkerDetector markerDetector = new CallMarkerDetector();
    private final Runnable hangupRunnable = () -> {
        if (callActive && appContext != null) {
            CallController.get().hangup(appContext);
        }
    };
    private final OpeningGreetCoordinator openingCoordinator = new OpeningGreetCoordinator(
            new OpeningGreetCoordinator.Scheduler() {
                @Override public void schedule(Runnable runnable, long delayMs) {
                    mainHandler.postDelayed(runnable, delayMs);
                }
                @Override public void cancel(Runnable runnable) {
                    mainHandler.removeCallbacks(runnable);
                }
                @Override public long nowMs() {
                    return System.currentTimeMillis();
                }
            },
            this::fireOpeningNow);

    private void fireOpeningNow() {
        if (!callActive) return;
        StageIntentOrchestrator current = orchestrator;
        if (current != null) {
            Logger.i(TAG, "trigger opening");
            current.startWithOpening();
        }
    }

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!tickRunning) {
                return;
            }
            try {
                boolean activeHardware = callActive
                        || (hfpController != null && hfpController.isUsbTransportReady() && !hfpController.isHfpReady());
                if (activeHardware || (idleTickDivider++ % 10 == 0)) {
                    if (hfpController != null && hfpController.isUsbTransportReady()) {
                        hfpController.tick();
                    }
                }
                if (callActive) {
                    checkCustomerSilence();
                    checkDialWatchdog();
                    checkMaxDuration();
                }
            } catch (Exception error) {
                Logger.w(TAG, "hfp tick failed", error);
            }
        }
    };

    private final Runnable supervisorRunnable = new Runnable() {
        @Override
        public void run() {
            if (!tickRunning) {
                return;
            }
            try {
                linkSupervisor.supervise(callActive, connectedAtMs);
            } catch (Exception error) {
                Logger.w(TAG, "link supervise failed", error);
            }
        }
    };

    /**
     * 拨号看门狗：手动拨号此前没有任何超时保护，一旦对端不回终态事件，
     * 会话会永久卡在拨号/振铃态（批量任务路径由 OutboundCallService 兜底，手动路径没有）。
     */
    private void checkDialWatchdog() {
        if (!callActive || dialStartedAtMs <= 0L || connectedAtMs > 0L) {
            return;
        }
        long elapsed = System.currentTimeMillis() - dialStartedAtMs;
        if (elapsed <= Math.max(5, prefs.getRingTimeoutSec()) * 1000L) {
            return;
        }
        Logger.w(TAG, "dial watchdog timeout elapsed=" + elapsed + "ms, end call as not connected");
        dialStartedAtMs = 0L;
        if (hfpController != null && hfpController.isHfpReady()) hfpController.sendAtCommand("AT+CHUP\r");
        endCall(false, "响铃超时无人接听");
    }

    private void checkMaxDuration() {
        if (!callActive || connectedAtMs <= 0L || CallSession.get().current().humanTakeover) {
            return;
        }
        int maxSec = prefs.getMaxCallDurationSec();
        if (maxSec > 0 && System.currentTimeMillis() - connectedAtMs > maxSec * 1000L) {
            Logger.w(TAG, "max call duration reached, hangup");
            CallController.get().hangup(appContext);
        }
    }

    /**
     * 客户长时间静默时按阶梯交给模型判断是继续引导还是结束通话。
     *
     * <p>三点约定：① AI 正在播报期间不计静默，等客户把话听完再开始计时；
     * ② 每次探测后重新计时，但累计探测次数，用于阶梯式追问；
     * ③ 达到上限后不再追问，避免对无应答客户反复打扰。
     */
    private void checkCustomerSilence() {
        if (!callActive || connectedAtMs <= 0L || orchestrator == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastSilenceCheckAtMs < 1000L) {
            return;
        }
        lastSilenceCheckAtMs = now;
        if (silenceForceEndDeadlineMs > 0L && now >= silenceForceEndDeadlineMs) {
            Logger.w(TAG, "force endCall after hangup watchdog timeout");
            silenceForceEndDeadlineMs = 0L;
            silenceFinalHangupArmed = false;
            endCall(connectedAtMs > 0L, "静默或挂断超时自动结束");
            return;
        }
        if (CallSession.get().current().humanTakeover) {
            humanHandoffPendingAtMs = 0L;
            silenceFinalHangupArmed = false;
            lastCustomerSpeechAtMs = now;
            return;
        }
        if (humanHandoffPendingAtMs > 0L) {
            if (now - humanHandoffPendingAtMs < 15_000L) {
                lastCustomerSpeechAtMs = now;
                return;
            }
            humanHandoffPendingAtMs = 0L;
            lastCustomerSpeechAtMs = now;
            BailianDuplexVoiceEngine eng = voiceEngine;
            if (eng != null) {
                eng.speakFixed("不好意思让您久等了，这边人工专员暂时都在忙线，我先把您的问题记下，稍后回拨给您您看行吗？");
            }
            createHandoffTimeoutReminder(now);
            return;
        }
        if (silenceFinalHangupArmed) {
            if (now >= silenceHangupDeadlineMs) {
                Logger.w(TAG, "silence #3 hangup watchdog fired, force hangup");
                silenceFinalHangupArmed = false;
                silenceForceEndDeadlineMs = now + 5000L;
                CallController.get().hangup(appContext);
            }
            return;
        }
        if (phoneAssistantActive) {
            int assistantTimeoutSec = Math.max(4, Math.min(8, prefs.getSilenceCheckSec() > 0 ? prefs.getSilenceCheckSec() : 6));
            BailianDuplexVoiceEngine eng = voiceEngine;
            if (eng != null) {
                eng.recoverStalledSynthesisIfNeeded();
            }
            if (eng != null && (eng.isSpeaking() || eng.hasPendingTurn())) {
                lastCustomerSpeechAtMs = now;
                return;
            }
            if (now - lastCustomerSpeechAtMs >= assistantTimeoutSec * 1000L) {
                Logger.i(TAG, "phone assistant timeout without human pickup, end call as missed");
                abortNonHumanCall(new com.huixin.outbound.service.ai.CallAnsweringDetector.Detection(
                        com.huixin.outbound.service.ai.CallAnsweringDetector.Kind.PHONE_ASSISTANT_END,
                        "电话助手代接，超时未转本人"), false);
            }
            return;
        }
        int thresholdSec = prefs.getSilenceCheckSec();
        if (thresholdSec <= 0) {
            return;
        }
        BailianDuplexVoiceEngine engine = voiceEngine;
        if (engine != null) {
            engine.recoverStalledSynthesisIfNeeded();
        }
        if (engine != null && (engine.isSpeaking() || engine.hasPendingTurn())) {
            lastCustomerSpeechAtMs = now;
            return;
        }
        long silentMs = now - lastCustomerSpeechAtMs;
        if (silentMs < thresholdSec * 1000L) {
            return;
        }
        lastCustomerSpeechAtMs = now;
        if (silenceProbeCount >= StageIntentOrchestrator.MAX_SILENCE_PROBES) {
            return;
        }
        if (silenceProbeCount == 0 && !deferredMidSpeechAnswer.isEmpty()) {
            String recovered = deferredMidSpeechAnswer;
            deferredMidSpeechAnswer = "";
            silenceProbeCount = 0;
            Logger.i(TAG, "recover deferred mid-speech answer on silence: " + recovered);
            orchestrator.onCustomerSentence(recovered);
            return;
        }
        int probeIndex = ++silenceProbeCount;
        totalSilenceProbes++;
        episodeHadSilenceProbe = true;
        if (probeIndex >= StageIntentOrchestrator.MAX_SILENCE_PROBES) {
            silenceFinalHangupArmed = true;
            silenceHangupDeadlineMs = now + 12_000L;
        }
        Logger.i(TAG, "customer silent " + (silentMs / 1000L) + "s, probe #" + probeIndex);
        orchestrator.onSilenceDetected((int) (silentMs / 1000L), probeIndex);
    }

    private CallSessionManager() {
    }

    public static CallSessionManager get() {
        if (instance == null) {
            synchronized (CallSessionManager.class) {
                if (instance == null) {
                    instance = new CallSessionManager();
                }
            }
        }
        return instance;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** 应用启动时初始化硬件链路与敏感词库（幂等）。 */
    public void init(Context context) {
        synchronized (lock) {
            if (appContext != null) {
                return;
            }
            this.appContext = context.getApplicationContext();
            this.prefs = SecurePrefsManager.get(appContext);
            this.hfpController = HfpBridgeController.get(appContext);
            this.usbTransport = RawUsbTransport.get();
            this.linkSupervisor = new CallLinkSupervisor(appContext, hfpController, usbTransport);
            this.audioRouter = ScoAudioRouter.get();
            this.sensitiveWordFilter = SensitiveWordFilter.get();
            this.sensitiveWordFilter.loadAsync(appContext);
            this.markerDetector.load(appContext);

            hfpController.setHciPacketSink(usbTransport);
            hfpController.setScoAudioBridge(audioRouter);
            hfpController.setWhisperSink(WhisperQueue.get());
            hfpController.registerCallLink();

            usbTransport.setIncomingPacketListener(hfpController::feedIncoming);
            usbTransport.setScoTransportListener(new RawUsbTransport.ScoTransportListener() {
                @Override
                public void onScoTransportReady(int fileDescriptor, int interfaceNumber, int alternateSetting,
                                                int inEndpointAddress, int outEndpointAddress,
                                                int inMaxPacketSize, int outMaxPacketSize) {
                    linkSupervisor.onScoTransportReady(fileDescriptor, interfaceNumber, alternateSetting,
                            inEndpointAddress, outEndpointAddress, inMaxPacketSize, outMaxPacketSize);
                }

                @Override
                public void onScoTransportStopped(String reason) {
                    linkSupervisor.onScoTransportStopped(reason);
                }
            });
            usbTransport.setTransportErrorListener(reason -> {
                Logger.w(TAG, "usb transport error callback reason=" + reason);
                onUsbDetached();
                UsbBtDongleManager.getInstance(appContext).markTransportFailed(null, reason);
            });

            audioRouter.setDownlinkSink((pcm, sampleRate) -> {
                BailianDuplexVoiceEngine engine = voiceEngine;
                if (engine == null || !callActive) {
                    return;
                }
                if (connectedAtMs <= 0L) {
                    if (dialStartedAtMs > 0L && pcm != null && pcm.length >= 4) {
                        if (computePcmRms(pcm) > 240.0d) {
                            earlyMediaVoicedFrames++;
                            if (earlyMediaVoicedFrames >= 3) {
                                engine.startEarlyMediaAsrOnly();
                            }
                        }
                        if (engine.hasEarlyMediaAsr()) {
                            int asrRate = bailianConfig == null ? 8000 : bailianConfig.getAsrSampleRate();
                            byte[] frame = sampleRate == asrRate ? pcm : PcmResampler.resampleTo(pcm, sampleRate, asrRate);
                            engine.pushDownlinkAudio(frame);
                        }
                    }
                    return;
                }
                int asrRate = bailianConfig == null ? 8000 : bailianConfig.getAsrSampleRate();
                byte[] frame = sampleRate == asrRate ? pcm : PcmResampler.resampleTo(pcm, sampleRate, asrRate);
                engine.pushDownlinkAudio(frame);
            });
            audioRouter.setUplinkWriter(pcm -> {
                if (hfpController != null) {
                    hfpController.injectScoAudio(pcm);
                }
            });

            UsbBtDongleManager.getInstance(appContext).addListener(new UsbBtDongleManager.Listener() {
                @Override
                public void onUsbStateChanged(int state, UsbDevice device) {
                    if (state == UsbBtDongleManager.STATE_DETACHED) {
                        onUsbDetached();
                    }
                }

                @Override
                public void onUsbConnectionReady(UsbDevice device, UsbDeviceConnection connection) {
                    openUsbTransport(device, connection);
                }
            });

            hfpController.addStatusListener(this::onHfpStateChanged);
            // 固件必须在 USB 传输就绪之前预加载（与参考实现一致），否则原生栈初始化时会跳过 Realtek 补丁
            hfpController.preloadFirmware();
            UsbBtDongleManager.getInstance(appContext).start();
            startTick();
        }
    }

    private void openUsbTransport(UsbDevice device, UsbDeviceConnection connection) {
        boolean opened = usbTransport.open(device, connection);
        if (!opened) {
            Logger.e(TAG, "raw usb transport open failed");
            UsbBtDongleManager.getInstance(appContext).markTransportFailed(device, "raw_usb_open_failed");
            notifyError("USB 蓝牙适配器初始化失败");
            return;
        }
        int fd = connection.getFileDescriptor();
        hfpController.onUsbTransportReady(fd, device.getVendorId(), device.getProductId());
        // 发布端点配置与 SCO 负载上限提示；是否立即启动原生 SCO ISO 由 CallLinkSupervisor 门控到 HFP SLC。
        usbTransport.publishScoTransportConfig();
    }

    private void onUsbDetached() {
        if (callActive) {
            Logger.w(TAG, "usb detached during active session, abort call");
            endCall(false, "USB 适配器拔出");
        } else {
            Logger.i(TAG, "usb detached while idle");
        }
        linkSupervisor.onUsbDetachedOrBroken();
        usbTransport.close();
        if (hfpController != null) {
            hfpController.onUsbTransportClosed("adapter_detached");
        }
    }

    private void startTick() {
        if (tickRunning) {
            return;
        }
        tickRunning = true;
        if (tickFuture == null || tickFuture.isCancelled()) {
            tickFuture = tickExecutor.scheduleWithFixedDelay(
                    tickRunnable, 0L, TICK_INTERVAL_MS, TimeUnit.MILLISECONDS);
        }
        if (supervisorFuture == null || supervisorFuture.isCancelled()) {
            supervisorFuture = supervisorExecutor.scheduleWithFixedDelay(
                    supervisorRunnable, 500L, 1500L, TimeUnit.MILLISECONDS);
        }
    }

    private void onHfpStateChanged(HfpBridgeController.State state) {
        if (state == null) {
            return;
        }
        linkSupervisor.onHfpStatusEvent(state, supervisorExecutor);
        CallEventParser.Outcome outcome = CallEventParser.parse(state, callActive, connectedAtMs > 0L);
        switch (outcome.type) {
            case IDLE_CLEANUP_SESSION:
                CallController.get().clearHangupWait();
                synchronized (lock) {
                    if (callActive) {
                        break;
                    }
                }
                CallSession.Snapshot curSnap = CallSession.get().current();
                if (curSnap.isActive() && (curSnap.state != CallSession.STATE_DIALING
                        || System.currentTimeMillis() - curSnap.startedAtMs > 2000L)) {
                    CallSession.get().end();
                }
                break;
            case IDLE_INCOMING_RING:
                postIncomingCallbackAlert(outcome.reason);
                break;
            case INCOMING_COLLISION:
                if (callActive) {
                    CallSession.get().updateIntentBanner(outcome.reason);
                    CallSession.get().appendTranscript(new TranscriptLine(
                            TranscriptLine.ROLE_SYSTEM, outcome.reason + "，请注意来电冲突",
                            relativeMs(0L), TranscriptLine.MARKER_NONE));
                }
                break;
            case SCO_PREEMPTED:
                notifyError(outcome.reason);
                if (callActive) {
                    CallSession.get().updateIntentBanner("音频被听筒或其它通话抢占 · 真实电话可能未挂断");
                }
                break;
            case END_ACL_DISCONNECTED:
                Logger.w(TAG, "ACL disconnected during active call");
                endCall(connectedAtMs > 0L, outcome.reason);
                break;
            case ERROR:
                notifyError(outcome.reason);
                break;
            case UPDATE_DIALING:
                if (connectedAtMs <= 0L) {
                    CallSession.get().updateState(CallSession.STATE_DIALING, outcome.reason);
                }
                break;
            case UPDATE_RINGING:
                if (connectedAtMs <= 0L) {
                    CallSession.get().updateState(CallSession.STATE_RINGING, outcome.reason);
                }
                break;
            case ON_CONNECTED:
                if (connectedAtMs <= 0L) {
                    onCallConnected();
                }
                break;
            case END_REJECTED:
            case END_LOCAL_CANCEL:
                endCall(false, outcome.reason);
                break;
            case END_LOCAL_HANGUP:
            case END_REMOTE_HANGUP:
                endCall(true, outcome.reason);
                break;
            case END_SETUP_CLEARED:
            case END_IDLE_TEXT:
                endCall(connectedAtMs > 0L, outcome.reason);
                break;
            case NONE:
            default:
                break;
        }
    }

    // ---------------- 通话生命周期 ----------------

    /** 绑定本通数据库主记录与明细 ID，避免会话状态被意外清空时回填丢失。 */
    public void setActiveCallIds(long recordId, long attemptId, long customerId, String customerName, String phone) {
        synchronized (lock) {
            this.activeRecordId = recordId;
            this.activeAttemptId = attemptId;
            this.activeCustomerId = customerId;
            this.activeCustomerName = customerName == null ? "" : customerName;
            this.activePhone = phone == null ? "" : phone;
        }
    }

    /** 同步人工接管与恢复 AI 控制时的静默/看门狗状态，避免接管期间或交还 AI 后误挂断。 */
    public void setHumanTakeover(boolean takeover) {
        if (!callActive) {
            return;
        }
        long now = System.currentTimeMillis();
        if (takeover) {
            openingCoordinator.reset();
            deferredMidSpeechAnswer = "";
            silenceFinalHangupArmed = false;
            silenceHangupDeadlineMs = 0L;
            silenceForceEndDeadlineMs = 0L;
            humanHandoffPendingAtMs = 0L;
            mainHandler.removeCallbacks(hangupRunnable);
            BailianDuplexVoiceEngine eng = voiceEngine;
            if (eng != null) {
                eng.cancelAndFlushReply();
            }
        } else {
            lastCustomerSpeechAtMs = now;
            lastSilenceCheckAtMs = now;
            silenceProbeCount = 0;
            silenceFinalHangupArmed = false;
            silenceHangupDeadlineMs = 0L;
            silenceForceEndDeadlineMs = 0L;
        }
    }

    /** 发起通话后的会话准备（录音、AI 引擎与编排器）。同一通电话内幂等。 */
    public void prepareCall(long agentId, long customerId, String customerName, String phone) {
        prepareCall(null, agentId, customerId, customerName, phone);
    }

    /** 带预加载智能体的会话准备：确保 onCallConnected 前已完成音色与静音阈值配置。 */
    public void prepareCall(AgentEntity agent, long agentId, long customerId, String customerName, String phone) {
        synchronized (lock) {
            if (callActive) {
                Logger.i(TAG, "prepareCall ignored: a call session is already active");
                return;
            }
            callActive = true;
            earlyMediaVoicedFrames = 0;
            deferredMidSpeechAnswer = "";
            connectedAtMs = 0L;
            dialStartedAtMs = System.currentTimeMillis();
            lastCallConnected = false;
            lastCallInvalidNumber = false;
            lastCallErrorAborted = false;
            nonHumanMissReason = "";
            nonHumanInvalidNumber = false;
            nonHumanAbortArmed = false;
            phoneAssistantActive = false;
            realHumanTurnCount = 0;
            lastCustomerSpeechAtMs = System.currentTimeMillis();
            lastSilenceCheckAtMs = 0L;
            silenceProbeCount = 0;
            totalSilenceProbes = 0;
            silenceRecoveredCount = 0;
            bargeInCount = 0;
            customerTurnCount = 0;
            episodeHadSilenceProbe = false;
            silenceFinalHangupArmed = false;
            silenceHangupDeadlineMs = 0L;
            silenceForceEndDeadlineMs = 0L;
            humanHandoffPendingAtMs = 0L;
            errorHangupTriggered = false;
            consecutiveEngineErrors = 0;
            lastTranscriptMs = 0L;
            activeRecordId = 0L;
            activeAttemptId = 0L;
            activeCustomerId = customerId;
            activeCustomerName = customerName == null ? "" : customerName;
            activePhone = phone == null ? "" : phone;
        }
        openingCoordinator.reset();
        mainHandler.removeCallbacksAndMessages(null);
        BailianConfig config = BailianConfig.from(prefs);
        this.bailianConfig = config;
        if (!config.isConfigured()) {
            notifyError("尚未配置百炼 API Key，无法进行 AI 通话");
        }
        voiceEngine = new BailianDuplexVoiceEngine(appContext, config, new EngineListener());
        if (agent != null) {
            voiceEngine.configureForAgent(appContext, agent);
            audioRouter.configureAmbientAudio(agent.bgAudio, agent.bgVolume);
        }
        voiceEngine.setAudioFlushControl(audioRouter);
        audioRouter.setAsrSampleRate(config.getAsrSampleRate());
        audioRouter.setEarlyMediaScreening(true);

        StageIntentOrchestrator newOrchestrator = new StageIntentOrchestrator(
                appContext, voiceEngine, agentId, customerId, customerName, new OrchestratorCallback());
        newOrchestrator.setCustomerPhone(phone);
        this.orchestrator = newOrchestrator;
        newOrchestrator.prepare(() -> Logger.i(TAG, "orchestrator ready"));
    }

    /** HFP 判定已接通：启动录音、AI 引擎与开场白。 */
    private void onCallConnected() {
        synchronized (lock) {
            if (connectedAtMs > 0L) {
                return;
            }
            long now = System.currentTimeMillis();
            connectedAtMs = now;
            dialStartedAtMs = 0L;
            nonHumanMissReason = "";
            nonHumanInvalidNumber = false;
            nonHumanAbortArmed = false;
            phoneAssistantActive = false;
            realHumanTurnCount = 0;
            lastCustomerSpeechAtMs = now;
            lastSilenceCheckAtMs = now;
            silenceProbeCount = 0;
            totalSilenceProbes = 0;
            silenceRecoveredCount = 0;
            bargeInCount = 0;
            customerTurnCount = 0;
            episodeHadSilenceProbe = false;
            silenceFinalHangupArmed = false;
            silenceHangupDeadlineMs = 0L;
            silenceForceEndDeadlineMs = 0L;
            humanHandoffPendingAtMs = 0L;
            errorHangupTriggered = false;
            consecutiveEngineErrors = 0;
            lastTranscriptMs = 0L;
        }
        Logger.i(TAG, "call connected, start audio + ai");
        CallSession.get().updateState(CallSession.STATE_CONNECTED, "已接通");

        int sampleRate = 8000;
        if (prefs.isAutoSaveRecordingEnabled()) {
            try {
                File baseDir = appContext.getExternalFilesDir(null);
                if (baseDir == null) {
                    baseDir = appContext.getFilesDir();
                }
                File dir = new File(baseDir, "recordings");
                if (!dir.exists() && !dir.mkdirs()) {
                    Logger.w(TAG, "create recordings dir failed");
                }
                recordingFile = new File(dir, "call_" + connectedAtMs + ".wav");
                recorder = new WavRecorder(recordingFile, sampleRate);
                recorder.start();
                audioRouter.setRecorder(recorder);
            } catch (Exception error) {
                Logger.e(TAG, "start recorder failed", error);
                recorder = null;
                recordingFile = null;
            }
        } else {
            Logger.i(TAG, "auto save recording disabled by user");
            recordingFile = null;
            recorder = null;
        }

        audioRouter.startCallAudio(sampleRate);
        if (voiceEngine != null) {
            voiceEngine.start();
        }
        openingCoordinator.onConnected(prefs.getAnswerGreetWindowMs());
    }

    /** 结束通话：写回档案并触发挂断后分析。 */
    public void endCall(boolean connected, String missReason) {
        synchronized (lock) {
            if (!callActive) {
                return;
            }
            callActive = false;
            dialStartedAtMs = 0L;
        }
        long endedAt = System.currentTimeMillis();
        int durationSec = connectedAtMs > 0L ? (int) ((endedAt - connectedAtMs) / 1000L) : 0;
        String recordingPath = recordingFile == null ? "" : recordingFile.getAbsolutePath();
        boolean errorAborted = errorHangupTriggered;
        boolean physicallyConnected = connectedAtMs > 0L;
        boolean wasNonHuman = nonHumanAbortArmed || phoneAssistantActive;
        boolean effectiveConnected = physicallyConnected && !wasNonHuman
                && !(errorAborted && realHumanTurnCount == 0);
        boolean invalidNumberDetected = nonHumanInvalidNumber;
        String effectiveMissReason = (!effectiveConnected && !nonHumanMissReason.isEmpty())
                ? nonHumanMissReason : missReason;
        lastCallConnected = effectiveConnected;
        lastCallInvalidNumber = invalidNumberDetected;
        lastCallErrorAborted = errorAborted;
        lastCallDurationSec = effectiveConnected ? durationSec : 0;

        List<TranscriptLine> lines = CallSession.get().transcript();
        CallSession.Snapshot snapshot = CallSession.get().current();
        long recordId = snapshot.recordId > 0L ? snapshot.recordId : activeRecordId;
        long attemptId = snapshot.attemptId > 0L ? snapshot.attemptId : activeAttemptId;
        long customerId = snapshot.customerId > 0L ? snapshot.customerId : activeCustomerId;
        String customerName = !snapshot.customerName.isEmpty() ? snapshot.customerName : activeCustomerName;
        String phone = !snapshot.phone.isEmpty() ? snapshot.phone : activePhone;
        if (snapshot.attemptId <= 0L && attemptId > 0L) {
            Logger.w(TAG, "CallSession snapshot cleared early, fallback to active ids record="
                    + recordId + " attempt=" + attemptId);
        }
        activeRecordId = 0L;
        activeAttemptId = 0L;
        final BailianDuplexVoiceEngine engineForAnalysis = voiceEngine;
        long[] usageStats = engineForAnalysis != null
                ? engineForAnalysis.getUsageStats() : new long[]{0L, 0L, 0L};
        int asrBillingSec = Math.max(physicallyConnected ? durationSec : 0,
                engineForAnalysis != null ? engineForAnalysis.getActiveAsrSeconds() : 0);
        int estimatedCostMilliYuan = CallCostEstimator.estimateMilliYuan(
                asrBillingSec, usageStats[0], usageStats[1], usageStats[2]);
        int recordedBargeIns = bargeInCount;
        int recordedSilenceProbes = totalSilenceProbes;
        int recordedSilenceRecoveries = silenceRecoveredCount;
        int recordedCustomerTurns = customerTurnCount;
        StageIntentOrchestrator orchestratorBeforeStop = orchestrator;
        if (effectiveConnected && orchestratorBeforeStop != null) {
            orchestratorBeforeStop.flushPendingHangupOnEarlyDisconnect();
        }
        String pendingTodoNote = effectiveConnected && orchestratorBeforeStop != null
                ? orchestratorBeforeStop.buildPendingTodoNote() : "";

        WavRecorder recorderBeforeStop = recorder;
        stopAudioAndEngine();
        if (!effectiveConnected) {
            recordingPath = "";
        }
        if (invalidNumberDetected && customerId > 0L) {
            com.huixin.outbound.data.repository.CustomerRepository.get(appContext).updateIntentGradeAndDnc(
                    customerId, "D", CustomerDncPolicy.STATUS_INVALID_NUMBER,
                    true, effectiveMissReason, null);
        }
        final String finalRecordingPath = recordingPath;
        final String finalMissReason = effectiveMissReason;
        final boolean finalConnected = effectiveConnected;
        final int finalDuration = physicallyConnected ? durationSec : 0;
        Runnable finalizeCall = () -> {
            if (recorderBeforeStop != null) {
                try {
                    if (finalConnected) {
                        recorderBeforeStop.stop();
                    } else {
                        recorderBeforeStop.cancel();
                    }
                } catch (Exception error) {
                    Logger.w(TAG, "finalize recorder failed", error);
                }
            }
            CallPostProcessor.finishCall(appContext, prefs, engineForAnalysis, recordId, attemptId,
                    customerId, customerName, phone, finalConnected,
                    finalDuration, finalRecordingPath, finalMissReason, lines,
                    recordedBargeIns, recordedSilenceProbes, recordedSilenceRecoveries,
                    recordedCustomerTurns, estimatedCostMilliYuan, pendingTodoNote);
            CallSession.get().end();
            if (listener != null) {
                listener.onCallEnded(recordId, attemptId);
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            AppExecutors.audio().execute(finalizeCall);
        } else {
            finalizeCall.run();
        }
    }

    private void stopAudioAndEngine() {
        openingCoordinator.reset();
        deferredMidSpeechAnswer = "";
        silenceFinalHangupArmed = false;
        silenceHangupDeadlineMs = 0L;
        silenceForceEndDeadlineMs = 0L;
        humanHandoffPendingAtMs = 0L;
        mainHandler.removeCallbacksAndMessages(null);
        BailianDuplexVoiceEngine engine = voiceEngine;
        voiceEngine = null;
        if (engine != null) {
            engine.finishAsrTask();
            engine.stop();
        }
        audioRouter.stopCallAudio();
        recorder = null;
        StageIntentOrchestrator orchestratorRef = orchestrator;
        orchestrator = null;
        if (orchestratorRef != null) {
            orchestratorRef.stop();
        }
        audioRouter.setRecorder(null);
    }

    // ---------------- 引擎回调 ----------------

    private final class EngineListener implements BailianDuplexVoiceEngine.Listener {

        @Override public void onAsrStarted() { Logger.i(TAG, "asr started"); }

        @Override
        public void onAsrPartial(String text) {
            if (!callActive || nonHumanAbortArmed) return;
            if (!CallSession.get().current().humanTakeover) {
                long elapsed = connectedAtMs > 0L ? Math.max(0L, System.currentTimeMillis() - connectedAtMs) : 0L;
                if (phoneAssistantActive) {
                    com.huixin.outbound.service.ai.CallAnsweringDetector.Detection follow =
                            com.huixin.outbound.service.ai.CallAnsweringDetector.detectFollowUpInAssistantMode(text);
                    if (follow.isCarrierOrVoicemail()) {
                        abortNonHumanCall(follow, false);
                        return;
                    }
                } else {
                    com.huixin.outbound.service.ai.CallAnsweringDetector.Detection early =
                            com.huixin.outbound.service.ai.CallAnsweringDetector.detectInitial(
                                    text, realHumanTurnCount, elapsed, false);
                    if (early.isCarrierOrVoicemail()) {
                        abortNonHumanCall(early, false);
                        return;
                    }
                    if (early.kind == com.huixin.outbound.service.ai.CallAnsweringDetector.Kind.CARRIER_RBT_WAIT) {
                        openingCoordinator.reset();
                        CallSession.get().updateIntentBanner(early.reason);
                        return;
                    }
                    if (connectedAtMs <= 0L) {
                        return;
                    }
                    if (openingCoordinator.isPending()
                            && com.huixin.outbound.service.ai.CallAnsweringDetector.looksLikeAssistantPartial(
                                    text, realHumanTurnCount, elapsed)) {
                        openingCoordinator.reset();
                    }
                }
            }
            if (openingCoordinator.onPartial(text)) {
                Logger.i(TAG, "greet deadline reached while customer speaking, yield opening");
            }
            lastCustomerSpeechAtMs = System.currentTimeMillis();
            if (!silenceFinalHangupArmed || (text != null && text.trim().length() >= 2)) {
                silenceProbeCount = 0;
                silenceFinalHangupArmed = false;
                humanHandoffPendingAtMs = 0L;
            }
            CallSession.get().updateSpeaking(false, true);
            BailianDuplexVoiceEngine eng = voiceEngine;
            if (eng != null && !phoneAssistantActive) {
                eng.maybePlayListenerBackchannel(text, openingCoordinator.isPending());
            }
        }

        @Override
        public void onAsrBackchannelWhileSpeaking(String text, boolean answerable) {
            if (!callActive) return;
            lastCustomerSpeechAtMs = System.currentTimeMillis();
            silenceProbeCount = 0;
            silenceFinalHangupArmed = false;
            silenceHangupDeadlineMs = 0L;
            if (!errorHangupTriggered) {
                silenceForceEndDeadlineMs = 0L;
                mainHandler.removeCallbacks(hangupRunnable);
            }
            if (answerable && text != null && !text.trim().isEmpty()) {
                deferredMidSpeechAnswer = text.trim();
            }
            CallSession.get().updateSpeaking(voiceEngine != null && voiceEngine.isSpeaking(), false);
            CallSession.get().appendTranscript(new TranscriptLine(
                    TranscriptLine.ROLE_CUSTOMER, text, relativeMs(0L), TranscriptLine.MARKER_NONE));
        }

        @Override
        public void onAsrFinal(String text, long beginMs, long endMs) {
            if (!callActive || nonHumanAbortArmed) return;
            if (connectedAtMs <= 0L) {
                long dialElapsed = dialStartedAtMs > 0L ? Math.max(0L, System.currentTimeMillis() - dialStartedAtMs) : 0L;
                com.huixin.outbound.service.ai.CallAnsweringDetector.Detection preDet =
                        com.huixin.outbound.service.ai.CallAnsweringDetector.detectInitial(
                                text, 0, dialElapsed, true);
                if (preDet.isCarrierOrVoicemail()) {
                    abortNonHumanCall(preDet, false);
                }
                return;
            }
            deferredMidSpeechAnswer = "";
            lastCustomerSpeechAtMs = System.currentTimeMillis();
            silenceProbeCount = 0;
            silenceFinalHangupArmed = false;
            silenceHangupDeadlineMs = 0L;
            if (!errorHangupTriggered) {
                silenceForceEndDeadlineMs = 0L;
                mainHandler.removeCallbacks(hangupRunnable);
            }
            humanHandoffPendingAtMs = 0L;
            consecutiveEngineErrors = 0;
            customerTurnCount++;
            if (episodeHadSilenceProbe) {
                episodeHadSilenceProbe = false;
                silenceRecoveredCount++;
            }
            CallSession.get().updateSpeaking(false, false);
            CallSession.get().appendTranscript(new TranscriptLine(
                    TranscriptLine.ROLE_CUSTOMER, text, relativeMs(beginMs), resolveCustomerMarker(text)));

            if (!CallSession.get().current().humanTakeover) {
                long elapsed = connectedAtMs > 0L ? Math.max(0L, System.currentTimeMillis() - connectedAtMs) : 0L;
                if (phoneAssistantActive) {
                    com.huixin.outbound.service.ai.CallAnsweringDetector.Detection follow =
                            com.huixin.outbound.service.ai.CallAnsweringDetector.detectFollowUpInAssistantMode(text);
                    if (follow.kind != com.huixin.outbound.service.ai.CallAnsweringDetector.Kind.HUMAN) {
                        boolean briefGoodbye = follow.kind
                                == com.huixin.outbound.service.ai.CallAnsweringDetector.Kind.PHONE_ASSISTANT_END
                                && !follow.reason.contains("拒接");
                        abortNonHumanCall(follow, briefGoodbye);
                        return;
                    }
                    phoneAssistantActive = false;
                    nonHumanMissReason = "";
                    realHumanTurnCount++;
                    CallSession.get().updateIntentBanner("");
                    CallSession.get().appendTranscript(new TranscriptLine(
                            TranscriptLine.ROLE_SYSTEM, "机主已接入通话，恢复正常对话",
                            relativeMs(0L), TranscriptLine.MARKER_NONE));
                } else {
                    com.huixin.outbound.service.ai.CallAnsweringDetector.Detection det =
                            com.huixin.outbound.service.ai.CallAnsweringDetector.detectInitial(
                                    text, realHumanTurnCount, elapsed, true);
                    if (det.kind == com.huixin.outbound.service.ai.CallAnsweringDetector.Kind.PHONE_ASSISTANT_PICKUP) {
                        openingCoordinator.reset();
                        phoneAssistantActive = true;
                        nonHumanMissReason = det.reason;
                        CallSession.get().updateIntentBanner("电话助手代接 · 说明来意等待机主");
                        CallSession.get().appendTranscript(new TranscriptLine(
                                TranscriptLine.ROLE_SYSTEM, "识别为电话助手代接，仅说明来意等待机主接入",
                                relativeMs(0L), TranscriptLine.MARKER_NONE));
                        StageIntentOrchestrator current = orchestrator;
                        if (current != null) current.onPhoneAssistantDetected(text);
                        return;
                    }
                    if (det.kind == com.huixin.outbound.service.ai.CallAnsweringDetector.Kind.CARRIER_RBT_WAIT) {
                        openingCoordinator.reset();
                        CallSession.get().updateIntentBanner(det.reason);
                        return;
                    }
                    if (det.isNonHumanTermination()) {
                        abortNonHumanCall(det, false);
                        return;
                    }
                    if (!CustomerCallProfile.isPickupGreeting(text)
                            && !CustomerCallProfile.isPureMinimalFiller(text)
                            && text != null && text.trim().length() >= 2) {
                        realHumanTurnCount++;
                    }
                }
            }

            boolean speakingNow = voiceEngine != null && voiceEngine.isSpeaking();
            if (openingCoordinator.consumeFinalIfHandled(text, speakingNow)) {
                return;
            }
            StageIntentOrchestrator current = orchestrator;
            if (current != null) current.onCustomerSentence(text);
        }

        @Override
        public void onThinkingYieldRequested() {
            if (!callActive) return;
            StageIntentOrchestrator current = orchestrator;
            if (current != null) current.onThinkingYield();
            CallSession.get().rollbackUnplayedCustomerTurn();
            CallSession.get().updateSpeaking(false, true);
        }

        @Override
        public void onAiSentence(String sentence, String forcedMarker, String reasoning) {
            if (!callActive) return;
            deferredMidSpeechAnswer = "";
            CallSession.get().updateSpeaking(true, false);
            String marker = (forcedMarker != null && !forcedMarker.isEmpty())
                    ? forcedMarker : resolveMarker(sentence);
            CallSession.get().appendTranscript(new TranscriptLine(
                    TranscriptLine.ROLE_AI, sentence, relativeMs(0L), marker, reasoning));
        }

        @Override
        public void onAiSentence(String sentence, String forcedMarker) {
            onAiSentence(sentence, forcedMarker, "");
        }

        @Override
        public void onAiSentence(String sentence) {
            onAiSentence(sentence, null, "");
        }

        @Override
        public void onAiAudio(byte[] pcm) {
            onAiAudio(pcm, 0L);
        }

        @Override
        public void onAiAudio(byte[] pcm, long roundGen) {
            if (!callActive) return;
            int ttsRate = bailianConfig == null ? 8000 : bailianConfig.getTtsSampleRate();
            audioRouter.onAiAudio(pcm, ttsRate, roundGen);
        }

        @Override
        public void onAiRoundFinished() {
            if (!callActive) return;
            openingCoordinator.onOpeningFinishedOrInterrupted();
            CallSession.get().updateSpeaking(false, false);
            StageIntentOrchestrator current = orchestrator;
            if (current != null) current.onAiRoundFinished();
        }

        @Override
        public void onBargeIn(BargeInSpeechTracker.InterruptedSpeech speech) {
            if (!callActive) return;
            openingCoordinator.onOpeningFinishedOrInterrupted();
            deferredMidSpeechAnswer = "";
            lastCustomerSpeechAtMs = System.currentTimeMillis();
            silenceProbeCount = 0;
            silenceFinalHangupArmed = false;
            silenceHangupDeadlineMs = 0L;
            if (!errorHangupTriggered) {
                silenceForceEndDeadlineMs = 0L;
            }
            boolean audible = speech != null && speech.anythingSpoken;
            if (audible) {
                bargeInCount++;
            }
            mainHandler.removeCallbacks(hangupRunnable);
            StageIntentOrchestrator current = orchestrator;
            if (current != null) current.onBargeIn(speech);
            CallSession.get().updateSpeaking(false, true);
            if (audible) {
                CallSession.get().appendTranscript(new TranscriptLine(
                        TranscriptLine.ROLE_SYSTEM, "客户插话，已停止播报", relativeMs(0L), TranscriptLine.MARKER_NONE));
            } else {
                CallSession.get().rollbackUnplayedAiLinesOnly();
            }
        }

        @Override
        public void onError(String message) {
            Logger.w(TAG, "engine error: " + message);
            if (!callActive) return;
            if (com.huixin.outbound.service.ai.BailianKeyVerifier.isAuthOrQuotaError(message)) {
                com.huixin.outbound.service.ai.BailianKeyVerifier.invalidate(appContext);
            }
            notifyError(message);
            if (CallSession.get().current().humanTakeover || errorHangupTriggered) {
                return;
            }
            consecutiveEngineErrors++;
            boolean fatalAsr = message != null && (message.contains("重连失败")
                    || message.contains("API Key") || message.contains("未配置") || message.contains("非法字符")
                    || com.huixin.outbound.service.ai.BailianKeyVerifier.isAuthOrQuotaError(message));
            if (fatalAsr || consecutiveEngineErrors >= 2) {
                triggerErrorFailSafeHangup(fatalAsr && com.huixin.outbound.service.ai.BailianKeyVerifier.isAuthOrQuotaError(message));
            }
        }

        private void triggerErrorFailSafeHangup(boolean authOrQuotaFatal) {
            errorHangupTriggered = true;
            Logger.w(TAG, "trigger error fail-safe apology & hangup authFatal=" + authOrQuotaFatal);
            BailianDuplexVoiceEngine eng = voiceEngine;
            if (!authOrQuotaFatal && eng != null) {
                eng.speakFixed("不好意思，这边通话信号突然有点异常，我一会儿再打给您，请见谅。");
                mainHandler.removeCallbacks(hangupRunnable);
                mainHandler.postDelayed(hangupRunnable, 4500L);
                silenceForceEndDeadlineMs = System.currentTimeMillis() + 9500L;
            } else {
                // 鉴权/欠费等致命错误下 TTS 也往往不可用，避免播放 4.5s~9.5s 空气
                mainHandler.removeCallbacks(hangupRunnable);
                mainHandler.postDelayed(hangupRunnable, 600L);
                silenceForceEndDeadlineMs = System.currentTimeMillis() + 2500L;
            }
        }

        @Override
        public void onMetrics(BailianDuplexVoiceEngine.Metrics metrics) {
            if (!callActive) return;
            CallSession.get().updateMetrics(metrics.asrFirstResultMs, metrics.llmFirstTokenMs,
                    metrics.ttsFirstAudioMs);
        }
    }

    private final class OrchestratorCallback implements StageIntentOrchestrator.Callback {
        @Override public void onStageChanged(int index, int total, String stageName) {
            if (callActive) CallSession.get().updateStage(index, total, stageName);
        }

        @Override public void onIntentBanner(String text) {
            if (callActive) CallSession.get().updateIntentBanner(text);
        }

        @Override
        public void onHangupAfterSpeech(String reason) {
            if (!callActive) return;
            long delayMs = Math.max(250L, Math.min(6000L, audioRouter.pendingUplinkMs() + 450L));
            Logger.i(TAG, "hangup after speech: " + reason + " delayMs=" + delayMs);
            silenceFinalHangupArmed = false;
            mainHandler.removeCallbacks(hangupRunnable);
            mainHandler.postDelayed(hangupRunnable, delayMs);
            silenceForceEndDeadlineMs = System.currentTimeMillis() + delayMs + 5000L;
        }

        @Override public void onMarkCustomerGrade(String grade) { Logger.i(TAG, "customer marked as " + grade); }

        @Override public void onCallbackReminderCreated(long remindAtMs, String reason) {
            Logger.i(TAG, "callback reminder at " + remindAtMs + " reason=" + reason);
        }

        @Override
        public void onHumanHandoffRequested(String reason) {
            if (!callActive) return;
            humanHandoffPendingAtMs = System.currentTimeMillis();
            lastCustomerSpeechAtMs = System.currentTimeMillis();
            silenceProbeCount = 0;
            silenceFinalHangupArmed = false;
            notifyError("客户要求转人工，请立即点击「人工接管」");
            vibrateHandoffAlert();
            postHandoffAlertNotification(reason);
        }

        @Override public void onError(String message) {
            if (callActive) notifyError(message);
        }
    }

    private void createHandoffTimeoutReminder(long nowMs) {
        if (activePhone == null || activePhone.trim().isEmpty()) {
            return;
        }
        com.huixin.outbound.data.db.entity.CallbackReminderEntity reminder =
                new com.huixin.outbound.data.db.entity.CallbackReminderEntity();
        reminder.customerId = activeCustomerId;
        reminder.customerName = activeCustomerName == null ? "" : activeCustomerName;
        reminder.phone = activePhone;
        reminder.remindAt = nowMs + 30L * 60_000L;
        reminder.reason = "转人工超时未接起，需人工专员尽快回拨";
        reminder.isDone = false;
        com.huixin.outbound.data.repository.CallbackRepository.get(appContext)
                .insert(reminder, null);
    }

    private void postHandoffAlertNotification(String reason) {
        try {
            com.huixin.outbound.util.NotificationChannels.ensure(appContext);
            android.app.NotificationManager nm = (android.app.NotificationManager)
                    appContext.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            android.content.Intent launch = new android.content.Intent(
                    appContext, com.huixin.outbound.ui.main.MainActivity.class);
            launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT;
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                flags |= android.app.PendingIntent.FLAG_IMMUTABLE;
            }
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(appContext, 0x6402, launch, flags);
            String who = (activeCustomerName != null && !activeCustomerName.isEmpty())
                    ? activeCustomerName : com.huixin.outbound.util.PhoneUtil.mask(activePhone);
            String detail = "客户（" + who + "）请求转人工，请立即点击进入通话实况接管"
                    + (reason != null && !reason.trim().isEmpty() ? "：" + reason.trim() : "");
            android.app.Notification n = new androidx.core.app.NotificationCompat.Builder(
                    appContext, com.huixin.outbound.util.NotificationChannels.CHANNEL_ALERT)
                    .setSmallIcon(com.huixin.outbound.R.drawable.ic_phone)
                    .setContentTitle("客户请求人工接管")
                    .setContentText(detail)
                    .setStyle(new androidx.core.app.NotificationCompat.BigTextStyle().bigText(detail))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
                    .build();
            nm.notify(0x6402, n);
        } catch (Throwable error) {
            Logger.w(TAG, "post handoff notification failed", error);
        }
    }

    private void vibrateHandoffAlert() {
        try {
            android.os.Vibrator vibrator = (android.os.Vibrator) appContext.getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator != null) {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    vibrator.vibrate(android.os.VibrationEffect.createOneShot(350L,
                            android.os.VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    vibrator.vibrate(350L);
                }
            }
        } catch (SecurityException error) {
            Logger.w(TAG, "vibrate permission denied", error);
        }
    }

    // ---------------- 辅助 ----------------

    private String resolveMarker(String text) {
        return CallPostProcessor.checkSensitiveAndAlert(
                appContext, prefs, sensitiveWordFilter, listener, text)
                ? TranscriptLine.MARKER_SENSITIVE : markerDetector.detect(text);
    }

    private String resolveCustomerMarker(String text) {
        return markerDetector.detect(text);
    }

    private long relativeMs(long asrBeginMs) {
        long base = connectedAtMs > 0L ? connectedAtMs : System.currentTimeMillis();
        long elapsed = Math.max(0L, System.currentTimeMillis() - base);
        long candidate = (asrBeginMs > 0L && elapsed - asrBeginMs <= 3000L)
                ? Math.min(asrBeginMs, elapsed) : elapsed;
        if (candidate < lastTranscriptMs) {
            candidate = lastTranscriptMs;
        }
        lastTranscriptMs = candidate;
        return candidate;
    }

    private void notifyError(String message) {
        Logger.e(TAG, message);
        if (listener != null) {
            listener.onError(message);
        }
    }

    private static String messageOf(Throwable error) {
        return error == null || error.getMessage() == null ? "未知错误" : error.getMessage();
    }

    public boolean isCallActive() {
        return callActive;
    }

    private void abortNonHumanCall(com.huixin.outbound.service.ai.CallAnsweringDetector.Detection det,
                                   boolean speakBriefGoodbye) {
        synchronized (lock) {
            if (!callActive || nonHumanAbortArmed || det == null) {
                return;
            }
            nonHumanAbortArmed = true;
            nonHumanMissReason = det.reason;
            nonHumanInvalidNumber = det.kind
                    == com.huixin.outbound.service.ai.CallAnsweringDetector.Kind.CARRIER_INVALID_NUMBER;
            phoneAssistantActive = false;
        }
        openingCoordinator.reset();
        deferredMidSpeechAnswer = "";
        silenceFinalHangupArmed = false;
        Logger.i(TAG, "abort non-human call kind=" + det.kind + " reason=" + det.reason);
        BailianDuplexVoiceEngine eng = voiceEngine;
        if (eng != null) {
            eng.cancelAndFlushReply();
        }
        CallSession.get().updateIntentBanner(det.reason);
        CallSession.get().appendTranscript(new TranscriptLine(
                TranscriptLine.ROLE_SYSTEM, "识别为「" + det.reason + "」，按未接通结算并自动挂断",
                relativeMs(0L), TranscriptLine.MARKER_NONE));

        mainHandler.removeCallbacks(hangupRunnable);
        if (speakBriefGoodbye && eng != null) {
            eng.speakFixed("好，麻烦您转告一声，谢谢！");
            mainHandler.postDelayed(hangupRunnable, 1800L);
            silenceForceEndDeadlineMs = System.currentTimeMillis() + 3500L;
        } else {
            mainHandler.post(hangupRunnable);
            silenceForceEndDeadlineMs = System.currentTimeMillis() + 2000L;
        }
    }

    /** 上一通通话是否真正接通（供批量调度判定接通/未接）。 */
    public boolean wasLastCallConnected() {
        return lastCallConnected;
    }

    /** 上一通是否被识别为空号/停机等永久无效号码。 */
    public boolean wasLastCallInvalidNumber() {
        return lastCallInvalidNumber;
    }

    /** 上一通是否因模型/识别/额度致命异常被熔断终止。 */
    public boolean wasLastCallErrorAborted() {
        return lastCallErrorAborted;
    }

    /** 上一通通话的接通时长（秒）。 */
    public int getLastCallDurationSec() {
        return lastCallDurationSec;
    }

    /** 供服务层在通话接通后查询录音文件。 */
    public File getRecordingFile() {
        return recordingFile;
    }

    private static double computePcmRms(byte[] pcm16Le) {
        if (pcm16Le == null || pcm16Le.length < 2) {
            return 0.0d;
        }
        int samples = pcm16Le.length / 2;
        long sumSq = 0L;
        for (int i = 0; i < samples; i++) {
            short sample = (short) ((pcm16Le[i * 2 + 1] << 8) | (pcm16Le[i * 2] & 0xFF));
            sumSq += (long) sample * sample;
        }
        return Math.sqrt((double) sumSq / samples);
    }

    private void postIncomingCallbackAlert(String message) {
        long now = System.currentTimeMillis();
        if (now - lastIncomingAlertAtMs < 15_000L || appContext == null) {
            return;
        }
        lastIncomingAlertAtMs = now;
        try {
            com.huixin.outbound.util.NotificationChannels.ensure(appContext);
            android.app.NotificationManager mgr = (android.app.NotificationManager)
                    appContext.getSystemService(Context.NOTIFICATION_SERVICE);
            if (mgr == null) {
                return;
            }
            android.content.Intent launch = new android.content.Intent(
                    appContext, com.huixin.outbound.ui.main.MainActivity.class)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                            | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT;
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                flags |= android.app.PendingIntent.FLAG_IMMUTABLE;
            }
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(appContext, 0x6401, launch, flags);
            android.app.Notification n = new androidx.core.app.NotificationCompat.Builder(
                    appContext, com.huixin.outbound.util.NotificationChannels.CHANNEL_ALERT)
                    .setSmallIcon(com.huixin.outbound.R.drawable.ic_phone)
                    .setContentTitle("客户来电回拨提醒")
                    .setContentText((message == null || message.isEmpty()) ? "检测到目标手机来电，请在手机端接听" : message)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
                    .build();
            mgr.notify(0x6401, n);
        } catch (Throwable error) {
            Logger.w(TAG, "post incoming alert failed", error);
        }
    }
}
