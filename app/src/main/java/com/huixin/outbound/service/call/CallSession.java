package com.huixin.outbound.service.call;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 全局通话会话状态（单通实况）。
 *
 * <p>通话链路（USB/HFP/百炼）在后台线程写入，UI 通过 {@link #observe()} 订阅，
 * 从而实现实况页、底部导航「通话中」态与全局悬浮迷你条联动。
 */
public final class CallSession {

    public static final int STATE_IDLE = 0;
    public static final int STATE_DIALING = 1;
    public static final int STATE_RINGING = 2;
    public static final int STATE_CONNECTED = 3;
    public static final int STATE_ENDING = 4;

    private static volatile CallSession instance;

    private final MutableLiveData<Snapshot> snapshotLiveData = new MutableLiveData<>(Snapshot.idle());
    private final MutableLiveData<List<TranscriptLine>> transcriptLiveData =
            new MutableLiveData<>(Collections.emptyList());
    private final List<TranscriptLine> transcript = new ArrayList<>();
    private final Object lock = new Object();
    private volatile Snapshot latestSnapshot = Snapshot.idle();
    private long sessionSeq = 0L;

    private CallSession() {
    }

    public static CallSession get() {
        if (instance == null) {
            synchronized (CallSession.class) {
                if (instance == null) {
                    instance = new CallSession();
                }
            }
        }
        return instance;
    }

    /** 通话快照：不可变，UI 直接读取。 */
    public static final class Snapshot {
        public final int state;
        public final long recordId;
        public final long attemptId;
        public final long agentId;
        public final String agentName;
        public final String agentAvatar;
        public final long customerId;
        public final String customerName;
        public final String phone;
        public final long startedAtMs;
        public final long connectedAtMs;
        public final boolean humanTakeover;
        public final boolean aiSpeaking;
        public final boolean customerSpeaking;
        public final boolean muted;
        public final int stageIndex;
        public final int stageTotal;
        public final String stageName;
        public final String intentBanner;
        public final String statusText;

        Snapshot(int state, long recordId, long attemptId, long agentId, String agentName, String agentAvatar,
                 long customerId, String customerName, String phone, long startedAtMs, long connectedAtMs,
                 boolean humanTakeover, boolean aiSpeaking, boolean customerSpeaking, boolean muted,
                 int stageIndex, int stageTotal, String stageName, String intentBanner, String statusText) {
            this.state = state;
            this.recordId = recordId;
            this.attemptId = attemptId;
            this.agentId = agentId;
            this.agentName = agentName == null ? "" : agentName;
            this.agentAvatar = agentAvatar == null ? "" : agentAvatar;
            this.customerId = customerId;
            this.customerName = customerName == null ? "" : customerName;
            this.phone = phone == null ? "" : phone;
            this.startedAtMs = startedAtMs;
            this.connectedAtMs = connectedAtMs;
            this.humanTakeover = humanTakeover;
            this.aiSpeaking = aiSpeaking;
            this.customerSpeaking = customerSpeaking;
            this.muted = muted;
            this.stageIndex = stageIndex;
            this.stageTotal = stageTotal;
            this.stageName = stageName == null ? "" : stageName;
            this.intentBanner = intentBanner == null ? "" : intentBanner;
            this.statusText = statusText == null ? "" : statusText;
        }

        static Snapshot idle() {
            return new Snapshot(STATE_IDLE, 0L, 0L, 0L, "", "", 0L, "", "", 0L, 0L,
                    false, false, false, false, 0, 0, "", "", "");
        }

        public boolean isActive() {
            return state != STATE_IDLE;
        }

        public boolean isConnected() {
            return state == STATE_CONNECTED;
        }

        /** 已接通时长（秒）；未接通返回 0。 */
        public int durationSec(long nowMs) {
            if (connectedAtMs <= 0L) {
                return 0;
            }
            return (int) Math.max(0L, (nowMs - connectedAtMs) / 1000L);
        }
    }

    public LiveData<Snapshot> observe() {
        return snapshotLiveData;
    }

    /** 实时转写流：每新增一句都会通知订阅者（实况页据此刷新气泡）。 */
    public LiveData<List<TranscriptLine>> observeTranscript() {
        return transcriptLiveData;
    }

    private final MutableLiveData<long[]> metricsLiveData = new MutableLiveData<>(new long[]{0L, 0L, 0L});

    /** 通话运行详情：ASR 首结果 / LLM 首字 / TTS 首包延迟（毫秒）。 */
    public LiveData<long[]> observeMetrics() {
        return metricsLiveData;
    }

    public void updateMetrics(long asrFirstResultMs, long llmFirstTokenMs, long ttsFirstAudioMs) {
        synchronized (lock) {
            if (!latestSnapshot.isActive()) {
                return;
            }
            metricsLiveData.postValue(new long[]{asrFirstResultMs, llmFirstTokenMs, ttsFirstAudioMs});
        }
    }

    public Snapshot current() {
        return latestSnapshot;
    }

    public long sessionSeq() {
        synchronized (lock) {
            return sessionSeq;
        }
    }

    public List<TranscriptLine> transcript() {
        synchronized (lock) {
            return Collections.unmodifiableList(new ArrayList<>(transcript));
        }
    }

    /** 开始一通新呼叫。 */
    public void begin(long recordId, long attemptId, long agentId, String agentName, String agentAvatar,
                      long customerId, String customerName, String phone, int stageTotal) {
        long now = System.currentTimeMillis();
        synchronized (lock) {
            sessionSeq++;
            transcript.clear();
            latestSnapshot = new Snapshot(STATE_DIALING, recordId, attemptId, agentId, agentName, agentAvatar,
                    customerId, customerName, phone, now, 0L, false, false, false, false,
                    0, stageTotal, "", "", "正在拨号");
            transcriptLiveData.postValue(Collections.emptyList());
            metricsLiveData.postValue(new long[]{0L, 0L, 0L});
            snapshotLiveData.postValue(latestSnapshot);
        }
        Logger.i("CallSession", "session begin record=" + recordId + " attempt=" + attemptId);
    }

    public void updateState(int state, String statusText) {
        synchronized (lock) {
            Snapshot old = latestSnapshot;
            if (!old.isActive() || state == STATE_IDLE) {
                return;
            }
            long connectedAt = old.connectedAtMs;
            if (state == STATE_CONNECTED && connectedAt <= 0L) {
                connectedAt = System.currentTimeMillis();
            }
            latestSnapshot = new Snapshot(state, old.recordId, old.attemptId, old.agentId, old.agentName,
                    old.agentAvatar, old.customerId, old.customerName, old.phone, old.startedAtMs, connectedAt,
                    old.humanTakeover, old.aiSpeaking, old.customerSpeaking, old.muted,
                    old.stageIndex, old.stageTotal, old.stageName, old.intentBanner, statusText);
            snapshotLiveData.postValue(latestSnapshot);
        }
    }

    public void updateSpeaking(boolean aiSpeaking, boolean customerSpeaking) {
        synchronized (lock) {
            Snapshot old = latestSnapshot;
            if (!old.isActive() || (old.aiSpeaking == aiSpeaking && old.customerSpeaking == customerSpeaking)) {
                return;
            }
            latestSnapshot = new Snapshot(old.state, old.recordId, old.attemptId, old.agentId, old.agentName,
                    old.agentAvatar, old.customerId, old.customerName, old.phone, old.startedAtMs, old.connectedAtMs,
                    old.humanTakeover, aiSpeaking, customerSpeaking, old.muted,
                    old.stageIndex, old.stageTotal, old.stageName, old.intentBanner, old.statusText);
            snapshotLiveData.postValue(latestSnapshot);
        }
    }

    public void updateStage(int stageIndex, int stageTotal, String stageName) {
        synchronized (lock) {
            Snapshot old = latestSnapshot;
            if (!old.isActive()) {
                return;
            }
            latestSnapshot = new Snapshot(old.state, old.recordId, old.attemptId, old.agentId, old.agentName,
                    old.agentAvatar, old.customerId, old.customerName, old.phone, old.startedAtMs, old.connectedAtMs,
                    old.humanTakeover, old.aiSpeaking, old.customerSpeaking, old.muted,
                    stageIndex, stageTotal, stageName, old.intentBanner, old.statusText);
            snapshotLiveData.postValue(latestSnapshot);
        }
    }

    /** 全局意图拦截横幅；传空串隐藏。 */
    public void updateIntentBanner(String banner) {
        synchronized (lock) {
            Snapshot old = latestSnapshot;
            if (!old.isActive()) {
                return;
            }
            latestSnapshot = new Snapshot(old.state, old.recordId, old.attemptId, old.agentId, old.agentName,
                    old.agentAvatar, old.customerId, old.customerName, old.phone, old.startedAtMs, old.connectedAtMs,
                    old.humanTakeover, old.aiSpeaking, old.customerSpeaking, old.muted,
                    old.stageIndex, old.stageTotal, old.stageName, banner == null ? "" : banner, old.statusText);
            snapshotLiveData.postValue(latestSnapshot);
        }
    }

    public void setHumanTakeover(boolean takeover) {
        synchronized (lock) {
            Snapshot old = latestSnapshot;
            if (!old.isActive()) {
                return;
            }
            latestSnapshot = new Snapshot(old.state, old.recordId, old.attemptId, old.agentId, old.agentName,
                    old.agentAvatar, old.customerId, old.customerName, old.phone, old.startedAtMs, old.connectedAtMs,
                    takeover, false, false, old.muted,
                    old.stageIndex, old.stageTotal, old.stageName, old.intentBanner, old.statusText);
            snapshotLiveData.postValue(latestSnapshot);
        }
    }

    public void setMuted(boolean muted) {
        synchronized (lock) {
            Snapshot old = latestSnapshot;
            if (!old.isActive()) {
                return;
            }
            latestSnapshot = new Snapshot(old.state, old.recordId, old.attemptId, old.agentId, old.agentName,
                    old.agentAvatar, old.customerId, old.customerName, old.phone, old.startedAtMs, old.connectedAtMs,
                    old.humanTakeover, old.aiSpeaking, old.customerSpeaking, muted,
                    old.stageIndex, old.stageTotal, old.stageName, old.intentBanner, old.statusText);
            snapshotLiveData.postValue(latestSnapshot);
        }
    }

    public void appendTranscript(TranscriptLine line) {
        if (line == null) {
            return;
        }
        synchronized (lock) {
            if (!latestSnapshot.isActive()) {
                return;
            }
            transcript.add(line);
            transcriptLiveData.postValue(Collections.unmodifiableList(new ArrayList<>(transcript)));
        }
    }

    /** 思考期让渡时回滚尚未向客户出声的 AI 草稿与刚提交的客户末句，便于与续说合并。 */
    public void rollbackUnplayedCustomerTurn() {
        synchronized (lock) {
            if (!latestSnapshot.isActive() || transcript.isEmpty()) {
                return;
            }
            int idx = transcript.size() - 1;
            while (idx >= 0 && TranscriptLine.ROLE_AI.equals(transcript.get(idx).role)) {
                transcript.remove(idx);
                idx--;
            }
            if (idx >= 0 && TranscriptLine.ROLE_CUSTOMER.equals(transcript.get(idx).role)) {
                transcript.remove(idx);
            }
            transcriptLiveData.postValue(Collections.unmodifiableList(new ArrayList<>(transcript)));
        }
    }

    /** 仅当 AI 本轮 0ms 尚未出声即被取消时，撤回未播放的 AI 气泡而不误删客户刚说的话。 */
    public void rollbackUnplayedAiLinesOnly() {
        synchronized (lock) {
            if (!latestSnapshot.isActive() || transcript.isEmpty()) {
                return;
            }
            int idx = transcript.size() - 1;
            boolean removed = false;
            while (idx >= 0 && TranscriptLine.ROLE_AI.equals(transcript.get(idx).role)) {
                transcript.remove(idx);
                idx--;
                removed = true;
            }
            if (removed) {
                transcriptLiveData.postValue(Collections.unmodifiableList(new ArrayList<>(transcript)));
            }
        }
    }

    /** 通话结束：清空会话，UI 收到 IDLE 后隐藏迷你条。 */
    public void end() {
        final Snapshot prev;
        synchronized (lock) {
            prev = latestSnapshot;
            sessionSeq++;
            transcript.clear();
            latestSnapshot = Snapshot.idle();
            transcriptLiveData.postValue(Collections.emptyList());
            metricsLiveData.postValue(new long[]{0L, 0L, 0L});
            snapshotLiveData.postValue(latestSnapshot);
        }
        if (prev.isActive()) {
            Logger.i("CallSession", "session end prevRecord=" + prev.recordId
                    + " prevAttempt=" + prev.attemptId + " state=" + prev.state);
        }
    }
}
