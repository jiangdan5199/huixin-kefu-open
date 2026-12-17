package com.huixin.outbound.service.ai;

import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import org.json.JSONArray;
import org.json.JSONObject;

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

    public BailianLlmClient(BailianConfig config, OkHttpClient httpClient) {
        this.config = config;
        this.httpClient = httpClient;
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
        AppExecutors.io().execute(() -> executeWithRetry(request, handle, callback));
        return handle;
    }

    private Request buildChatRequest(String body, boolean acceptSse) {
        Request.Builder builder = new Request.Builder()
                .url(config.chatCompletionsUrl())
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
            Call call = httpClient.newCall(request);
            handle.attach(call);
            try (Response response = call.execute()) {
                if (isRetryable(response.code()) && attempt < MAX_ATTEMPTS - 1) {
                    long delay = RETRY_BACKOFF_MS[Math.min(attempt, RETRY_BACKOFF_MS.length - 1)];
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
                if (attempt < MAX_ATTEMPTS - 1) {
                    long delay = RETRY_BACKOFF_MS[Math.min(attempt, RETRY_BACKOFF_MS.length - 1)];
                    Logger.w(TAG, "llm stream error, retry in " + delay + "ms: " + error.getMessage());
                    sleepQuietly(delay);
                    continue;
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
            JSONObject root = new JSONObject(data);
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                return "";
            }
            JSONObject choice = choices.optJSONObject(0);
            if (choice == null) {
                return "";
            }
            JSONObject delta = choice.optJSONObject("delta");
            if (delta != null) {
                // 只取可播报正文；reasoning_content 属于推理内容，不可送入 TTS。
                return delta.optString("content", "");
            }
            JSONObject message = choice.optJSONObject("message");
            if (message != null) {
                return message.optString("content", "");
            }
            return "";
        } catch (Exception error) {
            Logger.w(TAG, "parse sse chunk failed", error);
            return "";
        }
    }

    private String buildRequestBody(List<Message> messages, float temperature, int maxTokens) {
        try {
            JSONArray array = new JSONArray();
            List<Message> safe = messages == null ? new ArrayList<>() : messages;
            for (Message message : safe) {
                JSONObject item = new JSONObject();
                item.put("role", message.role);
                item.put("content", message.content);
                array.put(item);
            }
            JSONObject root = new JSONObject();
            root.put("model", config.getLlmModel());
            root.put("messages", array);
            root.put("stream", true);
            root.put("temperature", temperature);
            root.put("max_tokens", maxTokens);
            if (temperature > 0.0f) {
                // 对话生成启用温和多样性采样并取消过强复读惩罚；JSON 分类与质检(temperature=0)保持确定性输出，也不加 \n\n 截断符。
                root.put("top_p", 0.9);
                root.put("frequency_penalty", 0.05);
                root.put("stop", new JSONArray().put("\n\n"));
            }
            // 关键：关闭推理（thinking）。实测 deepseek-v4.1-flash-1017 默认会把 max_tokens 全部消耗在
            // reasoning_content 上、content 为空，实时通话必须关闭推理才能拿到可播报文本。
            root.put("enable_thinking", false);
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
    public void completeOnce(List<Message> messages, float temperature, int maxTokens, Callback callback) {
        executeComplete(messages, temperature, maxTokens, 1, callback);
    }

    private void executeComplete(List<Message> messages, float temperature, int maxTokens,
                                 int maxAttempts, Callback callback) {
        String body = buildNonStreamRequestBody(messages, temperature, maxTokens);
        Request request;
        try {
            request = buildChatRequest(body, false);
        } catch (IllegalArgumentException error) {
            notifyError(callback, new IllegalStateException("百炼密钥或业务空间包含非法字符"));
            return;
        }
        AppExecutors.io().execute(() -> {
            for (int attempt = 0; attempt < maxAttempts; attempt++) {
                Call call = httpClient.newCall(request);
                try (Response response = call.execute()) {
                    if (isRetryable(response.code()) && attempt < maxAttempts - 1) {
                        long delay = RETRY_BACKOFF_MS[Math.min(attempt, RETRY_BACKOFF_MS.length - 1)];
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
                    if (callback != null) {
                        AppExecutors.runOnMain(() -> callback.onComplete(content));
                    }
                    return;
                } catch (Exception error) {
                    if (attempt < maxAttempts - 1) {
                        long delay = RETRY_BACKOFF_MS[Math.min(attempt, RETRY_BACKOFF_MS.length - 1)];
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
    }

    private String buildNonStreamRequestBody(List<Message> messages, float temperature, int maxTokens) {
        String body = buildRequestBody(messages, temperature, maxTokens);
        try {
            JSONObject root = new JSONObject(body);
            root.put("stream", false);
            return root.toString();
        } catch (Exception error) {
            return body;
        }
    }

    private String extractMessageContent(String text) {
        try {
            JSONObject root = new JSONObject(text);
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                return "";
            }
            JSONObject choice = choices.optJSONObject(0);
            if (choice == null) {
                return "";
            }
            JSONObject message = choice.optJSONObject("message");
            return message == null ? "" : message.optString("content", "");
        } catch (Exception error) {
            Logger.w(TAG, "parse completion failed", error);
            return "";
        }
    }
}
