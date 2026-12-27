package com.huixin.outbound.service.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * 阿里云百炼实时语音合成（qwen-audio / CosyVoice）双向流式客户端。
 *
 * <p>每轮回复使用全新的 32 位 task_id：run-task → 多次 continue-task → finish-task 必须共享同一 task_id。
 * 连接可跨轮复用；服务端 23 秒空闲会主动断开，因此 OkHttp 侧配置 15s 心跳保活。
 *
 * <p>打断（Barge-in）时直接关闭当前连接以立即停止音频下发，下一轮自动重连。
 */
public class BailianTtsClient {

    private static final String TAG = "BailianTts";
    /** 阿里云百炼 instruction 硬上限（汉字按 2 计、其余按 1 计，最多 100）。 */
    public static final int MAX_INSTRUCTION_UNITS = 100;
    /** 队列内的「结束本轮」标记。 */
    private static final String END_ROUND_MARKER = "__END_ROUND__";

    /** 百炼词/字级时间戳单元（来自 sentence-begin/sentence-end 的 words 字段）。 */
    public static final class WordTimestamp {
        public final String text;
        public final int beginIndex;
        public final int endIndex;
        public final long beginTimeMs;
        public final long endTimeMs;

        public WordTimestamp(String text, int beginIndex, int endIndex, long beginTimeMs, long endTimeMs) {
            this.text = text == null ? "" : text;
            this.beginIndex = Math.max(0, beginIndex);
            this.endIndex = Math.max(this.beginIndex, endIndex);
            this.beginTimeMs = Math.max(0L, beginTimeMs);
            this.endTimeMs = Math.max(this.beginTimeMs, endTimeMs);
        }
    }

    /** 合成回调。 */
    public interface Listener {
        void onRoundStarted(String taskId);

        /** 一段 8kHz/16kHz 16-bit 单声道 PCM。 */
        void onAudio(byte[] pcm);

        /** 带轮次编号的音频回调，供语音引擎过滤旧轮次迟到音频帧。 */
        default void onAudio(byte[] pcm, long roundGen) {
            onAudio(pcm);
        }

        void onSentenceBegin(String text);

        default void onSentenceBegin(String text, long streamOffsetMs, long roundGen) {
            onSentenceBegin(text);
        }

        void onSentenceEnd(String text);

        default void onSentenceEnd(String text, long streamOffsetMs, List<WordTimestamp> words, long roundGen) {
            onSentenceEnd(text);
        }

        void onRoundFinished();

        void onError(String message);
    }

    private final BailianConfig config;
    private final OkHttpClient httpClient;
    private final Listener listener;
    private final Object lock = new Object();

    private volatile WebSocket webSocket;
    private volatile WebSocket connectingSocket;
    private volatile boolean connected;
    private volatile WebSocket standbySocket;
    private volatile WebSocket standbyConnectingSocket;
    private volatile boolean standbyConnected;
    private volatile boolean standbyEnabled = true;
    private volatile boolean roundActive;
    private volatile boolean taskStarted;
    private volatile boolean closed;
    private volatile String taskId;
    private volatile long roundGen;
    private volatile long roundAudioBytes;
    private long nextLocalRoundGen = 1L;
    private volatile String voiceOverride;
    private volatile String instructionOverride;
    private volatile float roundRate = 1.0f;
    private volatile float roundPitch = 1.0f;
    private volatile String roundInstruction = "";
    private volatile int callSeed = generateRandomSeed();
    private volatile int roundSeed = callSeed;
    private volatile List<String> pendingChunks = new ArrayList<>();
    private final List<String> roundChunksReplay = new ArrayList<>();
    private volatile boolean roundEnded;
    private volatile boolean roundRetried;
    private final java.util.concurrent.atomic.AtomicLong totalCharsSent = new java.util.concurrent.atomic.AtomicLong(0L);

    public BailianTtsClient(BailianConfig config, OkHttpClient httpClient, Listener listener) {
        this.config = config;
        this.httpClient = httpClient;
        this.listener = listener;
    }

    public long getTotalCharsSent() {
        return totalCharsSent.get();
    }

    public void resetUsageStats() {
        totalCharsSent.set(0L);
    }

