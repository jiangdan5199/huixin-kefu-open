package com.huixin.outbound.service.ai;

import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * 百炼三链路连通性与延迟实测（系统配置 → AI 模型与语音引擎 → 接口测速）。
 *
 * <p>逐项真实发起请求并计时：LLM 发一次极短非流式请求；ASR / TTS 建立 WebSocket 并等待
 * task-started。任何一项失败都会给出服务端返回的错误信息，不伪造指标。
 */
public class BailianConnectivityTester {

    private static final String TAG = "ConnTester";
    private static final long TIMEOUT_SEC = 12L;
    private static final OkHttpClient SHARED_CLIENT = BailianAsrClient.defaultHttpClient();

    /** 单项结果。 */
    public static final class Item {
        public final String name;
        public final boolean ok;
        public final long costMs;
        public final String detail;

        Item(String name, boolean ok, long costMs, String detail) {
            this.name = name;
            this.ok = ok;
            this.costMs = costMs;
            this.detail = detail == null ? "" : detail;
        }
    }

    /** 整体结果。 */
    public static final class Result {
        public final List<Item> items;

        Result(List<Item> items) {
            this.items = items;
        }

        public boolean allOk() {
            for (Item item : items) {
                if (!item.ok) {
                    return false;
                }
            }
            return true;
        }

        public String summary() {
            StringBuilder builder = new StringBuilder();
            for (Item item : items) {
                if (builder.length() > 0) {
                    builder.append('\n');
                }
                builder.append(item.name).append("：");
                if (item.ok) {
                    builder.append("可用 ").append(item.costMs).append("ms");
                } else {
                    builder.append("不可用（").append(item.detail).append("）");
                }
            }
            return builder.toString();
        }
    }

    public interface Callback {
        void onResult(Result result);
    }

    private final BailianConfig config;
    private final OkHttpClient httpClient;

    public BailianConnectivityTester(BailianConfig config) {
        this.config = config;
        this.httpClient = SHARED_CLIENT;
    }

    /** 依次测试三条链路（后台线程执行，结果回主线程）。 */
    public void run(Callback callback) {
        AppExecutors.io().execute(() -> {
            List<Item> items = new ArrayList<>();
            items.add(testLlm());
            items.add(testWebSocketTask("语音识别 ASR", "asr", "recognition", config.getAsrModel(), asrParams()));
            items.add(testWebSocketTask("语音合成 TTS", "tts", "SpeechSynthesizer", config.getTtsModel(), ttsParams()));
            Result result = new Result(items);
            AppExecutors.runOnMain(() -> {
                if (callback != null) {
                    callback.onResult(result);
                }
            });
        });
    }

