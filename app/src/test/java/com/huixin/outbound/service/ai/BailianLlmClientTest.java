package com.huixin.outbound.service.ai;

import com.huixin.outbound.util.Logger;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.OkHttpClient;

public class BailianLlmClientTest {

    @Before
    public void setUp() {
        Logger.setEnabled(false);
    }

    @After
    public void tearDown() {
        Logger.setEnabled(true);
    }

    @Test
    public void retriesBeforeFirstTokenOn503WithoutDuplicateTokens() throws Exception {
        AtomicInteger requestCount = new AtomicInteger();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread serverThread = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket socket = server.accept()) {
                        consumeHttpRequest(socket);
                        int seq = requestCount.incrementAndGet();
                        OutputStream out = socket.getOutputStream();
                        if (seq == 1) {
                            String resp = "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                            out.write(resp.getBytes(StandardCharsets.US_ASCII));
                            out.flush();
                        } else {
                            String sse = sseChunk("老板") + sseChunk("，您好。") + "data: [DONE]\n\n";
                            byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                            String headers = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n"
                                    + "Content-Length: " + bytes.length + "\r\nConnection: close\r\n\r\n";
                            out.write(headers.getBytes(StandardCharsets.US_ASCII));
                            out.write(bytes);
                            out.flush();
                        }
                    } catch (Exception ignored) {
                        return;
                    }
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            BailianConfig cfg = BailianConfig.createForTest("sk-test", "cn-beijing",
                    "fun-asr-flash-8k-realtime", "deepseek-v4.1-flash-1017", "qwen-audio-3.1-tts-flash");
            BailianLlmClient client = new BailianLlmClient(cfg, new OkHttpClient(),
                    "http://127.0.0.1:" + server.getLocalPort() + "/chat", new long[]{10L, 10L});

            StringBuilder tokens = new StringBuilder();
            AtomicReference<String> fullRef = new AtomicReference<>();
            AtomicReference<Throwable> errorRef = new AtomicReference<>();
            CountDownLatch latch = new CountDownLatch(1);

            client.stream(Collections.singletonList(BailianLlmClient.Message.user("你好")), 0.7f, 120,
                    new BailianLlmClient.Callback() {
                        @Override public void onToken(String delta) { tokens.append(delta); }
                        @Override public void onComplete(String fullText) {
                            fullRef.set(fullText);
                            latch.countDown();
                        }
                        @Override public void onError(Throwable error) {
                            errorRef.set(error);
                            latch.countDown();
                        }
                    });

            Assert.assertTrue(latch.await(5, TimeUnit.SECONDS));
            Assert.assertNull(errorRef.get());
            Assert.assertEquals(2, requestCount.get());
            Assert.assertEquals("老板，您好。", tokens.toString());
            Assert.assertEquals("老板，您好。", fullRef.get());
        }
    }

    @Test
    public void abortsRetryAfterTokensEmittedToPreventDuplicateAudio() throws Exception {
        AtomicInteger requestCount = new AtomicInteger();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread serverThread = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket socket = server.accept()) {
                        consumeHttpRequest(socket);
                        requestCount.incrementAndGet();
                        OutputStream out = socket.getOutputStream();
                        // 使用 chunked 编码先发两个 SSE chunk，随后在未发送终止块时强制关闭连接触发 EOF/异常
                        String firstPart = sseChunk("老板，") + sseChunk("这个情况我了解一下。");
                        byte[] chunkBytes = firstPart.getBytes(StandardCharsets.UTF_8);
                        String chunkHex = Integer.toHexString(chunkBytes.length);
                        String headers = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n"
                                + "Transfer-Encoding: chunked\r\n\r\n";
                        out.write(headers.getBytes(StandardCharsets.US_ASCII));
                        out.write((chunkHex + "\r\n").getBytes(StandardCharsets.US_ASCII));
                        out.write(chunkBytes);
                        out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                        // 不写 0\r\n\r\n 直接关闭连接制造流式中断
                        socket.close();
                    } catch (Exception ignored) {
                        return;
                    }
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            BailianConfig cfg = BailianConfig.createForTest("sk-test", "cn-beijing",
                    "fun-asr-flash-8k-realtime", "deepseek-v4.1-flash-1017", "qwen-audio-3.1-tts-flash");
            BailianLlmClient client = new BailianLlmClient(cfg, new OkHttpClient(),
                    "http://127.0.0.1:" + server.getLocalPort() + "/chat", new long[]{10L, 10L});

            StringBuilder tokens = new StringBuilder();
            AtomicReference<String> fullRef = new AtomicReference<>();
            AtomicReference<Throwable> errorRef = new AtomicReference<>();
            CountDownLatch latch = new CountDownLatch(1);

            client.stream(Collections.singletonList(BailianLlmClient.Message.user("怎么回事")), 0.7f, 120,
                    new BailianLlmClient.Callback() {
                        @Override public void onToken(String delta) { tokens.append(delta); }
                        @Override public void onComplete(String fullText) {
                            fullRef.set(fullText);
                            latch.countDown();
                        }
                        @Override public void onError(Throwable error) {
                            errorRef.set(error);
                            latch.countDown();
                        }
                    });

            Assert.assertTrue(latch.await(5, TimeUnit.SECONDS));
            Assert.assertEquals(1, requestCount.get());
            Assert.assertNull(fullRef.get());
            Assert.assertEquals("老板，这个情况我了解一下。", tokens.toString());
            Assert.assertTrue(errorRef.get() instanceof BailianLlmClient.StreamInterruptedException);
            BailianLlmClient.StreamInterruptedException ex =
                    (BailianLlmClient.StreamInterruptedException) errorRef.get();
            Assert.assertEquals("老板，这个情况我了解一下。", ex.partialText);
        }
    }

    private static String sseChunk(String content) {
        return "data: {\"choices\":[{\"delta\":{\"content\":\"" + content + "\"}}]}\n\n";
    }

    private static void consumeHttpRequest(Socket socket) throws Exception {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        int contentLength = 0;
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            String lower = line.toLowerCase();
            if (lower.startsWith("content-length:")) {
                contentLength = Integer.parseInt(lower.substring("content-length:".length()).trim());
            }
        }
        for (int i = 0; i < contentLength; i++) {
            reader.read();
        }
    }
}