    /** 按当前通话智能体覆写音色与人设韵律指令（空串表示沿用默认配置）。 */
    public void setVoiceProfile(String voiceId, String personaInstruction) {
        this.voiceOverride = voiceId == null ? "" : voiceId.trim();
        this.instructionOverride = personaInstruction == null ? "" : personaInstruction.trim();
    }

    private static int generateRandomSeed() {
        return java.util.concurrent.ThreadLocalRandom.current().nextInt(1, 65536);
    }

    /** 为新的一通电话生成并锁定固定合成 seed，避免每轮音色与韵律随机漂移。 */
    public int resetCallSeed() {
        int next = generateRandomSeed();
        this.callSeed = next;
        this.roundSeed = next;
        return next;
    }

    /** 显式同步通话级固定 seed（用于同音色听众短音或单测固定对照）。 */
    public void setCallSeed(int seed) {
        int clamped = Math.max(0, Math.min(65535, seed));
        this.callSeed = clamped;
        this.roundSeed = clamped;
    }

    public int getCallSeed() {
        return callSeed;
    }

    /** 设置本轮韵律策略（rate / pitch / 场景微调），整通电话沿用固定 callSeed。 */
    public void setRoundProsody(float rate, float pitch, String sceneInstruction) {
        this.roundRate = Math.max(0.5f, Math.min(2.0f, rate));
        this.roundPitch = Math.max(0.5f, Math.min(2.0f, pitch));
        this.roundInstruction = sceneInstruction == null ? "" : sceneInstruction.trim();
        this.roundSeed = this.callSeed;
    }

    /** 是否启用双连接热备（默认开启；单测可关闭以便精确断言单连接生命周期）。 */
    void setStandbyEnabled(boolean enabled) {
        this.standbyEnabled = enabled;
    }

    /** 建立长连接（可多次调用，幂等）。 */
    public void connect() {
        Request request;
        synchronized (lock) {
            if (closed) {
                return;
            }
            if (connected || connectingSocket != null) {
                connectStandbyLocked();
                return;
            }
            if (standbySocket != null && standbyConnected) {
                webSocket = standbySocket;
                connected = true;
                standbySocket = null;
                standbyConnected = false;
                connectStandbyLocked();
                return;
            }
            request = buildWsRequestLocked();
            if (request == null) {
                return;
            }
            connectingSocket = httpClient.newWebSocket(request, new TtsWebSocketListener(false));
        }
    }

    private void connectStandbyLocked() {
        if (!standbyEnabled || closed || standbyConnected || standbyConnectingSocket != null || standbySocket != null) {
            return;
        }
        Request request = buildWsRequestQuietly();
        if (request != null) {
            standbyConnectingSocket = httpClient.newWebSocket(request, new TtsWebSocketListener(true));
        }
    }

    private Request buildWsRequestLocked() {
        try {
            return buildWsRequest();
        } catch (IllegalArgumentException error) {
            Logger.e(TAG, "invalid tts request config", error);
            if (listener != null) {
                listener.onError("TTS 配置包含非法字符，请检查百炼密钥与空间设置");
            }
            return null;
        }
    }

