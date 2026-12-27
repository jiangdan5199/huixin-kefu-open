package com.huixin.outbound.service.ai;

import com.huixin.outbound.util.Logger;

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * 阿里云百炼实时语音识别（Paraformer / fun-asr 系列）WebSocket 客户端。
 *
 * <p>流程：建连 → run-task → task-started → 持续推送 20ms 二进制 PCM →
 * 接收 result-generated → finish-task → task-finished。
 *
 * <p>弱网兜底：OkHttp 15s 心跳；断连后按 1s → 2s → 4s 指数退避重连，
 * 并把最近 300ms 的音频帧暂存环形队列用于补发。
 */
public class BailianAsrClient {

    private static final String TAG = "BailianAsr";
    private static final int MAX_RECONNECT_ATTEMPTS = 5;
    private static final long[] BACKOFF_MS = {1000L, 2000L, 4000L, 4000L, 4000L};
    /** 断线补发环形队列：保留最近约 300ms 的 20ms 帧。 */
    private static final int RING_FRAME_CAPACITY = 15;

    /** 识别回调。 */
    public interface Listener {
        void onStarted();

        /** 增量识别文本（未断句）。 */
        void onPartial(String text);

        /** 完整句子（已断句）。 */
        void onFinal(String text, long beginMs, long endMs);

        void onError(String message);

        void onClosed();
    }

    private final BailianConfig config;
    private final Listener listener;
    private final OkHttpClient httpClient;
    private final Deque<byte[]> pendingFrames = new ArrayDeque<>();
    private final Object lock = new Object();
    private volatile android.os.Handler reconnectHandler;
    private final Runnable reconnectRunnable = this::connect;

    private volatile WebSocket webSocket;
    private volatile WebSocket connectingSocket;
    private volatile boolean taskStarted;
    private volatile boolean closed;
    private volatile int reconnectAttempts;
    private volatile String taskId;
    private volatile int maxSentenceSilenceMs = 700;
    /** 首帧音频真正发上当前 ASR 流的时间原点（供 sentence.end_time 转墙钟时间）。 */
    private volatile long streamOriginWallMs;
    private long activeAsrStartedAtMs;
    private long accumulatedAsrMs;

    public BailianAsrClient(BailianConfig config, OkHttpClient httpClient, Listener listener) {
        this.config = config;
        this.httpClient = httpClient;
        this.listener = listener;
    }

    public void setMaxSentenceSilenceMs(int ms) {
        this.maxSentenceSilenceMs = Math.max(200, Math.min(6000, ms));
    }

    /** 建立连接并开启识别任务。 */
    public void start() {
        cancelPendingReconnect();
        synchronized (lock) {
            closed = false;
            reconnectAttempts = 0;
            activeAsrStartedAtMs = 0L;
            accumulatedAsrMs = 0L;
        }
        connect();
    }

