package com.huixin.outbound.service.ai;

import com.huixin.outbound.util.Logger;

import org.json.JSONObject;

import java.util.ArrayList;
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
    /** 队列内的「结束本轮」标记。 */
    private static final String END_ROUND_MARKER = "__END_ROUND__";

    /** 合成回调。 */
    public interface Listener {
        void onRoundStarted(String taskId);

        /** 一段 8kHz/16kHz 16-bit 单声道 PCM。 */
        void onAudio(byte[] pcm);

        void onSentenceBegin(String text);

        void onSentenceEnd(String text);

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
    private volatile String voiceOverride;
    private volatile String instructionOverride;
    private volatile float roundRate = 1.0f;
    private volatile float roundPitch = 1.0f;
    private volatile String roundInstruction = "";
    private volatile int roundSeed = 0;
    private volatile List<String> pendingChunks = new ArrayList<>();

    public BailianTtsClient(BailianConfig config, OkHttpClient httpClient, Listener listener) {
        this.config = config;
        this.httpClient = httpClient;
        this.listener = listener;
    }

    /** 按当前通话智能体覆写音色与人设韵律指令（空串表示沿用默认配置）。 */
    public void setVoiceProfile(String voiceId, String personaInstruction) {
        this.voiceOverride = voiceId == null ? "" : voiceId.trim();
        this.instructionOverride = personaInstruction == null ? "" : personaInstruction.trim();
    }

    /** 设置本轮韵律策略（rate / pitch / 语气附加提示），每轮合成自动带入随机 seed。 */
    public void setRoundProsody(float rate, float pitch, String sceneInstruction) {
        this.roundRate = Math.max(0.5f, Math.min(2.0f, rate));
        this.roundPitch = Math.max(0.5f, Math.min(2.0f, pitch));
        this.roundInstruction = sceneInstruction == null ? "" : sceneInstruction.trim();
        this.roundSeed = java.util.concurrent.ThreadLocalRandom.current().nextInt(0, 65536);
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
        WebSocket socketToSend = null;
        boolean needConnect = false;
        synchronized (lock) {
            roundActive = true;
            taskStarted = false;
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
            TurnMetrics.noteTtsReconnect();
            connect();
            return;
        }
        if (!socketToSend.send(buildRunTask())) {
            handleSendFailure(socketToSend, null);
        }
    }

    /** 向当前轮追加一个短句（支持 LLM 流式边出边播）。 */
    public void appendChunk(String chunk) {
        if (chunk == null || chunk.trim().isEmpty() || !roundActive) {
            return;
        }
        WebSocket socket;
        boolean ready;
        synchronized (lock) {
            socket = webSocket;
            ready = socket != null && connected && taskStarted;
            if (!ready) {
                pendingChunks.add(chunk);
                return;
            }
        }
        if (!socket.send(buildContinueTask(chunk))) {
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
            TurnMetrics.noteTtsReconnect();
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
            JSONObject header = new JSONObject();
            header.put("action", "run-task");
            header.put("task_id", taskId);
            header.put("streaming", "duplex");

            JSONObject parameters = new JSONObject();
            parameters.put("text_type", "PlainText");
            String activeVoice = voiceOverride != null && !voiceOverride.isEmpty()
                    ? voiceOverride : config.getTtsVoice();
            parameters.put("voice", activeVoice);
            parameters.put("format", "pcm");
            parameters.put("sample_rate", config.getTtsSampleRate());
            parameters.put("volume", 55);
            parameters.put("rate", roundRate);
            parameters.put("pitch", roundPitch);
            parameters.put("seed", roundSeed);
            parameters.put("language_hints", new org.json.JSONArray().put("zh"));
            parameters.put("enable_markdown_filter", true);
            String baseInstr = instructionOverride != null && !instructionOverride.isEmpty()
                    ? instructionOverride : config.getTtsInstruction();
            String combinedInstr = combineInstructions(baseInstr, roundInstruction);
            if (!combinedInstr.isEmpty()) {
                parameters.put("instruction", combinedInstr);
            }

            JSONObject payload = new JSONObject();
            payload.put("task_group", "audio");
            payload.put("task", "tts");
            payload.put("function", "SpeechSynthesizer");
            payload.put("model", config.getTtsModel());
            payload.put("parameters", parameters);
            payload.put("input", new JSONObject());

            JSONObject root = new JSONObject();
            root.put("header", header);
            root.put("payload", payload);
            return root.toString();
        } catch (Exception error) {
            Logger.e(TAG, "build tts run-task failed", error);
            return "{}";
        }
    }

    private String buildContinueTask(String text) {
        try {
            JSONObject header = new JSONObject();
            header.put("action", "continue-task");
            header.put("task_id", taskId);
            header.put("streaming", "duplex");
            JSONObject input = new JSONObject();
            input.put("text", text);
            JSONObject payload = new JSONObject();
            payload.put("input", input);
            JSONObject root = new JSONObject();
            root.put("header", header);
            root.put("payload", payload);
            return root.toString();
        } catch (Exception error) {
            Logger.e(TAG, "build continue-task failed", error);
            return "{}";
        }
    }

    private String buildFinishTask() {
        try {
            JSONObject header = new JSONObject();
            header.put("action", "finish-task");
            header.put("task_id", taskId);
            header.put("streaming", "duplex");
            JSONObject payload = new JSONObject();
            payload.put("input", new JSONObject());
            JSONObject root = new JSONObject();
            root.put("header", header);
            root.put("payload", payload);
            return root.toString();
        } catch (Exception error) {
            Logger.e(TAG, "build tts finish-task failed", error);
            return "{}";
        }
    }

    private void sendPendingChunks(WebSocket socket) {
        List<String> chunks;
        boolean finishAfter = false;
        synchronized (lock) {
            chunks = new ArrayList<>(pendingChunks);
            pendingChunks = new ArrayList<>();
        }
        for (String chunk : chunks) {
            if (!roundActive) {
                return;
            }
            if (END_ROUND_MARKER.equals(chunk)) {
                finishAfter = true;
                continue;
            }
            socket.send(buildContinueTask(chunk));
        }
        if (finishAfter) {
            socket.send(buildFinishTask());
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
            if (!isActiveSocket(socket) || !roundActive || bytes == null) {
                return;
            }
            byte[] pcm = bytes.toByteArray();
            if (pcm.length > 0 && listener != null) {
                listener.onAudio(pcm);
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
            JSONObject root = new JSONObject(text);
            JSONObject header = root.optJSONObject("header");
            if (header == null) {
                return;
            }
            String event = header.optString("event");
            String eventTaskId = header.optString("task_id", "");
            String activeTaskId = taskId;
            if (!eventTaskId.isEmpty() && (activeTaskId == null || !eventTaskId.equals(activeTaskId))) {
                Logger.i(TAG, "ignore stale tts event " + event + " task=" + eventTaskId);
                return;
            }
            switch (event) {
                case "task-started":
                    Logger.i(TAG, "tts task-started");
                    taskStarted = true;
                    if (listener != null) {
                        listener.onRoundStarted(taskId);
                    }
                    WebSocket socket = webSocket;
                    if (socket != null) {
                        sendPendingChunks(socket);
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
                    String message = header.optString("error_message", "语音合成任务失败");
                    Logger.e(TAG, "tts task-failed: " + message);
                    boolean wasActive = roundActive;
                    taskStarted = false;
                    roundActive = false;
                    if (wasActive && listener != null) {
                        listener.onError(message);
                    }
                    break;
                default:
                    break;
            }
        } catch (Exception error) {
            Logger.w(TAG, "parse tts event failed", error);
        }
    }

    static String combineInstructions(String baseInstr, String sceneInstr) {
        String base = baseInstr == null ? "" : baseInstr.trim();
        String scene = sceneInstr == null ? "" : sceneInstr.trim();
        if (base.isEmpty()) return scene;
        if (scene.isEmpty()) return base;
        return base + " " + scene;
    }

    private void notifySentence(JSONObject root, boolean begin) {
        JSONObject payload = root.optJSONObject("payload");
        if (payload == null || listener == null) {
            return;
        }
        JSONObject output = payload.optJSONObject("output");
        JSONObject sentence = output == null ? null : output.optJSONObject("sentence");
        String text = sentence == null ? "" : sentence.optString("text", "");
        if (begin) {
            listener.onSentenceBegin(text);
        } else {
            listener.onSentenceEnd(text);
        }
    }
}