    private Item testLlm() {
        long start = System.currentTimeMillis();
        if (!config.isConfigured()) {
            return new Item("对话大模型 LLM", false, 0L, "未配置 API Key");
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        final String[] detail = {""};
        List<BailianLlmClient.Message> messages = new ArrayList<>();
        messages.add(BailianLlmClient.Message.user("ok"));
        BailianLlmClient.StreamHandle handle = new BailianLlmClient(config, httpClient).completeOnce(
                messages, 0.0f, 8,
                new BailianLlmClient.Callback() {
                    @Override
                    public void onToken(String delta) {
                        // 非流式
                    }

                    @Override
                    public void onComplete(String fullText) {
                        ok.set(true);
                        latch.countDown();
                    }

                    @Override
                    public void onError(Throwable error) {
                        String msg = error == null ? null : error.getMessage();
                        detail[0] = msg == null || msg.trim().isEmpty() ? "连接或请求失败" : msg;
                        latch.countDown();
                    }
                });
        try {
            if (!latch.await(TIMEOUT_SEC, TimeUnit.SECONDS)) {
                detail[0] = "超时未响应";
                handle.cancel();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            handle.cancel();
            detail[0] = "测试已中断";
        }
        long cost = System.currentTimeMillis() - start;
        if (!ok.get() && (detail[0] == null || detail[0].isEmpty())) {
            detail[0] = "超时未响应";
        }
        return new Item("对话大模型 LLM", ok.get(), cost, detail[0]);
    }

    private JSONObject asrParams() {
        JSONObject parameters = new JSONObject();
        try {
            parameters.put("format", "pcm");
            parameters.put("sample_rate", config.getAsrSampleRate());
            parameters.put("language_hints", new org.json.JSONArray().put("zh"));
            parameters.put("heartbeat", true);
        } catch (Exception error) {
            Logger.w(TAG, "build asr params failed", error);
        }
        return parameters;
    }

    private JSONObject ttsParams() {
        JSONObject parameters = new JSONObject();
        try {
            parameters.put("text_type", "PlainText");
            parameters.put("voice", config.getTtsVoice());
            parameters.put("format", "pcm");
            parameters.put("sample_rate", config.getTtsSampleRate());
        } catch (Exception error) {
            Logger.w(TAG, "build tts params failed", error);
        }
        return parameters;
    }

    private Item testWebSocketTask(String name, String task, String function, String model, JSONObject parameters) {
        long start = System.currentTimeMillis();
        if (!config.isConfigured()) {
            return new Item(name, false, 0L, "未配置 API Key");
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        final String[] detail = {""};
        final String taskId = UUID.randomUUID().toString().replace("-", "");

        String runTask;
        try {
            JSONObject header = new JSONObject();
            header.put("action", "run-task");
            header.put("task_id", taskId);
            header.put("streaming", "duplex");
            JSONObject payload = new JSONObject();
            payload.put("task_group", "audio");
            payload.put("task", task);
            payload.put("function", function);
            payload.put("model", model);
            payload.put("parameters", parameters);
            payload.put("input", new JSONObject());
            JSONObject root = new JSONObject();
            root.put("header", header);
            root.put("payload", payload);
            runTask = root.toString();
        } catch (Exception error) {
            return new Item(name, false, 0L, "构造请求失败");
        }

        Request request;
        try {
            Request.Builder builder = new Request.Builder()
                    .url(config.websocketUrl())
                    .addHeader("Authorization", config.authorizationHeader());
            if (config.hasWorkspaceId()) {
                builder.addHeader("X-DashScope-WorkSpace", config.getWorkspaceId());
            }
            request = builder.build();
        } catch (IllegalArgumentException error) {
            return new Item(name, false, 0L, "密钥或业务空间包含非法字符");
        }
        final String runTaskPayload = runTask;
        final AtomicBoolean timedOut = new AtomicBoolean(false);
        WebSocket socket = httpClient.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                webSocket.send(runTaskPayload);
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                try {
                    JSONObject header = new JSONObject(text).optJSONObject("header");
                    String event = header == null ? "" : header.optString("event");
                    if ("task-started".equals(event)) {
                        ok.set(true);
                        latch.countDown();
                        webSocket.close(1000, "probe done");
                    } else if ("task-failed".equals(event)) {
                        detail[0] = header.optString("error_message", "任务失败");
                        latch.countDown();
                        webSocket.close(1000, "probe failed");
                    }
                } catch (Exception error) {
                    detail[0] = "响应解析失败";
                    latch.countDown();
                }
            }

            @Override
            public void onFailure(WebSocket webSocket, Throwable error, Response response) {
                if (timedOut.get()) {
                    latch.countDown();
                    return;
                }
                String msg = error == null ? null : error.getMessage();
                String codePrefix = response == null ? "" : "HTTP " + response.code() + " · ";
                detail[0] = codePrefix + (msg == null || msg.trim().isEmpty() ? "连接失败" : msg);
                latch.countDown();
            }
        });

        try {
            if (!latch.await(TIMEOUT_SEC, TimeUnit.SECONDS)) {
                timedOut.set(true);
                detail[0] = "超时未响应";
            }
        } catch (InterruptedException interrupted) {
            timedOut.set(true);
            detail[0] = "测试已中断";
            Thread.currentThread().interrupt();
        }
        socket.cancel();
        long cost = System.currentTimeMillis() - start;
        if (!ok.get() && (detail[0] == null || detail[0].isEmpty())) {
            detail[0] = "超时未响应";
        }
        return new Item(name, ok.get(), cost, detail[0]);
    }
}