    private Request buildWsRequestQuietly() {
        try {
            return buildWsRequest();
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    private Request buildWsRequest() {
        Request.Builder builder = new Request.Builder()
                .url(config.websocketUrl())
                .addHeader("Authorization", config.authorizationHeader())
                .addHeader("user-agent", "HuixinOutbound/2.0 (Android)");
        if (config.hasWorkspaceId()) {
            builder.addHeader("X-DashScope-WorkSpace", config.getWorkspaceId());
        }
        return builder.build();
    }

    /**
     * 播报一轮文本（内部已由 {@link TtsTextSanitizer} 切分好的短句列表）。
     */
    public void speak(List<String> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            if (listener != null) {
                listener.onRoundFinished();
            }
            return;
        }
        beginRound();
        for (String chunk : chunks) {
            appendChunk(chunk);
        }
        endRound();
    }

    /** 开启新一轮合成（每轮使用全新 task_id；若主连接失效则优先无感晋升热备连接）。 */
    public void beginRound() {
        long gen;
        synchronized (lock) {
            gen = ++nextLocalRoundGen;
        }
        beginRound(gen);
    }

    /** 开启指定轮次编号的新一轮合成，用于与引擎/音频通道保持严格轮次隔离。 */
    public void beginRound(long expectedRoundGen) {
        WebSocket socketToSend = null;
        boolean needConnect = false;
        synchronized (lock) {
            if (closed) {
                roundActive = false;
                taskStarted = false;
                return;
            }
            roundActive = true;
            taskStarted = false;
            roundGen = expectedRoundGen;
            roundAudioBytes = 0L;
            roundEnded = false;
            roundRetried = false;
            roundChunksReplay.clear();
            if (expectedRoundGen >= nextLocalRoundGen) {
                nextLocalRoundGen = expectedRoundGen + 1L;
            }
            taskId = UUID.randomUUID().toString().replace("-", "");
            pendingChunks = new ArrayList<>();
            if (webSocket != null && connected) {
                socketToSend = webSocket;
            } else if (standbySocket != null && standbyConnected) {
                webSocket = standbySocket;
                connected = true;
                standbySocket = null;
                standbyConnected = false;
                socketToSend = webSocket;
                Logger.i(TAG, "promoted hot-standby tts socket for new round");
                connectStandbyLocked();
            } else {
                needConnect = true;
            }
        }
        if (needConnect) {
            if (standbyEnabled) {
                TurnMetrics.noteTtsReconnect();
            }
            connect();
            return;
        }
        if (!socketToSend.send(buildRunTask())) {
            handleSendFailure(socketToSend, null);
        }
    }

    /** 向当前轮追加一个短句（支持 LLM 流式边出边播）。 */
    public void appendChunk(String chunk) {
        if (chunk == null || chunk.trim().isEmpty()) {
            return;
        }
        String trimmed = chunk.trim();
        WebSocket socket;
        boolean ready;
        synchronized (lock) {
            if (closed || !roundActive) {
                return;
            }
            roundChunksReplay.add(chunk);
            socket = webSocket;
            ready = socket != null && connected && taskStarted;
            if (!ready) {
                pendingChunks.add(chunk);
                return;
            }
        }
        if (socket.send(buildContinueTask(chunk))) {
            totalCharsSent.addAndGet(trimmed.length());
        } else {
            handleSendFailure(socket, chunk);
        }
    }

    /** 结束当前轮（必须调用，否则语音数据可能不完整）。 */
    public void endRound() {
        if (!roundActive) {
            return;
        }
        WebSocket socket;
        boolean ready;
        synchronized (lock) {
            roundEnded = true;
            socket = webSocket;
            ready = socket != null && connected && taskStarted;
            if (!ready) {
                if (!pendingChunks.contains(END_ROUND_MARKER)) {
                    pendingChunks.add(END_ROUND_MARKER);
                }
                return;
            }
        }
        if (!socket.send(buildFinishTask())) {
            handleSendFailure(socket, END_ROUND_MARKER);
        }
    }

    private void handleSendFailure(WebSocket failedSocket, String retryToken) {
        boolean needConnect = false;
        WebSocket promoted = null;
        synchronized (lock) {
            if (webSocket == failedSocket) {
                webSocket = null;
                connected = false;
                taskStarted = false;
            }
            if (roundActive) {
                if (retryToken != null) {
                    pendingChunks.add(retryToken);
                }
                if (standbySocket != null && standbyConnected) {
                    webSocket = standbySocket;
                    connected = true;
                    standbySocket = null;
                    standbyConnected = false;
                    promoted = webSocket;
                    connectStandbyLocked();
                } else {
                    needConnect = true;
                }
            }
        }
        if (promoted != null) {
            Logger.i(TAG, "promoted hot-standby tts socket after send failure");
            if (!promoted.send(buildRunTask())) {
                handleSendFailure(promoted, null);
            }
        } else if (needConnect) {
            if (standbyEnabled) {
                TurnMetrics.noteTtsReconnect();
            }
            connect();
        }
    }

    /**
     * 停止当前轮播报。仅当存在在途任务（roundActive）时关闭主连接并立即晋升热备连接；
     * 空闲健康连接予以保留以便下一轮复用，免去重复 TCP/TLS/WS 握手。
     */
    public void cancelRound() {
        WebSocket socket = null;
        WebSocket pending = null;
        boolean hadActiveRound;
        synchronized (lock) {
            hadActiveRound = roundActive;
            roundActive = false;
            taskStarted = false;
            roundGen = 0L;
            roundEnded = false;
            roundRetried = false;
            roundChunksReplay.clear();
            pendingChunks = new ArrayList<>();
            if (hadActiveRound) {
                socket = webSocket;
                webSocket = null;
                pending = connectingSocket;
                connectingSocket = null;
                connected = false;
                taskId = null;
                if (standbySocket != null && standbyConnected) {
                    webSocket = standbySocket;
                    connected = true;
                    standbySocket = null;
                    standbyConnected = false;
                    Logger.i(TAG, "barge-in switched immediately to standby tts socket");
                    connectStandbyLocked();
                }
            }
        }
        if (!hadActiveRound) {
            Logger.i(TAG, "tts round cleared, idle socket kept");
            return;
        }
        if (socket != null) {
            socket.close(1000, "round cancelled");
        }
        if (pending != null && pending != socket) {
            pending.close(1000, "round cancelled");
        }
        Logger.i(TAG, "tts round cancelled, socket closed");
    }

    public void close() {
        WebSocket socket;
        WebSocket pending;
        WebSocket standby;
        WebSocket standbyPending;
        synchronized (lock) {
            closed = true;
            roundActive = false;
            taskStarted = false;
            socket = webSocket;
            webSocket = null;
            pending = connectingSocket;
            connectingSocket = null;
            connected = false;
            standby = standbySocket;
            standbySocket = null;
            standbyPending = standbyConnectingSocket;
            standbyConnectingSocket = null;
            standbyConnected = false;
            pendingChunks = new ArrayList<>();
        }
        closeQuietly(socket, "client close");
        closeQuietly(pending != socket ? pending : null, "client close");
        closeQuietly(standby, "client close");
        closeQuietly(standbyPending != standby ? standbyPending : null, "client close");
    }

    private static void closeQuietly(WebSocket ws, String reason) {
        if (ws != null) {
            ws.close(1000, reason);
        }
    }

    public boolean isRoundActive() {
        return roundActive;
    }

    private String buildRunTask() {
        try {
            JsonObject header = new JsonObject();
            header.addProperty("action", "run-task");
            header.addProperty("task_id", taskId);
            header.addProperty("streaming", "duplex");

            JsonObject parameters = new JsonObject();
            parameters.addProperty("text_type", "PlainText");
            String activeVoice = voiceOverride != null && !voiceOverride.isEmpty()
                    ? voiceOverride : config.getTtsVoice();
            parameters.addProperty("voice", activeVoice);
            parameters.addProperty("format", "pcm");
            parameters.addProperty("sample_rate", config.getTtsSampleRate());
            parameters.addProperty("volume", 55);
            parameters.addProperty("rate", roundRate);
            parameters.addProperty("pitch", roundPitch);
            parameters.addProperty("seed", roundSeed);
            if (!TtsVoiceCatalog.isCosyVoiceModel(config.getTtsModel())) {
                JsonArray langHints = new JsonArray();
                langHints.add("zh");
                parameters.add("language_hints", langHints);
            }
            parameters.addProperty("enable_markdown_filter", true);
            parameters.addProperty("word_timestamp_enabled", true);
            String baseInstr = instructionOverride != null && !instructionOverride.isEmpty()
                    ? instructionOverride : config.getTtsInstruction();
            String combinedInstr = combineInstructions(baseInstr, roundInstruction);
            if (!combinedInstr.isEmpty()) {
                parameters.addProperty("instruction", combinedInstr);
            }

            JsonObject payload = new JsonObject();
            payload.addProperty("task_group", "audio");
            payload.addProperty("task", "tts");
            payload.addProperty("function", "SpeechSynthesizer");
            payload.addProperty("model", config.getTtsModel());
            payload.add("parameters", parameters);
            payload.add("input", new JsonObject());

            JsonObject root = new JsonObject();
            root.add("header", header);
            root.add("payload", payload);
            return root.toString();
        } catch (Exception error) {
            Logger.e(TAG, "build tts run-task failed", error);
            return "{}";
        }
    }

    private String buildContinueTask(String text) {
        try {
            JsonObject header = new JsonObject();
            header.addProperty("action", "continue-task");
            header.addProperty("task_id", taskId);
            header.addProperty("streaming", "duplex");
            JsonObject input = new JsonObject();
            input.addProperty("text", text);
            JsonObject payload = new JsonObject();
            payload.add("input", input);
            JsonObject root = new JsonObject();
            root.add("header", header);
            root.add("payload", payload);
            return root.toString();
        } catch (Exception error) {
            Logger.e(TAG, "build continue-task failed", error);
            return "{}";
        }
    }

    private String buildFinishTask() {
        try {
            JsonObject header = new JsonObject();
            header.addProperty("action", "finish-task");
            header.addProperty("task_id", taskId);
            header.addProperty("streaming", "duplex");
            JsonObject payload = new JsonObject();
            payload.add("input", new JsonObject());
            JsonObject root = new JsonObject();
            root.add("header", header);
            root.add("payload", payload);
            return root.toString();
        } catch (Exception error) {
            Logger.e(TAG, "build tts finish-task failed", error);
            return "{}";
        }
    }

    private void sendPendingChunksAndMarkStarted(WebSocket socket) {
        while (true) {
            List<String> chunks;
            synchronized (lock) {
                if (closed || !roundActive || socket != webSocket) {
                    return;
                }
                if (pendingChunks.isEmpty()) {
                    taskStarted = true;
                    return;
                }
                chunks = new ArrayList<>(pendingChunks);
                pendingChunks = new ArrayList<>();
            }
            boolean finishAfter = false;
            for (String chunk : chunks) {
                if (!roundActive || closed) {
                    return;
                }
                if (END_ROUND_MARKER.equals(chunk)) {
                    finishAfter = true;
                    continue;
                }
                if (socket.send(buildContinueTask(chunk))) {
                    totalCharsSent.addAndGet(chunk.trim().length());
                } else {
                    handleSendFailure(socket, chunk);
                    return;
                }
            }
            if (finishAfter && !socket.send(buildFinishTask())) {
                handleSendFailure(socket, END_ROUND_MARKER);
                return;
            }
        }
    }

    private boolean isActiveSocket(WebSocket socket) {
        synchronized (lock) {
            return socket != null && (socket == webSocket || socket == connectingSocket);
        }
    }

    void attachSocketsForTest(WebSocket primary, WebSocket standby) {
        synchronized (lock) {
            this.webSocket = primary;
            this.connected = primary != null;
            this.standbySocket = standby;
            this.standbyConnected = standby != null;
        }
    }

    void setRoundActiveForTest(String testTaskId, boolean started) {
        synchronized (lock) {
            this.roundActive = true;
            this.taskId = testTaskId;
            this.taskStarted = started;
        }
    }

    boolean hasActiveSocketForTest() {
        synchronized (lock) {
            return webSocket != null && connected;
        }
    }

    void deliverTextEventForTest(String json) {
        handleTextEvent(json);
    }

    String buildRunTaskJsonForTest() {
        return buildRunTask();
    }

    private final class TtsWebSocketListener extends WebSocketListener {

        private final boolean isStandbyRole;

        TtsWebSocketListener(boolean isStandbyRole) {
            this.isStandbyRole = isStandbyRole;
        }

        @Override
        public void onOpen(WebSocket socket, Response response) {
            boolean sendRunTask = false;
            synchronized (lock) {
                if (closed) {
                    socket.close(1000, "closed");
                    return;
                }
                if (isStandbyRole) {
                    if (socket != standbyConnectingSocket) {
                        socket.close(1000, "stale standby");
                        return;
                    }
                    standbyConnectingSocket = null;
                    if (webSocket == null && !connected) {
                        webSocket = socket;
                        connected = true;
                        sendRunTask = roundActive;
                        connectStandbyLocked();
                    } else {
                        standbySocket = socket;
                        standbyConnected = true;
                    }
                } else {
                    if (socket != connectingSocket) {
                        if (socket != webSocket) {
                            socket.close(1000, "stale socket");
                        }
                        return;
                    }
                    connectingSocket = null;
                    webSocket = socket;
                    connected = true;
                    sendRunTask = roundActive;
                    connectStandbyLocked();
                }
            }
            Logger.i(TAG, isStandbyRole ? "tts standby socket opened" : "tts socket opened");
            if (sendRunTask && !socket.send(buildRunTask())) {
                handleSendFailure(socket, null);
            }
        }

        @Override
        public void onMessage(WebSocket socket, String text) {
            if (!isActiveSocket(socket)) {
                return;
            }
            handleTextEvent(text);
        }

        @Override
        public void onMessage(WebSocket socket, ByteString bytes) {
            final long activeGen;
            synchronized (lock) {
                if (!isActiveSocket(socket) || !roundActive || bytes == null) {
                    return;
                }
                activeGen = roundGen;
            }
            byte[] pcm = bytes.toByteArray();
            if (pcm.length <= 0) {
                return;
            }
            synchronized (lock) {
                if (activeGen != roundGen || !roundActive) {
                    return;
                }
                roundAudioBytes += pcm.length;
            }
            if (listener != null) {
                listener.onAudio(pcm, activeGen);
            }
        }

        @Override
        public void onClosing(WebSocket socket, int code, String reason) {
            Logger.i(TAG, "tts closing: " + code + " " + reason);
            socket.close(1000, null);
        }

        @Override
        public void onClosed(WebSocket socket, int code, String reason) {
            boolean notifyFinished = false;
            synchronized (lock) {
                if (socket == standbySocket || socket == standbyConnectingSocket) {
                    if (socket == standbyConnectingSocket) standbyConnectingSocket = null;
                    if (socket == standbySocket) {
                        standbySocket = null;
                        standbyConnected = false;
                    }
                    return;
                }
                if (socket != webSocket && socket != connectingSocket) {
                    return;
                }
                if (socket == connectingSocket) connectingSocket = null;
                if (socket == webSocket) {
                    webSocket = null;
                    connected = false;
                }
                taskStarted = false;
                if (roundActive) {
                    roundActive = false;
                    notifyFinished = true;
                }
            }
            if (notifyFinished && listener != null) {
                listener.onRoundFinished();
            }
        }

        @Override
        public void onFailure(WebSocket socket, Throwable error, Response response) {
            boolean active;
            boolean notifyFinished = false;
            synchronized (lock) {
                if (socket == standbySocket || socket == standbyConnectingSocket) {
                    if (socket == standbyConnectingSocket) standbyConnectingSocket = null;
                    if (socket == standbySocket) {
                        standbySocket = null;
                        standbyConnected = false;
                    }
                    return;
                }
                active = (socket == webSocket || socket == connectingSocket);
                if (socket == connectingSocket) connectingSocket = null;
                if (socket == webSocket) {
                    webSocket = null;
                    connected = false;
                }
                if (active) {
                    taskStarted = false;
                }
                if (active && roundActive) {
                    roundActive = false;
                    notifyFinished = true;
                }
            }
            if (!active) {
                return;
            }
            Logger.e(TAG, "tts socket failure: " + (error == null ? "unknown" : error.getMessage()));
            if (listener != null) {
                listener.onError(error == null ? "语音合成连接异常" : error.getMessage());
            }
            if (notifyFinished && listener != null) {
                listener.onRoundFinished();
            }
        }
    }

    private void handleTextEvent(String text) {
        try {
            JsonObject root = parseObject(text);
            JsonObject header = root == null ? null : optObject(root, "header");
            if (header == null) {
                return;
            }
            String event = optString(header, "event", "");
            String eventTaskId = optString(header, "task_id", "");
            String activeTaskId = taskId;
            if (!eventTaskId.isEmpty() && (activeTaskId == null || !eventTaskId.equals(activeTaskId))) {
                Logger.i(TAG, "ignore stale tts event " + event + " task=" + eventTaskId);
                return;
            }
            switch (event) {
                case "task-started":
                    Logger.i(TAG, "tts task-started");
                    WebSocket socket = webSocket;
                    if (socket != null) {
                        sendPendingChunksAndMarkStarted(socket);
                    } else {
                        synchronized (lock) {
                            if (!closed && roundActive) {
                                taskStarted = true;
                            }
                        }
                    }
                    if (listener != null && taskStarted) {
                        listener.onRoundStarted(taskId);
                    }
                    break;
                case "sentence-begin":
                    notifySentence(root, true);
                    break;
                case "sentence-end":
                    notifySentence(root, false);
                    break;
                case "task-finished":
                    Logger.i(TAG, "tts task-finished");
                    taskStarted = false;
                    if (roundActive) {
                        roundActive = false;
                        if (listener != null) {
                            listener.onRoundFinished();
                        }
                    }
                    break;
                case "task-failed":
                    String message = optString(header, "error_message", "语音合成任务失败");
                    Logger.e(TAG, "tts task-failed: " + message);
                    if (tryRetryAfterTaskFailedLocked()) {
                        return;
                    }
                    boolean wasActive = roundActive;
                    taskStarted = false;
                    roundActive = false;
                    if (wasActive && listener != null) {
                        listener.onError(message);
                        listener.onRoundFinished();
                    }
                    break;
                default:
                    break;
            }
        } catch (Exception error) {
            Logger.w(TAG, "parse tts event failed", error);
        }
    }

    /**
     * 仅在「尚未收到任何音频字节且本轮未重试过」时尝试无感单次重建 TTS 任务，
     * 防止偶发瞬时握手失败导致客户听到长静默，同时绝不重播已发声片段。
     */
    private boolean tryRetryAfterTaskFailedLocked() {
        WebSocket failedSocket = null;
        WebSocket promoted = null;
        boolean needConnect = false;
        synchronized (lock) {
            if (!roundActive || roundRetried || roundAudioBytes > 0L || roundChunksReplay.isEmpty()) {
                return false;
            }
            roundRetried = true;
            taskStarted = false;
            taskId = UUID.randomUUID().toString().replace("-", "");
            failedSocket = webSocket;
            webSocket = null;
            connected = false;
            pendingChunks = new ArrayList<>(roundChunksReplay);
            if (roundEnded) {
                pendingChunks.add(END_ROUND_MARKER);
            }
            if (standbySocket != null && standbyConnected) {
                webSocket = standbySocket;
                connected = true;
                standbySocket = null;
                standbyConnected = false;
                promoted = webSocket;
                connectStandbyLocked();
            } else {
                needConnect = true;
            }
        }
        Logger.w(TAG, "tts task-failed before first audio, retrying round once");
        closeQuietly(failedSocket, "retry after task-failed");
        if (promoted != null) {
            if (!promoted.send(buildRunTask())) {
                handleSendFailure(promoted, null);
            }
        } else if (needConnect) {
            if (standbyEnabled) {
                TurnMetrics.noteTtsReconnect();
            }
            connect();
        }
        return true;
    }

    /** 计算百炼 instruction 加权长度：汉字按 2 单位计算，其余字符按 1 单位计算。 */
    static int weightedInstructionUnits(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int units = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            units += Character.isIdeographic(cp) ? 2 : 1;
            i += Character.charCount(cp);
        }
        return units;
    }

