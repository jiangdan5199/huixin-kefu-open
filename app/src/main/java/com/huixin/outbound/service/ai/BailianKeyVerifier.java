package com.huixin.outbound.service.ai;

import android.content.Context;

import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.OkHttpClient;

/**
 * 百炼 Key 真实校验：拨号前确认 Key「不只是填了，而是真的能用」。
 *
 * <p>只做一次极短的非流式 LLM 请求（与系统配置里的「接口测速」同一入口），服务端返回错误时把
 * 原始错误信息带出来（Key 无效 / 额度不足 / 模型不存在 / 网络不通）。校验结果按
 * 「Key + 模型指纹」缓存，避免每通电话都发一次探测请求。
 */
public final class BailianKeyVerifier {

    private static final String TAG = "KeyVerifier";
    /** 单次校验超时（秒）。 */
    private static final long TIMEOUT_SEC = 10L;
    /** 校验结果有效期：缩短至 5 分钟，欠费/吊销/异常后可更快发现。 */
    private static final long VALID_MS = 5 * 60 * 1000L;

    public static boolean isAuthOrQuotaError(String message) {
        if (message == null || message.trim().isEmpty()) {
            return false;
        }
        String lower = message.toLowerCase(java.util.Locale.US);
        return lower.contains("401")
                || lower.contains("403")
                || lower.contains("429")
                || lower.contains("invalidapikey")
                || lower.contains("unauthorized")
                || lower.contains("arrearage")
                || lower.contains("quota")
                || lower.contains("insufficient")
                || lower.contains("forbidden")
                || message.contains("额度")
                || message.contains("欠费")
                || message.contains("API Key");
    }

    /** 校验结论。 */
    public static final class Result {
        public final boolean ok;
        public final String message;

        Result(boolean ok, String message) {
            this.ok = ok;
            this.message = message == null ? "" : message;
        }
    }

    public interface Callback {
        void onResult(Result result);
    }

    private BailianKeyVerifier() {
    }

    /**
     * 校验当前 Key；命中缓存直接返回。
     *
     * @param callback 主线程回调
     */
    public static void verify(Context context, Callback callback) {
        if (context == null) {
            notify(callback, new Result(false, "上下文不可用"));
            return;
        }
        SecurePrefsManager prefs = SecurePrefsManager.get(context.getApplicationContext());
        BailianConfig config = BailianConfig.from(prefs);
        if (!config.isConfigured()) {
            notify(callback, new Result(false, "尚未配置阿里云百炼 API Key"));
            return;
        }
        String fingerprint = fingerprint(config);
        if (isCached(prefs, fingerprint)) {
            notify(callback, new Result(true, ""));
            return;
        }
        AppExecutors.io().execute(() -> {
            Result result = probe(config);
            if (result.ok) {
                prefs.setBailianVerified(fingerprint, System.currentTimeMillis());
            } else {
                prefs.clearBailianVerified();
            }
            Logger.i(TAG, "key verify ok=" + result.ok + (result.ok ? "" : " msg=" + result.message));
            AppExecutors.runOnMain(() -> notify(callback, result));
        });
    }

    /** 同步校验（后台线程调用），用于批量任务启动前的环境检查。 */
    public static Result verifyBlocking(Context context) {
        SecurePrefsManager prefs = SecurePrefsManager.get(context.getApplicationContext());
        BailianConfig config = BailianConfig.from(prefs);
        if (!config.isConfigured()) {
            return new Result(false, "尚未配置阿里云百炼 API Key");
        }
        String fingerprint = fingerprint(config);
        if (isCached(prefs, fingerprint)) {
            return new Result(true, "");
        }
        Result result = probe(config);
        if (result.ok) {
            prefs.setBailianVerified(fingerprint, System.currentTimeMillis());
        } else {
            prefs.clearBailianVerified();
        }
        return result;
    }

    /** Key 或模型变更后应立即失效缓存。 */
    public static void invalidate(Context context) {
        if (context != null) {
            SecurePrefsManager.get(context.getApplicationContext()).clearBailianVerified();
        }
    }

    private static boolean isCached(SecurePrefsManager prefs, String fingerprint) {
        return fingerprint.equals(prefs.getBailianVerifiedFingerprint())
                && System.currentTimeMillis() - prefs.getBailianVerifiedAtMs() < VALID_MS;
    }

    private static Result probe(BailianConfig config) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        final String[] detail = {""};
        List<BailianLlmClient.Message> messages = new ArrayList<>();
        messages.add(BailianLlmClient.Message.user("ok"));
        BailianLlmClient.StreamHandle handle = new BailianLlmClient(config, BailianAsrClient.defaultHttpClient())
                .completeOnce(messages, 0.0f, 8, new BailianLlmClient.Callback() {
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
                        detail[0] = error == null || error.getMessage() == null
                                ? "未知错误" : error.getMessage();
                        latch.countDown();
                    }
                });
        try {
            if (!latch.await(TIMEOUT_SEC, TimeUnit.SECONDS)) {
                handle.cancel();
            }
        } catch (InterruptedException interrupted) {
            handle.cancel();
            Thread.currentThread().interrupt();
        }
        if (ok.get()) {
            return new Result(true, "");
        }
        return new Result(false, detail[0].isEmpty() ? "校验超时，请检查网络" : detail[0]);
    }

    private static String fingerprint(BailianConfig config) {
        String raw = config.getApiKey()
                + "|" + config.getRegion()
                + "|" + config.getWorkspaceId()
                + "|" + config.getAsrModel()
                + "|" + config.getLlmModel()
                + "|" + config.getTtsModel();
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception error) {
            return String.valueOf(config.getApiKey().length())
                    + ":" + config.getRegion() + ":" + config.getWorkspaceId()
                    + ":" + config.getAsrModel() + ":" + config.getLlmModel() + ":" + config.getTtsModel();
        }
    }

    private static void notify(Callback callback, Result result) {
        if (callback != null) {
            callback.onResult(result);
        }
    }
}