    private void connect() {
        Request request;
        synchronized (lock) {
            if (closed) {
                return;
            }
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
                Logger.e(TAG, "invalid asr request config", error);
                closed = true;
                if (listener != null) {
                    listener.onError("ASR 配置包含非法字符，请检查百炼密钥与空间设置");
                }
                return;
            }
            taskId = UUID.randomUUID().toString().replace("-", "");
            taskStarted = false;
            streamOriginWallMs = 0L;
            WebSocket prev = connectingSocket;
            connectingSocket = httpClient.newWebSocket(request, new AsrWebSocketListener());
            if (prev != null) {
                prev.close(1000, "superseded");
            }
        }
    }

    /** 推送一帧下行音频（8kHz/16kHz 16-bit 单声道 PCM）。 */
    public void sendAudio(byte[] pcmFrame) {
        if (pcmFrame == null || pcmFrame.length == 0) {
            return;
        }
        synchronized (lock) {
            if (pendingFrames.size() >= RING_FRAME_CAPACITY) {
                pendingFrames.pollFirst();
            }
            pendingFrames.offerLast(pcmFrame);
        }
        WebSocket socket = webSocket;
        if (socket == null || !taskStarted) {
            return;
        }
        if (socket.send(ByteString.of(pcmFrame)) && streamOriginWallMs == 0L) {
            streamOriginWallMs = TurnMetrics.elapsedNowMs();
        }
    }

    /** 通知服务端结束本次识别任务。 */
    public void finishTask() {
        WebSocket socket = webSocket;
        if (socket == null || !taskStarted) {
            return;
        }
        socket.send(buildFinishTask());
    }

    public void stop() {
        WebSocket socket;
        WebSocket pending;
        synchronized (lock) {
            closed = true;
            cancelPendingReconnect();
            pauseAsrClockLocked();
            socket = webSocket;
            webSocket = null;
            pending = connectingSocket;
            connectingSocket = null;
            taskId = null;
            taskStarted = false;
            streamOriginWallMs = 0L;
            pendingFrames.clear();
        }
        if (socket != null) {
            socket.close(1000, "client stop");
        }
        if (pending != null && pending != socket) {
            pending.close(1000, "client stop");
        }
    }

    public int getActiveAsrSeconds() {
        synchronized (lock) {
            long total = accumulatedAsrMs;
            if (activeAsrStartedAtMs > 0L) {
                total += Math.max(0L, System.currentTimeMillis() - activeAsrStartedAtMs);
            }
            return total <= 0L ? 0 : (int) Math.ceil(total / 1000.0d);
        }
    }

    private void startAsrClockLocked() {
        if (activeAsrStartedAtMs <= 0L) {
            activeAsrStartedAtMs = System.currentTimeMillis();
        }
    }

    private void pauseAsrClockLocked() {
        if (activeAsrStartedAtMs > 0L) {
            accumulatedAsrMs += Math.max(0L, System.currentTimeMillis() - activeAsrStartedAtMs);
            activeAsrStartedAtMs = 0L;
        }
    }

    public boolean isTaskStarted() {
        return taskStarted;
    }

    public long getStreamOriginWallMs() {
        return streamOriginWallMs;
    }

    private String buildRunTask() {
        try {
            JSONObject header = new JSONObject();
            header.put("action", "run-task");
            header.put("task_id", taskId);
            header.put("streaming", "duplex");

            JSONObject parameters = new JSONObject();
            parameters.put("format", "pcm");
            parameters.put("sample_rate", config.getAsrSampleRate());
            parameters.put("language_hints", new org.json.JSONArray().put("zh"));
            parameters.put("max_sentence_silence", maxSentenceSilenceMs);
            parameters.put("multi_threshold_mode_enabled", true);
            parameters.put("speech_noise_threshold", 0.35);
            parameters.put("heartbeat", true);
            parameters.put("punctuation_prediction_enabled", true);

            JSONObject payload = new JSONObject();
            payload.put("task_group", "audio");
            payload.put("task", "asr");
            payload.put("function", "recognition");
            payload.put("model", config.getAsrModel());
            payload.put("parameters", parameters);
            payload.put("input", new JSONObject());

            JSONObject root = new JSONObject();
            root.put("header", header);
            root.put("payload", payload);
            return root.toString();
        } catch (Exception error) {
            Logger.e(TAG, "build run-task failed", error);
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
            Logger.e(TAG, "build finish-task failed", error);
            return "{}";
        }
    }

    private void flushPendingFrames(WebSocket socket) {
        synchronized (lock) {
            for (byte[] frame : pendingFrames) {
                if (socket.send(ByteString.of(frame)) && streamOriginWallMs == 0L) {
                    streamOriginWallMs = TurnMetrics.elapsedNowMs();
                }
            }
        }
    }

    private void cancelPendingReconnect() {
        android.os.Handler h = reconnectHandler;
        if (h != null) {
            h.removeCallbacks(reconnectRunnable);
        }
    }

    private void scheduleReconnect() {
        if (closed || reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
            if (listener != null) {
                listener.onError("语音识别连接中断，重连失败");
            }
            return;
        }
        long delay = BACKOFF_MS[Math.min(reconnectAttempts, BACKOFF_MS.length - 1)];
        reconnectAttempts++;
        Logger.w(TAG, "asr reconnect in " + delay + "ms (attempt " + reconnectAttempts + ")");
        android.os.Handler h = reconnectHandler;
        if (h == null) {
            try {
                h = new android.os.Handler(android.os.Looper.getMainLooper());
                reconnectHandler = h;
            } catch (RuntimeException ignored) {
                h = null;
            }
        }
        if (h != null) {
            h.removeCallbacks(reconnectRunnable);
            h.postDelayed(reconnectRunnable, delay);
        }
    }

    private final class AsrWebSocketListener extends WebSocketListener {

        @Override
        public void onOpen(WebSocket socket, Response response) {
            synchronized (lock) {
                if (closed || (connectingSocket != null && socket != connectingSocket)) {
                    socket.close(1000, "closed or stale before open");
                    return;
                }
                connectingSocket = null;
                webSocket = socket;
            }
            Logger.i(TAG, "asr socket opened");
            socket.send(buildRunTask());
        }

        @Override
        public void onMessage(WebSocket socket, String text) {
            handleTextEvent(socket, text);
        }

        @Override
        public void onClosing(WebSocket socket, int code, String reason) {
            Logger.i(TAG, "asr closing: " + code + " " + reason);
            socket.close(1000, null);
        }

        @Override
        public void onClosed(WebSocket socket, int code, String reason) {
            boolean shouldReconnect;
            synchronized (lock) {
                if (socket == connectingSocket) {
                    connectingSocket = null;
                }
                if (socket != webSocket) {
                    return;
                }
                pauseAsrClockLocked();
                taskStarted = false;
                webSocket = null;
                shouldReconnect = !closed;
            }
            if (listener != null) {
                listener.onClosed();
            }
            if (shouldReconnect) {
                scheduleReconnect();
            }
        }

        @Override
        public void onFailure(WebSocket socket, Throwable error, Response response) {
            synchronized (lock) {
                if (socket == connectingSocket) {
                    connectingSocket = null;
                } else if (webSocket != null && socket != webSocket) {
                    return;
                }
                pauseAsrClockLocked();
                taskStarted = false;
                if (socket == webSocket) {
                    webSocket = null;
                }
            }
            int code = response == null ? 0 : response.code();
            String msg = error == null ? (code > 0 ? "HTTP " + code : "unknown") : error.getMessage();
            Logger.e(TAG, "asr socket failure code=" + code + ": " + msg);
            if (code == 401 || code == 403 || BailianKeyVerifier.isAuthOrQuotaError(msg)) {
                closed = true;
                if (listener != null) {
                    listener.onError("ASR 鉴权或额度异常（HTTP " + code + "）：" + msg);
                    listener.onClosed();
                }
                return;
            }
            if (closed) {
                if (listener != null) {
                    listener.onClosed();
                }
                return;
            }
            scheduleReconnect();
        }
    }

    private void handleTextEvent(WebSocket socket, String text) {
        if (socket != webSocket) {
            return;
        }
        try {
            JSONObject root = new JSONObject(text);
            JSONObject header = root.optJSONObject("header");
            if (header == null) {
                return;
            }
            String event = header.optString("event");
            String eventTaskId = header.optString("task_id", "");
            if (!eventTaskId.isEmpty() && taskId != null && !eventTaskId.equals(taskId)) {
                return;
            }
            switch (event) {
                case "task-started":
                    synchronized (lock) {
                        taskStarted = true;
                        reconnectAttempts = 0;
                        startAsrClockLocked();
                    }
                    Logger.i(TAG, "asr task-started");
                    flushPendingFrames(socket);
                    if (listener != null) {
                        listener.onStarted();
                    }
                    break;
                case "result-generated":
                    handleResult(root);
                    break;
                case "task-failed":
                    String message = header.optString("error_message", "识别任务失败");
                    String errCode = header.optString("error_code", "");
                    Logger.e(TAG, "asr task-failed code=" + errCode + " msg=" + message);
                    synchronized (lock) {
                        pauseAsrClockLocked();
                        taskStarted = false;
                    }
                    if (BailianKeyVerifier.isAuthOrQuotaError(errCode + " " + message)) {
                        closed = true;
                        socket.close(1000, "asr auth/quota failed");
                        if (listener != null) {
                            listener.onError("ASR 鉴权或额度异常：" + message);
                        }
                    } else if (!closed) {
                        socket.close(1000, "asr task-failed");
                    } else if (listener != null) {
                        listener.onError(message);
                    }
                    break;
                case "task-finished":
                    Logger.i(TAG, "asr task-finished");
                    boolean midCallFinish;
                    synchronized (lock) {
                        pauseAsrClockLocked();
                        taskStarted = false;
                        midCallFinish = !closed;
                        if (midCallFinish && socket == webSocket) {
                            webSocket = null;
                        }
                    }
                    if (midCallFinish) {
                        socket.close(1000, "asr mid-call task finished");
                        scheduleReconnect();
                    }
                    break;
                default:
                    break;
            }
        } catch (Exception error) {
            Logger.w(TAG, "parse asr event failed", error);
        }
    }

    private void handleResult(JSONObject root) {
        JSONObject payload = root.optJSONObject("payload");
        if (payload == null) {
            return;
        }
        JSONObject output = payload.optJSONObject("output");
        if (output == null) {
            return;
        }
        JSONObject sentence = output.optJSONObject("sentence");
        if (sentence == null) {
            return;
        }
        String text = sentence.optString("text", "").trim();
        if (text.isEmpty()) {
            return;
        }
        boolean sentenceEnd = sentence.optBoolean("sentence_end", false);
        long beginMs = sentence.optLong("begin_time", 0L);
        long endMs = sentence.optLong("end_time", 0L);
        if (listener == null) {
            return;
        }
        if (sentenceEnd) {
            listener.onFinal(text, beginMs, endMs);
        } else {
            listener.onPartial(text);
        }
    }

    private static final class SharedHttpClientHolder {
        private static final OkHttpClient INSTANCE = new OkHttpClient.Builder()
                .pingInterval(15, TimeUnit.SECONDS)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(true)
                .build();
    }

    /** 获取全局共享、带心跳与连接池复用的 OkHttp 客户端单例。 */
    public static OkHttpClient defaultHttpClient() {
        return SharedHttpClientHolder.INSTANCE;
    }
}
