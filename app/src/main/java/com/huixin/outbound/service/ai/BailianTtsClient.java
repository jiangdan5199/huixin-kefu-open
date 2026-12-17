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

    /** 建立长连接（可多次调用，幂等）。 */
    public void connect() {
        synchronized (lock) {
            if (closed || connected || connectingSocket != null) {
                return;
            }
            Request request;
            try {
                Request.Builder builder = new Request.Builder()
                        .url(config.websocketUrl())
                        .addHeader("Authorization", config.authorizationHeader())
                        .addHeader("user-agent", "HuixinOutbound/2.0 (Android)");
                if (config.hasWorkspaceId()) {
                    builder.addHeader("X-DashScope-WorkSpace", config.getWorkspaceId());
                }
                request = builder.build();
            } catch (IllegalArgumentException error) {
                Logger.e(TAG, "invalid tts request config", error);
                if (listener != null) {
                    listener.onError("TTS 配置包含非法字符，请检查百炼密钥与空间设置");
                }
                return;
            }
            connectingSocket = httpClient.newWebSocket(request, new TtsWebSocketListener());
        }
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

    /** 开启新一轮合成（每轮使用全新 task_id）。 */
    public void beginRound() {
        WebSocket socketToSend = null;
        synchronized (lock) {
            roundActive = true;
            taskStarted = false;
            taskId = UUID.randomUUID().toString().replace("-", "");
            pendingChunks = new ArrayList<>();
            if (webSocket != null && connected) {
                socketToSend = webSocket;
            }
        }
        if (socketToSend == null) {
            connect();
            return;
        }
        if (!socketToSend.send(buildRunTask())) {
            synchronized (lock) {
                if (webSocket == socketToSend) {
                    webSocket = null;
                    connected = false;
                }
            }
            connect();
        }
    }

    /** 向当前轮追加一个短句（支持 LLM 流式边出边播）。 */
    public void appendChunk(String chunk) {
        if (chunk == null || chunk.trim().isEmpty() || !roundActive) {
            return;
        }
        WebSocket socket = webSocket;
        if (socket != null && connected && taskStarted) {
            socket.send(buildContinueTask(chunk));
            return;
        }
        synchronized (lock) {
            pendingChunks.add(chunk);
        }
    }

    /** 结束当前轮（必须调用，否则语音数据可能不完整）。 */
    public void endRound() {
        if (!roundActive) {
            return;
        }
        WebSocket socket = webSocket;
        if (socket != null && connected && taskStarted) {
            socket.send(buildFinishTask());
            return;
        }
        synchronized (lock) {
            if (!pendingChunks.contains(END_ROUND_MARKER)) {
                pendingChunks.add(END_ROUND_MARKER);
            }
        }
    }

    /**
     * 停止当前轮播报。仅当确实存在在途任务（roundActive）时关闭连接；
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
        synchronized (lock) {
            closed = true;
            roundActive = false;
            taskStarted = false;
            socket = webSocket;
            webSocket = null;
            pending = connectingSocket;
            connectingSocket = null;
            connected = false;
            pendingChunks = new ArrayList<>();
        }
        if (socket != null) {
            socket.close(1000, "client close");
        }
        if (pending != null && pending != socket) {
            pending.close(1000, "client close");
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

    private final class TtsWebSocketListener extends WebSocketListener {

        @Override
        public void onOpen(WebSocket socket, Response response) {
            boolean sendRunTask;
            synchronized (lock) {
                if (closed || socket != connectingSocket) {
                    if (socket != webSocket) {
                        socket.close(1000, "stale socket");
                    }
                    return;
                }
                connectingSocket = null;
                webSocket = socket;
                connected = true;
                sendRunTask = roundActive;
            }
            Logger.i(TAG, "tts socket opened");
            if (sendRunTask) {
                socket.send(buildRunTask());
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
                if (socket != webSocket && socket != connectingSocket) {
                    return;
                }
                if (socket == connectingSocket) {
                    connectingSocket = null;
                }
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
                active = (socket == webSocket || socket == connectingSocket);
                if (socket == connectingSocket) {
                    connectingSocket = null;
                }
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
            if (!eventTaskId.isEmpty() && activeTaskId != null && !eventTaskId.equals(activeTaskId)) {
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
                    taskStarted = false;
                    roundActive = false;
                    if (listener != null) {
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
