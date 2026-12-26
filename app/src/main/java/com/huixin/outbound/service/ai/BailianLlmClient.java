package com.huixin.outbound.service.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 阿里云百炼对话大模型（OpenAI 兼容 SSE 流式）客户端。
 *
 * <p>实时外呼必须流式：边收 Token 边按标点切句喂给 TTS，从而压低首字语音延迟。
 */
public class BailianLlmClient {

    private static final String TAG = "BailianLlm";
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    /** 一条对话消息。 */
    public static final class Message {
        public final String role;
        public final String content;

        public Message(String role, String content) {
            this.role = role;
            this.content = content == null ? "" : content;
        }

        public static Message system(String content) {
            return new Message("system", content);
        }

        public static Message user(String content) {
            return new Message("user", content);
        }

        public static Message assistant(String content) {
            return new Message("assistant", content);
        }
    }

    /** 流式途中已向 TTS 输出部分内容后发生连接异常，严禁从头重放以免重复播报。 */
    public static final class StreamInterruptedException extends IllegalStateException {
        public final String partialText;

        StreamInterruptedException(String partialText, Throwable cause) {
            super(cause == null ? "流式输出中断" : ("流式输出中断: " + cause.getMessage()), cause);
            this.partialText = partialText == null ? "" : partialText;
        }
    }

    /** 流式回调。 */
    public interface Callback {
        void onToken(String delta);

        void onComplete(String fullText);

        void onError(Throwable error);
    }

    /** 流式请求句柄：支持取消，并允许内部重试时替换底层 Call。 */
    public static final class StreamHandle {
        private volatile Call call;
        private volatile boolean cancelled;

        void attach(Call newCall) {
            this.call = newCall;
            if (cancelled) {
                newCall.cancel();
            }
        }

        public void cancel() {
            cancelled = true;
            Call current = call;
            if (current != null && !current.isCanceled()) {
                current.cancel();
            }
        }

        public boolean isCancelled() {
            return cancelled;
        }
    }

    private static final int MAX_ATTEMPTS = 3;
    private static final long[] RETRY_BACKOFF_MS = {1000L, 2000L, 4000L};

    private final BailianConfig config;
    private final OkHttpClient httpClient;
    private final String chatUrlOverride;
    private final long[] retryBackoffMs;

    public BailianLlmClient(BailianConfig config, OkHttpClient httpClient) {
        this(config, httpClient, null, RETRY_BACKOFF_MS);
    }

    BailianLlmClient(BailianConfig config, OkHttpClient httpClient,
                     String chatUrlOverride, long[] retryBackoffMs) {
        this.config = config;
        this.httpClient = httpClient == null ? null
                : httpClient.newBuilder()
                        .readTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
                        .callTimeout(35, java.util.concurrent.TimeUnit.SECONDS)
                        .build();
        this.chatUrlOverride = chatUrlOverride;
        this.retryBackoffMs = (retryBackoffMs == null || retryBackoffMs.length == 0)
                ? RETRY_BACKOFF_MS : retryBackoffMs;
    }

    /**
     * 发起一次流式对话（429/5xx 自动退避重试）。
     *
     * @return 可用于取消的句柄
     */
    public StreamHandle stream(List<Message> messages, float temperature, int maxTokens, Callback callback) {
        String body = buildRequestBody(messages, temperature, maxTokens);
        StreamHandle handle = new StreamHandle();
        Request request;
        try {
            request = buildChatRequest(body, true);
        } catch (IllegalArgumentException error) {
            notifyError(callback, new IllegalStateException("百炼密钥或业务空间包含非法字符"));
            return handle;
        }
        AppExecutors.network().execute(() -> executeWithRetry(request, handle, callback));
        return handle;
    }

    private Request buildChatRequest(String body, boolean acceptSse) {
        String url = (chatUrlOverride != null && !chatUrlOverride.isEmpty())
                ? chatUrlOverride : config.chatCompletionsUrl();
        Request.Builder builder = new Request.Builder()
                .url(url)
                .addHeader("Authorization", config.authorizationHeader())
                .addHeader("Content-Type", "application/json");
        if (acceptSse) {
            builder.addHeader("Accept", "text/event-stream");
        }
        if (config.hasWorkspaceId()) {
            builder.addHeader("X-DashScope-WorkSpace", config.getWorkspaceId());
        }
        return builder.post(RequestBody.create(body, JSON)).build();
    }