    /** 将字符串按优雅停顿标点裁剪到百炼加权预算以内，避免被服务端硬截断后丢失尾部控制提示。 */
    static String trimToUnitBudget(String text, int maxUnits) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty() || maxUnits <= 0) {
            return "";
        }
        if (weightedInstructionUnits(trimmed) <= maxUnits) {
            return trimmed;
        }
        int units = 0;
        int endIdx = 0;
        int lastPunctEnd = -1;
        for (int i = 0; i < trimmed.length(); ) {
            int cp = trimmed.codePointAt(i);
            int nextUnits = units + (Character.isIdeographic(cp) ? 2 : 1);
            if (nextUnits > maxUnits) {
                break;
            }
            units = nextUnits;
            int charLen = Character.charCount(cp);
            endIdx = i + charLen;
            if (cp == '。' || cp == '，' || cp == '；' || cp == '、'
                    || cp == '！' || cp == '？' || cp == '：'
                    || cp == '.' || cp == ',' || cp == ';') {
                lastPunctEnd = endIdx;
            }
            i = endIdx;
        }
        if (lastPunctEnd >= Math.max(4, endIdx / 2)) {
            return trimmed.substring(0, lastPunctEnd).trim();
        }
        return trimmed.substring(0, endIdx).trim();
    }

    /** 合并声线人设与场景指令，并严格控制在百炼 100 单位上限内，优先保全本轮场景语气指令。 */
    static String combineInstructions(String baseInstr, String sceneInstr) {
        String base = baseInstr == null ? "" : baseInstr.trim();
        String scene = sceneInstr == null ? "" : sceneInstr.trim();
        if (base.isEmpty()) {
            return trimToUnitBudget(scene, MAX_INSTRUCTION_UNITS);
        }
        if (scene.isEmpty()) {
            return trimToUnitBudget(base, MAX_INSTRUCTION_UNITS);
        }
        String merged = base + " " + scene;
        if (weightedInstructionUnits(merged) <= MAX_INSTRUCTION_UNITS) {
            return merged;
        }
        String boundedScene = trimToUnitBudget(scene, 42);
        int sceneUnits = weightedInstructionUnits(boundedScene);
        int remainingForBase = Math.max(0, MAX_INSTRUCTION_UNITS - sceneUnits - 1);
        String boundedBase = trimToUnitBudget(base, remainingForBase);
        if (boundedBase.isEmpty()) {
            return boundedScene;
        }
        if (boundedScene.isEmpty()) {
            return boundedBase;
        }
        return boundedBase + " " + boundedScene;
    }

    private long currentAudioOffsetMs() {
        int rate = (config == null || config.getTtsSampleRate() <= 0) ? 8000 : config.getTtsSampleRate();
        long bytes;
        synchronized (lock) {
            bytes = roundAudioBytes;
        }
        return (bytes * 1000L) / (rate * 2L);
    }

    private void notifySentence(JsonObject root, boolean begin) {
        JsonObject payload = optObject(root, "payload");
        if (payload == null || listener == null) {
            return;
        }
        JsonObject output = optObject(payload, "output");
        JsonObject sentence = output == null ? null : optObject(output, "sentence");
        String text = sentence == null ? "" : optString(sentence, "text", "");
        if (text.isEmpty() && output != null) {
            text = optString(output, "original_text", "");
        }
        long streamOffsetMs = currentAudioOffsetMs();
        long currentGen = roundGen;
        if (currentGen == 0L && roundActive) {
            currentGen = nextLocalRoundGen;
        }
        if (begin) {
            listener.onSentenceBegin(text, streamOffsetMs, currentGen);
        } else {
            List<WordTimestamp> words = parseWords(sentence);
            if (!words.isEmpty()) {
                Logger.i(TAG, "tts sentence-end audioMs=" + streamOffsetMs + " words=" + words.size());
            } else {
                Logger.i(TAG, "tts sentence-end audioMs=" + streamOffsetMs + " len=" + text.length());
            }
            listener.onSentenceEnd(text, streamOffsetMs, words, currentGen);
        }
    }

    private static List<WordTimestamp> parseWords(JsonObject sentence) {
        if (sentence == null) {
            return Collections.emptyList();
        }
        JsonElement wordsEl = sentence.get("words");
        if (wordsEl == null || !wordsEl.isJsonArray()) {
            return Collections.emptyList();
        }
        JsonArray array = wordsEl.getAsJsonArray();
        if (array.size() == 0) {
            return Collections.emptyList();
        }
        List<WordTimestamp> words = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JsonElement el = array.get(i);
            if (el == null || !el.isJsonObject()) {
                continue;
            }
            JsonObject item = el.getAsJsonObject();
            words.add(new WordTimestamp(
                    optString(item, "text", ""),
                    optInt(item, "begin_index", 0),
                    optInt(item, "end_index", 0),
                    optLong(item, "begin_time", 0L),
                    optLong(item, "end_time", 0L)));
        }
        return words;
    }

    private static JsonObject parseObject(String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        JsonElement el = JsonParser.parseString(json);
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    private static JsonObject optObject(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    private static String optString(JsonObject obj, String key, String fallback) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsString() : fallback;
    }

    private static int optInt(JsonObject obj, String key, int fallback) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsInt() : fallback;
    }

    private static long optLong(JsonObject obj, String key, long fallback) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsLong() : fallback;
    }
}