    private void executeWithRetry(Request request, StreamHandle handle, Callback callback) {
        StringBuilder full = new StringBuilder();
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            if (handle.isCancelled()) {
                return;
            }
            if (full.length() > 0) {
                // 防御：已向客户流式吐字后禁止从头重放同一请求，以免重复播报
                notifyError(callback, new StreamInterruptedException(full.toString(), null));
                return;
            }
            Call call = httpClient.newCall(request);
            handle.attach(call);
            try (Response response = call.execute()) {
                if (isRetryable(response.code()) && full.length() == 0 && attempt < MAX_ATTEMPTS - 1) {
                    long delay = retryBackoffMs[Math.min(attempt, retryBackoffMs.length - 1)];
                    Logger.w(TAG, "llm http " + response.code() + ", retry in " + delay + "ms");
                    sleepQuietly(delay);
                    continue;
                }
                if (!response.isSuccessful()) {
                    String errorBody = response.body() == null ? "" : response.body().string();
                    notifyError(callback, new IllegalStateException("LLM HTTP " + response.code() + ": " + errorBody));
                    return;
                }
                ResponseBody responseBody = response.body();
                if (responseBody == null) {
                    notifyError(callback, new IllegalStateException("LLM 响应为空"));
                    return;
                }
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(responseBody.byteStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (handle.isCancelled() || call.isCanceled()) {
                            return;
                        }
                        String trimmed = line.trim();
                        if (trimmed.isEmpty() || !trimmed.startsWith("data:")) {
                            continue;
                        }
                        String data = trimmed.substring(5).trim();
                        if ("[DONE]".equals(data)) {
                            break;
                        }
                        String delta = extractDelta(data);
                        if (!delta.isEmpty()) {
                            full.append(delta);
                            if (callback != null) {
                                callback.onToken(delta);
                            }
                        }
                    }
                }
                if (callback != null && !handle.isCancelled()) {
                    callback.onComplete(full.toString());
                }
                return;
            } catch (Exception error) {
                if (handle.isCancelled() || call.isCanceled()) {
                    Logger.i(TAG, "llm stream cancelled");
                    return;
                }
                if (full.length() == 0 && attempt < MAX_ATTEMPTS - 1) {
                    long delay = retryBackoffMs[Math.min(attempt, retryBackoffMs.length - 1)];
                    Logger.w(TAG, "llm stream error before first token, retry in " + delay + "ms: "
                            + error.getMessage());
                    sleepQuietly(delay);
                    continue;
                }
                if (full.length() > 0) {
                    Logger.w(TAG, "llm stream interrupted after " + full.length()
                            + " chars, skip retry to avoid duplicate speech", error);
                    notifyError(callback, new StreamInterruptedException(full.toString(), error));
                    return;
                }
                Logger.e(TAG, "llm stream failed", error);
                notifyError(callback, error);
                return;
            }
        }
        notifyError(callback, new IllegalStateException("LLM 重试次数已用尽"));
    }

    private static boolean isRetryable(int code) {
        return code == 429 || code >= 500;
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private String extractDelta(String data) {
        try {
            JsonObject root = parseJsonObject(data);
            if (root == null) {
                return "";
            }
            JsonObject choice = firstChoice(root);
            if (choice == null) {
                return "";
            }
            JsonObject delta = getAsObject(choice, "delta");
            if (delta != null) {
                // 只取可播报正文；reasoning_content 属于推理内容，不可送入 TTS。
                return getAsString(delta, "content");
            }
            JsonObject message = getAsObject(choice, "message");
            return message == null ? "" : getAsString(message, "content");
        } catch (Exception error) {
            Logger.w(TAG, "parse sse chunk failed", error);
            return "";
        }
    }

    private String buildRequestBody(List<Message> messages, float temperature, int maxTokens) {
        return buildRequestBody(messages, temperature, maxTokens, true);
    }

    private String buildRequestBody(List<Message> messages, float temperature, int maxTokens, boolean stream) {
        try {
            JsonArray array = new JsonArray();
            List<Message> safe = messages == null ? new ArrayList<>() : messages;
            for (Message message : safe) {
                JsonObject item = new JsonObject();
                item.addProperty("role", message.role);
                item.addProperty("content", message.content);
                array.add(item);
            }
            JsonObject root = new JsonObject();
            root.addProperty("model", config.getLlmModel());
            root.add("messages", array);
            root.addProperty("stream", stream);
            root.addProperty("temperature", temperature);
            root.addProperty("max_tokens", maxTokens);
            if (temperature > 0.0f) {
                // 对话生成启用温和多样性采样并取消过强复读惩罚；不设 \n\n stop 避免偶发分段误截断半句。
                root.addProperty("top_p", 0.9);
                root.addProperty("frequency_penalty", 0.05);
            }
            // 关键：关闭推理（thinking）。实测 deepseek-v4.1-flash-1017 默认会把 max_tokens 全部消耗在
            // reasoning_content 上、content 为空，实时通话必须关闭推理才能拿到可播报文本。
            root.addProperty("enable_thinking", false);
            return root.toString();
        } catch (Exception error) {
            Logger.e(TAG, "build llm request failed", error);
            return "{}";
        }
    }

    private static void notifyError(Callback callback, Throwable error) {
        if (callback != null) {
            AppExecutors.runOnMain(() -> callback.onError(error));
        }
    }

    /** 非流式单轮调用（用于意图分类与挂断后质检，要求严格 JSON；429/5xx 自动重试）。 */
    public void complete(List<Message> messages, float temperature, int maxTokens, Callback callback) {
        executeComplete(messages, temperature, maxTokens, MAX_ATTEMPTS, callback);
    }

    /** 非流式单次探测调用（不重试，用于连通测试与密钥校验快速返回错误码）。 */
    public StreamHandle completeOnce(List<Message> messages, float temperature, int maxTokens, Callback callback) {
        return executeComplete(messages, temperature, maxTokens, 1, callback);
    }

    private StreamHandle executeComplete(List<Message> messages, float temperature, int maxTokens,
                                         int maxAttempts, Callback callback) {
        StreamHandle handle = new StreamHandle();
        String body = buildNonStreamRequestBody(messages, temperature, maxTokens);
        Request request;
        try {
            request = buildChatRequest(body, false);
        } catch (IllegalArgumentException error) {
            notifyError(callback, new IllegalStateException("百炼密钥或业务空间包含非法字符"));
            return handle;
        }
        AppExecutors.network().execute(() -> {
            for (int attempt = 0; attempt < maxAttempts; attempt++) {
                if (handle.isCancelled()) {
                    return;
                }
                Call call = httpClient.newCall(request);
                handle.attach(call);
                try (Response response = call.execute()) {
                    if (isRetryable(response.code()) && attempt < maxAttempts - 1) {
                        long delay = retryBackoffMs[Math.min(attempt, retryBackoffMs.length - 1)];
                        Logger.w(TAG, "llm complete http " + response.code() + ", retry in " + delay + "ms");
                        sleepQuietly(delay);
                        continue;
                    }
                    ResponseBody responseBody = response.body();
                    String text = responseBody == null ? "" : responseBody.string();
                    if (!response.isSuccessful()) {
                        notifyError(callback, new IllegalStateException("LLM HTTP " + response.code() + ": " + text));
                        return;
                    }
                    String content = extractMessageContent(text);
                    if (callback != null && !handle.isCancelled()) {
                        AppExecutors.runOnMain(() -> callback.onComplete(content));
                    }
                    return;
                } catch (Exception error) {
                    if (handle.isCancelled() || call.isCanceled()) {
                        return;
                    }
                    if (attempt < maxAttempts - 1) {
                        long delay = retryBackoffMs[Math.min(attempt, retryBackoffMs.length - 1)];
                        Logger.w(TAG, "llm complete error, retry in " + delay + "ms: " + error.getMessage());
                        sleepQuietly(delay);
                        continue;
                    }
                    Logger.e(TAG, "llm complete failed", error);
                    notifyError(callback, error);
                    return;
                }
            }
            notifyError(callback, new IllegalStateException("LLM 重试次数已用尽"));
        });
        return handle;
    }

    private String buildNonStreamRequestBody(List<Message> messages, float temperature, int maxTokens) {
        return buildRequestBody(messages, temperature, maxTokens, false);
    }

    private String extractMessageContent(String text) {
        try {
            JsonObject root = parseJsonObject(text);
            JsonObject choice = root == null ? null : firstChoice(root);
            JsonObject message = choice == null ? null : getAsObject(choice, "message");
            return message == null ? "" : getAsString(message, "content");
        } catch (Exception error) {
            Logger.w(TAG, "parse completion failed", error);
            return "";
        }
    }

    private static JsonObject parseJsonObject(String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        JsonElement el = JsonParser.parseString(json);
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    private static JsonObject firstChoice(JsonObject root) {
        JsonElement choicesEl = root.get("choices");
        if (choicesEl == null || !choicesEl.isJsonArray()) {
            return null;
        }
        JsonArray choices = choicesEl.getAsJsonArray();
        if (choices.size() == 0) {
            return null;
        }
        JsonElement first = choices.get(0);
        return first != null && first.isJsonObject() ? first.getAsJsonObject() : null;
    }

    private static JsonObject getAsObject(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    private static String getAsString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsString() : "";
    }
}
