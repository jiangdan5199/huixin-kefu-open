package com.huixin.outbound.data.prefs;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

import com.huixin.outbound.util.Logger;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 配置与密钥存储：优先使用 {@link EncryptedSharedPreferences}（MasterKey AES256_GCM）；
 * 在 KeyStore 异常的定制 ROM 上降级为「普通 SharedPreferences + 本地随机 AES 密钥」，
 * 保证应用永不因加密组件不可用而崩溃。
 *
 * <p>日志严禁输出完整 API Key，统一经 {@link Logger#maskSecret(String)} 脱敏。
 */
public final class SecurePrefsManager {

    private static final String TAG = "SecurePrefs";

    private static final String SECURE_FILE = "hx_secure_prefs";
    private static final String FALLBACK_FILE = "hx_fallback_prefs";
    /** 设备侧非敏感配置（目标手机 MAC、适配器广播名）。 */
    private static final String DEVICE_FILE = "hx_device_prefs";
    private static final String KEY_FILE = "hx_fallback_key";
    private static final String KEY_AES = "aes_key";
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEYSTORE_FALLBACK_ALIAS = "hx_fallback_keystore_aes";

    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final int AES_KEY_BITS = 256;

    private static final String K_BAILIAN_API_KEY = "bailian_api_key";
    private static final String K_BAILIAN_WORKSPACE_ID = "bailian_workspace_id";
    private static final String K_BAILIAN_REGION = "bailian_region";
    private static final String K_ASR_MODEL = "asr_model";
    private static final String K_LLM_MODEL = "llm_model";
    private static final String K_TTS_MODEL = "tts_model";
    private static final String K_TTS_SAMPLE_RATE = "tts_sample_rate";
    private static final String K_TTS_VOICE = "tts_voice";
    private static final String K_TTS_INSTRUCTION = "tts_instruction";
    private static final String K_LLM_TEMPERATURE = "llm_temperature";
    private static final String K_LLM_MAX_TOKENS = "llm_max_tokens";
    private static final String K_BOUND_MAC = "bound_mac";
    private static final String K_BAILIAN_VERIFIED_FINGERPRINT = "bailian_verified_fingerprint";
    private static final String K_BAILIAN_VERIFIED_AT = "bailian_verified_at";
    private static final String K_LOCAL_NAME = "local_name";
    private static final String K_DAILY_CALL_LIMIT = "daily_call_limit";
    private static final String K_COOLDOWN_MIN_SEC = "cooldown_min_sec";
    private static final String K_COOLDOWN_MAX_SEC = "cooldown_max_sec";
    private static final String K_RING_TIMEOUT_SEC = "ring_timeout_sec";
    private static final String K_MAX_RETRY = "max_retry";
    private static final String K_SENSITIVE_WORD_ALERT = "sensitive_word_alert";
    private static final String K_VIBRATE_ON_SENSITIVE_WORD = "vibrate_on_sensitive_word";
    private static final String K_ONBOARDING_DONE = "onboarding_done";
    private static final String K_QUICKSTART_COLLAPSED = "quickstart_collapsed";
    private static final String K_PROFILE_NAME = "profile_name";
    private static final String K_PROFILE_ROLE = "profile_role";
    private static final String K_PROFILE_AVATAR = "profile_avatar";
    private static final String K_BATTERY_PROMPTED = "battery_optimization_prompted";
    private static final String K_DIALOG_HISTORY_ROUNDS = "dialog_history_rounds";
    private static final String K_MAX_TURNS_PER_STAGE = "max_turns_per_stage";
    private static final String K_ASR_SILENCE_HIGH_MS = "asr_silence_high_ms";
    private static final String K_ASR_SILENCE_MID_MS = "asr_silence_mid_ms";
    private static final String K_ASR_SILENCE_LOW_MS = "asr_silence_low_ms";
    private static final String K_MAX_CALL_DURATION_SEC = "max_call_duration_sec";
    private static final String K_SILENCE_CHECK_SEC = "silence_check_sec";
    private static final String K_ANSWER_GREET_WINDOW_MS = "answer_greet_window_ms";
    private static final String K_FILLER_ENABLED = "filler_enabled";
    private static final String K_AUTO_SAVE_RECORDING = "auto_save_recording";
    private static final String K_AUTO_GENERATE_SUMMARY = "auto_generate_summary";
    private static final String K_PHONE_MASK_ENABLED = "phone_mask_enabled";
    private static final String K_SELECTED_AGENT_ID = "selected_agent_id";
    private static final String K_REQUESTED_PERMISSIONS = "requested_permissions";
    private static final String K_DEMO_IDS = "demo_ids_json";
    private static final String K_PREFS_VERSION = "prefs_version";
    private static final int CURRENT_PREFS_VERSION = 4;

    private static final String DEFAULT_REGION = "cn-beijing";
    private static final String DEFAULT_ASR_MODEL = "fun-asr-flash-8k-realtime";
    private static final String DEFAULT_LLM_MODEL = "deepseek-v4.1-flash-1017";
    private static final String DEFAULT_TTS_MODEL = "qwen-audio-3.1-tts-flash";
    private static final int DEFAULT_TTS_SAMPLE_RATE = 8000;
    private static final String DEFAULT_TTS_VOICE = "longanhuan_v3.1";
    private static final float DEFAULT_LLM_TEMPERATURE = 0.55f;
    private static final int DEFAULT_LLM_MAX_TOKENS = 90;
    private static final String DEFAULT_LOCAL_NAME = "HuixinKefu";
    private static final int DEFAULT_DAILY_CALL_LIMIT = 200;
    private static final int DEFAULT_COOLDOWN_MIN_SEC = 15;
    private static final int DEFAULT_COOLDOWN_MAX_SEC = 30;
    private static final int DEFAULT_RING_TIMEOUT_SEC = 28;
    private static final int DEFAULT_MAX_RETRY = 1;
    private static final int DEFAULT_DIALOG_HISTORY_ROUNDS = 8;
    private static final int DEFAULT_MAX_TURNS_PER_STAGE = 5;
    private static final int DEFAULT_ASR_SILENCE_HIGH_MS = 550;
    private static final int DEFAULT_ASR_SILENCE_MID_MS = 700;
    private static final int DEFAULT_ASR_SILENCE_LOW_MS = 950;
    /** 0 表示不限制，单通时长完全由模型决定何时结束。 */
    private static final int DEFAULT_MAX_CALL_DURATION_SEC = 0;
    private static final int DEFAULT_SILENCE_CHECK_SEC = 5;
    private static final int DEFAULT_ANSWER_GREET_WINDOW_MS = 500;
    private static final boolean DEFAULT_AUTO_SAVE_RECORDING = false;

    private static final AtomicBoolean FALLBACK_LOGGED = new AtomicBoolean(false);

    private static volatile SecurePrefsManager instance;

    private final SharedPreferences prefs;
    private final SharedPreferences devicePrefs;
    private final Context appContext;
    private final boolean encrypted;
    private final SecretKey fallbackKey;
    private final Map<String, String> sessionSecrets = new ConcurrentHashMap<>();

    private SecurePrefsManager(Context context) {
        Context app = context.getApplicationContext();
        this.appContext = app;
        // 设备侧配置（目标 MAC、广播名）：不加密、同步落盘，保证任何进程状态都能读到。
        this.devicePrefs = app.getSharedPreferences(DEVICE_FILE, Context.MODE_PRIVATE);
        SharedPreferences securePrefs = null;
        SecretKey keystoreKey = null;
        Throwable failure = null;
        try {
            MasterKey masterKey = new MasterKey.Builder(app)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build();
            securePrefs = EncryptedSharedPreferences.create(
                    app,
                    SECURE_FILE,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
        } catch (Throwable error) {
            failure = error;
            securePrefs = null;
        }
        if (securePrefs != null) {
            this.prefs = securePrefs;
            this.encrypted = true;
            this.fallbackKey = null;
            try {
                app.getSharedPreferences(KEY_FILE, Context.MODE_PRIVATE).edit().clear().apply();
            } catch (Throwable ignored) {
            }
        } else {
            this.prefs = app.getSharedPreferences(FALLBACK_FILE, Context.MODE_PRIVATE);
            this.encrypted = false;
            keystoreKey = loadOrCreateKeystoreFallbackKey();
            this.fallbackKey = keystoreKey;
            if (FALLBACK_LOGGED.compareAndSet(false, true)) {
                Logger.w(TAG, keystoreKey != null
                        ? "EncryptedSharedPreferences 不可用，已降级为 AndroidKeyStore 不可导出密钥加密"
                        : "Keystore 不可用，敏感密钥仅保存在当前应用内存会话，严禁明文落盘", failure);
            }
        }
        migrateDefaultsIfNeeded();
    }

    private void migrateDefaultsIfNeeded() {
        int ver = prefs.getInt(K_PREFS_VERSION, 1);
        if (ver >= CURRENT_PREFS_VERSION) {
            return;
        }
        SharedPreferences.Editor ed = prefs.edit();
        upgradeIfLegacyInt(ed, K_ASR_SILENCE_HIGH_MS, DEFAULT_ASR_SILENCE_HIGH_MS, 650, 600);
        upgradeIfLegacyInt(ed, K_ASR_SILENCE_MID_MS, DEFAULT_ASR_SILENCE_MID_MS, 950, 850);
        upgradeIfLegacyInt(ed, K_ASR_SILENCE_LOW_MS, DEFAULT_ASR_SILENCE_LOW_MS, 1200, 1100);
        upgradeIfLegacyInt(ed, K_SILENCE_CHECK_SEC, DEFAULT_SILENCE_CHECK_SEC, 8, 7);
        if (prefs.contains(K_LLM_TEMPERATURE)) {
            float t = prefs.getFloat(K_LLM_TEMPERATURE, DEFAULT_LLM_TEMPERATURE);
            if (Math.abs(t - 0.65f) < 0.005f || Math.abs(t - 0.72f) < 0.005f) {
                ed.putFloat(K_LLM_TEMPERATURE, DEFAULT_LLM_TEMPERATURE);
            }
        }
        upgradeIfLegacyInt(ed, K_DIALOG_HISTORY_ROUNDS, DEFAULT_DIALOG_HISTORY_ROUNDS, 6);
        upgradeIfLegacyInt(ed, K_LLM_MAX_TOKENS, DEFAULT_LLM_MAX_TOKENS, 120, 180);
        ed.putInt(K_PREFS_VERSION, CURRENT_PREFS_VERSION).apply();
    }

    private void upgradeIfLegacyInt(SharedPreferences.Editor ed, String key, int target, int... legacyValues) {
        if (!prefs.contains(key)) {
            return;
        }
        int cur = prefs.getInt(key, -1);
        for (int oldVal : legacyValues) {
            if (cur == oldVal) {
                ed.putInt(key, target);
                return;
            }
        }
    }

    /** 将通话节奏与 AI 生成参数恢复为当前推荐默认值（保留 API Key 与业务空间）。 */
    public void applyRecommendedCallDefaults() {
        prefs.edit()
                .putInt(K_ASR_SILENCE_HIGH_MS, DEFAULT_ASR_SILENCE_HIGH_MS)
                .putInt(K_ASR_SILENCE_MID_MS, DEFAULT_ASR_SILENCE_MID_MS)
                .putInt(K_ASR_SILENCE_LOW_MS, DEFAULT_ASR_SILENCE_LOW_MS)
                .putInt(K_SILENCE_CHECK_SEC, DEFAULT_SILENCE_CHECK_SEC)
                .putInt(K_ANSWER_GREET_WINDOW_MS, DEFAULT_ANSWER_GREET_WINDOW_MS)
                .putFloat(K_LLM_TEMPERATURE, DEFAULT_LLM_TEMPERATURE)
                .putInt(K_LLM_MAX_TOKENS, DEFAULT_LLM_MAX_TOKENS)
                .putBoolean(K_FILLER_ENABLED, true)
                .putInt(K_PREFS_VERSION, CURRENT_PREFS_VERSION)
                .apply();
    }

    public static SecurePrefsManager get(Context context) {
        if (instance == null) {
            synchronized (SecurePrefsManager.class) {
                if (instance == null) {
                    instance = new SecurePrefsManager(context);
                }
            }
        }
        return instance;
    }

    /** 当前是否正在使用 Android Keystore 硬件加密存储（false 表示仅软件实现或密钥仅存内存）。 */
    public boolean isUsingHardwareKeystore() {
        if (encrypted) {
            return isKeystoreAliasHardwareBacked(MasterKey.DEFAULT_MASTER_KEY_ALIAS);
        }
        return fallbackKey != null && isKeyHardwareBacked(fallbackKey);
    }

    private static boolean isKeystoreAliasHardwareBacked(String alias) {
        try {
            KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
            ks.load(null);
            java.security.Key key = ks.getKey(alias, null);
            return key instanceof SecretKey && isKeyHardwareBacked((SecretKey) key);
        } catch (Throwable error) {
            return false;
        }
    }

    private static boolean isKeyHardwareBacked(SecretKey key) {
        try {
            javax.crypto.SecretKeyFactory factory = javax.crypto.SecretKeyFactory.getInstance(
                    key.getAlgorithm(), ANDROID_KEYSTORE);
            android.security.keystore.KeyInfo info = (android.security.keystore.KeyInfo)
                    factory.getKeySpec(key, android.security.keystore.KeyInfo.class);
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                int sec = info.getSecurityLevel();
                return sec == android.security.keystore.KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT
                        || sec == android.security.keystore.KeyProperties.SECURITY_LEVEL_STRONGBOX;
            }
            @SuppressWarnings("deprecation")
            boolean hw = info.isInsideSecureHardware();
            return hw;
        } catch (Throwable error) {
            return false;
        }
    }

    /** Keystore 彻底不可用时敏感配置仅保留在内存会话中，不向磁盘写入明文。 */
    public boolean isSecretMemoryOnly() {
        return !encrypted && fallbackKey == null;
    }

    // ---------------- 阿里云百炼 ----------------

    public String getBailianApiKey() {
        return getSecret(K_BAILIAN_API_KEY, "");
    }

    public void setBailianApiKey(String value) {
        putSecret(K_BAILIAN_API_KEY, value);
        Logger.i(TAG, "已更新百炼 API Key: " + Logger.maskSecret(value));
    }

    public String getBailianWorkspaceId() {
        return getSecret(K_BAILIAN_WORKSPACE_ID, "");
    }

    public void setBailianWorkspaceId(String value) {
        putSecret(K_BAILIAN_WORKSPACE_ID, value);
    }

    public String getBailianRegion() {
        return getString(K_BAILIAN_REGION, DEFAULT_REGION);
    }

    public void setBailianRegion(String value) {
        putString(K_BAILIAN_REGION, value);
    }

    public boolean hasBailianConfig() {
        return !getBailianApiKey().isEmpty();
    }

    // ---------------- 模型与语音 ----------------

    public String getAsrModel() {
        return getString(K_ASR_MODEL, DEFAULT_ASR_MODEL);
    }

    public void setAsrModel(String value) {
        putString(K_ASR_MODEL, value);
    }

    public String getLlmModel() {
        return getString(K_LLM_MODEL, DEFAULT_LLM_MODEL);
    }

    public void setLlmModel(String value) {
        putString(K_LLM_MODEL, value);
    }

    public String getTtsModel() {
        return getString(K_TTS_MODEL, DEFAULT_TTS_MODEL);
    }

    public void setTtsModel(String value) {
        putString(K_TTS_MODEL, value);
    }

    public int getTtsSampleRate() {
        return getPositiveInt(K_TTS_SAMPLE_RATE, DEFAULT_TTS_SAMPLE_RATE);
    }

    public void setTtsSampleRate(int value) {
        prefs.edit().putInt(K_TTS_SAMPLE_RATE, value).apply();
    }

    public String getTtsVoice() {
        return getString(K_TTS_VOICE, DEFAULT_TTS_VOICE);
    }

    public void setTtsVoice(String value) {
        putString(K_TTS_VOICE, value);
    }

    public String getTtsInstruction() {
        return getString(K_TTS_INSTRUCTION, "");
    }

    public void setTtsInstruction(String value) {
        putString(K_TTS_INSTRUCTION, value);
    }

    public float getLlmTemperature() {
        return prefs.getFloat(K_LLM_TEMPERATURE, DEFAULT_LLM_TEMPERATURE);
    }

    public void setLlmTemperature(float value) {
        prefs.edit().putFloat(K_LLM_TEMPERATURE, value).apply();
    }

    public int getLlmMaxTokens() {
        return getPositiveInt(K_LLM_MAX_TOKENS, DEFAULT_LLM_MAX_TOKENS);
    }

    public void setLlmMaxTokens(int value) {
        prefs.edit().putInt(K_LLM_MAX_TOKENS, value).apply();
    }

    // ---------------- HFP 绑定与本机标识 ----------------

    /**
     * 绑定目标 MAC / 适配器广播名不属于密钥，放在普通 SharedPreferences 里。
     *
     * <p>这两项必须在任何进程状态下都能读到：{@link EncryptedSharedPreferences} 在部分
     * ROM（ColorOS 等）上创建 MasterKey 会失败并静默降级到空文件，表现为「刚绑定成功、
     * 重启后变回未绑定」，HFP 链路因此永远拿不到目标 MAC。密钥类配置仍走加密存储。
     */
    public String getBoundMac() {
        String plain = devicePrefs.getString(K_BOUND_MAC, "");
        if (plain != null && !plain.trim().isEmpty()) {
            return plain.trim();
        }
        return getString(K_BOUND_MAC, "");
    }

    public void setBoundMac(String value) {
        if (value == null || value.trim().isEmpty()) {
            devicePrefs.edit().remove(K_BOUND_MAC).commit();
            prefs.edit().remove(K_BOUND_MAC).apply();
            return;
        }
        devicePrefs.edit().putString(K_BOUND_MAC, value.trim()).commit();
        prefs.edit().remove(K_BOUND_MAC).apply();
    }

    public String getLocalName() {
        String plain = devicePrefs.getString(K_LOCAL_NAME, "");
        if (plain != null && !plain.trim().isEmpty()) {
            return plain.trim();
        }
        return getString(K_LOCAL_NAME, DEFAULT_LOCAL_NAME);
    }

    public void setLocalName(String value) {
        if (value == null || value.trim().isEmpty()) {
            devicePrefs.edit().remove(K_LOCAL_NAME).commit();
            prefs.edit().remove(K_LOCAL_NAME).apply();
            return;
        }
        devicePrefs.edit().putString(K_LOCAL_NAME, value.trim()).commit();
        prefs.edit().remove(K_LOCAL_NAME).apply();
    }

    // ---------------- 百炼 Key 校验缓存 ----------------

    /** 最近一次校验通过的 Key + 模型指纹。 */
    public String getBailianVerifiedFingerprint() {
        return getString(K_BAILIAN_VERIFIED_FINGERPRINT, "");
    }

    /** 最近一次校验通过的时间戳。 */
    public long getBailianVerifiedAtMs() {
        return prefs.getLong(K_BAILIAN_VERIFIED_AT, 0L);
    }

    public void setBailianVerified(String fingerprint, long atMs) {
        prefs.edit()
                .putString(K_BAILIAN_VERIFIED_FINGERPRINT, fingerprint == null ? "" : fingerprint)
                .putLong(K_BAILIAN_VERIFIED_AT, atMs)
                .apply();
    }

    public void clearBailianVerified() {
        prefs.edit()
                .remove(K_BAILIAN_VERIFIED_FINGERPRINT)
                .remove(K_BAILIAN_VERIFIED_AT)
                .apply();
    }

    // ---------------- 外呼节奏 ----------------

    public int getDailyCallLimit() {
        return getPositiveInt(K_DAILY_CALL_LIMIT, DEFAULT_DAILY_CALL_LIMIT);
    }

    public void setDailyCallLimit(int value) {
        prefs.edit().putInt(K_DAILY_CALL_LIMIT, value).apply();
    }

    public int getCooldownMinSec() {
        return getPositiveInt(K_COOLDOWN_MIN_SEC, DEFAULT_COOLDOWN_MIN_SEC);
    }

    public void setCooldownMinSec(int value) {
        prefs.edit().putInt(K_COOLDOWN_MIN_SEC, value).apply();
    }

    public int getCooldownMaxSec() {
        return getPositiveInt(K_COOLDOWN_MAX_SEC, DEFAULT_COOLDOWN_MAX_SEC);
    }

    public void setCooldownMaxSec(int value) {
        prefs.edit().putInt(K_COOLDOWN_MAX_SEC, value).apply();
    }

    public int getRingTimeoutSec() {
        return getPositiveInt(K_RING_TIMEOUT_SEC, DEFAULT_RING_TIMEOUT_SEC);
    }

    public void setRingTimeoutSec(int value) {
        prefs.edit().putInt(K_RING_TIMEOUT_SEC, value).apply();
    }

    public int getMaxRetry() {
        return prefs.getInt(K_MAX_RETRY, DEFAULT_MAX_RETRY);
    }

    public void setMaxRetry(int value) {
        prefs.edit().putInt(K_MAX_RETRY, value).apply();
    }

    // ---------------- 通话编排参数（均可配置，避免代码内硬编码策略） ----------------

    /** 注入 Prompt 的最近对话轮数。 */
    public int getDialogHistoryRounds() {
        return getPositiveInt(K_DIALOG_HISTORY_ROUNDS, DEFAULT_DIALOG_HISTORY_ROUNDS);
    }

    public void setDialogHistoryRounds(int value) {
        prefs.edit().putInt(K_DIALOG_HISTORY_ROUNDS, value).apply();
    }

    /** 单个主线阶段最多停留的回合数（超出则推进阶段）。 */
    public int getMaxTurnsPerStage() {
        return getPositiveInt(K_MAX_TURNS_PER_STAGE, DEFAULT_MAX_TURNS_PER_STAGE);
    }

    public void setMaxTurnsPerStage(int value) {
        prefs.edit().putInt(K_MAX_TURNS_PER_STAGE, value).apply();
    }

    /** ASR 断句静音阈值（毫秒），按打断灵敏度档位取值。 */
    public int getAsrSentenceSilenceMs(String interruptLevel) {
        if (interruptLevel != null && interruptLevel.startsWith("高")) {
            return getPositiveInt(K_ASR_SILENCE_HIGH_MS, DEFAULT_ASR_SILENCE_HIGH_MS);
        }
        if (interruptLevel != null && interruptLevel.startsWith("低")) {
            return getPositiveInt(K_ASR_SILENCE_LOW_MS, DEFAULT_ASR_SILENCE_LOW_MS);
        }
        return getPositiveInt(K_ASR_SILENCE_MID_MS, DEFAULT_ASR_SILENCE_MID_MS);
    }

    public void setAsrSentenceSilenceMs(String interruptLevel, int value) {
        String key = K_ASR_SILENCE_MID_MS;
        if (interruptLevel != null && interruptLevel.startsWith("高")) {
            key = K_ASR_SILENCE_HIGH_MS;
        } else if (interruptLevel != null && interruptLevel.startsWith("低")) {
            key = K_ASR_SILENCE_LOW_MS;
        }
        prefs.edit().putInt(key, value).apply();
    }

    /**
     * 单通最长通话时长（秒）。
     * 默认 0 表示不限制——挂断完全由模型决定；仅当用户显式设置时才作为保险丝生效。
     */
    public int getMaxCallDurationSec() {
        return Math.max(0, prefs.getInt(K_MAX_CALL_DURATION_SEC, DEFAULT_MAX_CALL_DURATION_SEC));
    }

    public void setMaxCallDurationSec(int value) {
        prefs.edit().putInt(K_MAX_CALL_DURATION_SEC, Math.max(0, value)).apply();
    }

    /** 客户静默多少秒后由模型判断是否继续或结束通话；0 表示关闭该机制。 */
    public int getSilenceCheckSec() {
        return Math.max(0, prefs.getInt(K_SILENCE_CHECK_SEC, DEFAULT_SILENCE_CHECK_SEC));
    }

    public void setSilenceCheckSec(int value) {
        prefs.edit().putInt(K_SILENCE_CHECK_SEC, Math.max(0, value)).apply();
    }

    /** 接通后等待客户先“喂”声的延迟窗口（毫秒）；0 表示立即开播。 */
    public int getAnswerGreetWindowMs() {
        return Math.max(0, prefs.getInt(K_ANSWER_GREET_WINDOW_MS, DEFAULT_ANSWER_GREET_WINDOW_MS));
    }

    public void setAnswerGreetWindowMs(int ms) {
        prefs.edit().putInt(K_ANSWER_GREET_WINDOW_MS, Math.max(0, Math.min(2000, ms))).apply();
    }

    /** 是否启用无首包垫场话术。 */
    public boolean isFillerEnabled() {
        return prefs.getBoolean(K_FILLER_ENABLED, true);
    }

    public void setFillerEnabled(boolean value) {
        prefs.edit().putBoolean(K_FILLER_ENABLED, value).apply();
    }

    /** 是否自动保存本机双声道录音（默认关闭，需非通话渠道获授权后开启）。 */
    public boolean isAutoSaveRecordingEnabled() {
        return prefs.getBoolean(K_AUTO_SAVE_RECORDING, DEFAULT_AUTO_SAVE_RECORDING);
    }

    public void setAutoSaveRecordingEnabled(boolean value) {
        prefs.edit().putBoolean(K_AUTO_SAVE_RECORDING, value).apply();
    }

    /** 挂断后是否自动生成 AI 纪要与意向分析。 */
    public boolean isAutoGenerateSummaryEnabled() {
        return prefs.getBoolean(K_AUTO_GENERATE_SUMMARY, true);
    }

    public void setAutoGenerateSummaryEnabled(boolean value) {
        prefs.edit().putBoolean(K_AUTO_GENERATE_SUMMARY, value).apply();
    }

    /** 界面是否对手机号脱敏显示。 */
    public boolean isPhoneMaskEnabled() {
        return prefs.getBoolean(K_PHONE_MASK_ENABLED, true);
    }

    public void setPhoneMaskEnabled(boolean value) {
        prefs.edit().putBoolean(K_PHONE_MASK_ENABLED, value).apply();
    }

    // ---------------- 预警与引导 ----------------

    public boolean isSensitiveWordAlertEnabled() {
        return prefs.getBoolean(K_SENSITIVE_WORD_ALERT, true);
    }

    public void setSensitiveWordAlertEnabled(boolean value) {
        prefs.edit().putBoolean(K_SENSITIVE_WORD_ALERT, value).apply();
    }

    public boolean isVibrateOnSensitiveWord() {
        return prefs.getBoolean(K_VIBRATE_ON_SENSITIVE_WORD, true);
    }

    public void setVibrateOnSensitiveWord(boolean value) {
        prefs.edit().putBoolean(K_VIBRATE_ON_SENSITIVE_WORD, value).apply();
    }

    public boolean isOnboardingDone() {
        return prefs.getBoolean(K_ONBOARDING_DONE, false);
    }

    public void setOnboardingDone(boolean value) {
        prefs.edit().putBoolean(K_ONBOARDING_DONE, value).apply();
    }

    public String getProfileName() {
        return getString(K_PROFILE_NAME, "");
    }

    public void setProfileName(String value) {
        putString(K_PROFILE_NAME, value);
    }

    public String getProfileRole() {
        return getString(K_PROFILE_ROLE, "");
    }

    public void setProfileRole(String value) {
        putString(K_PROFILE_ROLE, value);
    }

    public String getProfileAvatar() {
        return getString(K_PROFILE_AVATAR, "");
    }

    public void setProfileAvatar(String value) {
        putString(K_PROFILE_AVATAR, value);
    }

    public boolean isBatteryOptimizationPrompted() {
        return prefs.getBoolean(K_BATTERY_PROMPTED, false);
    }

    public void setBatteryOptimizationPrompted(boolean value) {
        prefs.edit().putBoolean(K_BATTERY_PROMPTED, value).apply();
    }

    // ---------------- 演示数据追踪 ----------------

    /** 已写入演示数据的主键记录（JSON），供「一键清除」精确回滚。 */
    public String getDemoIdsJson() {
        String value = prefs.getString(K_DEMO_IDS, "");
        return value == null ? "" : value;
    }

    public void setDemoIdsJson(String value) {
        if (value == null || value.trim().isEmpty()) {
            prefs.edit().remove(K_DEMO_IDS).apply();
            return;
        }
        prefs.edit().putString(K_DEMO_IDS, value).apply();
    }

    /**
     * 清空全部配置与密钥。
     */
    public void clearAll() {
        sessionSecrets.clear();
        String demoIds = getDemoIdsJson();
        prefs.edit().clear().commit();
        devicePrefs.edit().clear().commit();
        appContext.getSharedPreferences(KEY_FILE, Context.MODE_PRIVATE).edit().clear().commit();
        if (!demoIds.isEmpty()) {
            prefs.edit().putString(K_DEMO_IDS, demoIds).commit();
        }
    }

    public long getSelectedAgentId() {
        return devicePrefs.getLong(K_SELECTED_AGENT_ID, 0L);
    }

    public void setSelectedAgentId(long agentId) {
        devicePrefs.edit().putLong(K_SELECTED_AGENT_ID, Math.max(0L, agentId)).apply();
    }

    public java.util.Set<String> getRequestedPermissions() {
        return new java.util.HashSet<>(devicePrefs.getStringSet(
                K_REQUESTED_PERMISSIONS, java.util.Collections.emptySet()));
    }

    public void markPermissionsRequested(java.util.Collection<String> permissions) {
        if (permissions == null || permissions.isEmpty()) {
            return;
        }
        java.util.Set<String> merged = getRequestedPermissions();
        merged.addAll(permissions);
        devicePrefs.edit().putStringSet(K_REQUESTED_PERMISSIONS, merged).apply();
    }

    // ---------------- 内部读写 ----------------

    private String getString(String key, String defaultValue) {
        String value = prefs.getString(key, null);
        return value == null || value.trim().isEmpty() ? defaultValue : value;
    }

    private void putString(String key, String value) {
        if (value == null || value.trim().isEmpty()) {
            prefs.edit().remove(key).apply();
            return;
        }
        prefs.edit().putString(key, value).apply();
    }

    private int getPositiveInt(String key, int defaultValue) {
        int value = prefs.getInt(key, defaultValue);
        return value > 0 ? value : defaultValue;
    }

    public boolean isQuickstartCollapsed() {
        return devicePrefs.getBoolean(K_QUICKSTART_COLLAPSED, false);
    }

    public void setQuickstartCollapsed(boolean collapsed) {
        devicePrefs.edit().putBoolean(K_QUICKSTART_COLLAPSED, collapsed).apply();
    }

    private String getSecret(String key, String defaultValue) {
        if (!encrypted && fallbackKey == null) {
            String mem = sessionSecrets.get(key);
            if (mem != null && !mem.isEmpty()) {
                return mem;
            }
            // 若旧版本曾留下明确明文值，迁入内存后擦除磁盘；若为不可解密密文则保留原盘，避免瞬时 Keystore 异常误删密钥
            String legacyDisk = prefs.getString(key, null);
            if (legacyDisk != null) {
                boolean isLegacyApiKey = K_BAILIAN_API_KEY.equals(key) && legacyDisk.startsWith("sk-");
                boolean isLegacyWorkspace = K_BAILIAN_WORKSPACE_ID.equals(key)
                        && legacyDisk.length() <= 64 && legacyDisk.matches("[A-Za-z0-9_-]+");
                if (isLegacyApiKey || isLegacyWorkspace) {
                    prefs.edit().remove(key).commit();
                    sessionSecrets.put(key, legacyDisk);
                    return legacyDisk;
                }
            }
            return defaultValue;
        }
        String stored = prefs.getString(key, null);
        if (stored == null) {
            String mem = sessionSecrets.get(key);
            return mem != null && !mem.isEmpty() ? mem : defaultValue;
        }
        if (encrypted) {
            return stored;
        }
        String mem = sessionSecrets.get(key);
        if (mem != null && !mem.isEmpty()) {
            return mem;
        }
        try {
            return decryptWithAesGcm(fallbackKey, stored);
        } catch (Throwable error) {
            // 透明迁移旧版本地明文兜底 AES 密钥或旧版明文 API Key
            String migrated = tryMigrateLegacySecret(key, stored);
            if (migrated != null) {
                return migrated;
            }
            Logger.w(TAG, "AndroidKeyStore 兜底解密失败，返回默认值: " + key, error);
            return defaultValue;
        }
    }

    private void putSecret(String key, String value) {
        if (value == null || value.trim().isEmpty()) {
            sessionSecrets.remove(key);
            prefs.edit().remove(key).commit();
            return;
        }
        if (encrypted) {
            prefs.edit().putString(key, value).commit();
            return;
        }
        if (fallbackKey == null) {
            // 安全底线：Keystore 完全不可用时绝不以明文落盘，仅保存在当前进程内存会话
            sessionSecrets.put(key, value);
            prefs.edit().remove(key).commit();
            Logger.w(TAG, "Keystore 不可用，拒绝明文写入磁盘，密钥仅本次会话有效: " + key);
            return;
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, fallbackKey);
            byte[] iv = cipher.getIV();
            byte[] cipherText = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] merged = new byte[1 + iv.length + cipherText.length];
            merged[0] = (byte) iv.length;
            System.arraycopy(iv, 0, merged, 1, iv.length);
            System.arraycopy(cipherText, 0, merged, 1 + iv.length, cipherText.length);
            prefs.edit().putString(key, Base64.encodeToString(merged, Base64.NO_WRAP)).commit();
            sessionSecrets.remove(key);
        } catch (Throwable error) {
            Logger.e(TAG, "AndroidKeyStore 兜底加密失败，密钥仅保留本次内存会话: " + key, error);
            sessionSecrets.put(key, value);
            prefs.edit().remove(key).commit();
        }
    }

    private String tryMigrateLegacySecret(String key, String stored) {
        SecretKey legacyKey = loadLegacyAesKeyIfPresent(appContext);
        if (legacyKey != null) {
            try {
                String plain = decryptLegacyAesGcm(legacyKey, stored);
                putSecret(key, plain);
                cleanupLegacyKeyIfMigrated();
                return plain;
            } catch (Throwable ignored) {
                // ignore and check legacy plaintext below
            }
        }
        if (stored.startsWith("sk-")) {
            putSecret(key, stored);
            return stored;
        }
        return null;
    }

    private void cleanupLegacyKeyIfMigrated() {
        try {
            // 检查两个核心密钥是否均已不在旧密文格式后再清除 hx_fallback_key
            String api = prefs.getString(K_BAILIAN_API_KEY, null);
            String ws = prefs.getString(K_BAILIAN_WORKSPACE_ID, null);
            boolean apiOk = api == null || canDecryptWithKeystore(api);
            boolean wsOk = ws == null || canDecryptWithKeystore(ws);
            if (apiOk && wsOk) {
                appContext.getSharedPreferences(KEY_FILE, Context.MODE_PRIVATE).edit().clear().commit();
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean canDecryptWithKeystore(String encoded) {
        try {
            decryptWithAesGcm(fallbackKey, encoded);
            return true;
        } catch (Throwable error) {
            return false;
        }
    }

    private static String decryptWithAesGcm(SecretKey key, String stored) throws Exception {
        byte[] raw = Base64.decode(stored, Base64.NO_WRAP);
        if (raw.length < 2) {
            throw new IllegalArgumentException("ciphertext too short");
        }
        int ivLen = raw[0] & 0xFF;
        if (ivLen < 8 || ivLen > 32 || raw.length <= 1 + ivLen) {
            throw new IllegalArgumentException("invalid iv header");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, raw, 1, ivLen));
        byte[] plain = cipher.doFinal(raw, 1 + ivLen, raw.length - 1 - ivLen);
        return new String(plain, StandardCharsets.UTF_8);
    }

    private static String decryptLegacyAesGcm(SecretKey key, String stored) throws Exception {
        byte[] raw = Base64.decode(stored, Base64.NO_WRAP);
        if (raw.length <= GCM_IV_LENGTH) {
            throw new IllegalArgumentException("legacy ciphertext too short");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, raw, 0, GCM_IV_LENGTH));
        byte[] plain = cipher.doFinal(raw, GCM_IV_LENGTH, raw.length - GCM_IV_LENGTH);
        return new String(plain, StandardCharsets.UTF_8);
    }

    private static SecretKey loadLegacyAesKeyIfPresent(Context app) {
        try {
            SharedPreferences keyPrefs = app.getSharedPreferences(KEY_FILE, Context.MODE_PRIVATE);
            String encoded = keyPrefs.getString(KEY_AES, null);
            if (encoded == null || encoded.isEmpty()) {
                return null;
            }
            byte[] raw = Base64.decode(encoded, Base64.NO_WRAP);
            return new SecretKeySpec(raw, "AES");
        } catch (Throwable error) {
            return null;
        }
    }

    private static SecretKey loadOrCreateKeystoreFallbackKey() {
        try {
            KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
            ks.load(null);
            if (ks.containsAlias(KEYSTORE_FALLBACK_ALIAS)) {
                try {
                    java.security.Key existing = ks.getKey(KEYSTORE_FALLBACK_ALIAS, null);
                    if (existing instanceof SecretKey) {
                        return (SecretKey) existing;
                    }
                    ks.deleteEntry(KEYSTORE_FALLBACK_ALIAS);
                } catch (java.security.UnrecoverableKeyException error) {
                    Logger.w(TAG, "Keystore 兜底别名损坏，清理后重建", error);
                    ks.deleteEntry(KEYSTORE_FALLBACK_ALIAS);
                }
            }
            KeyGenerator generator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
            generator.init(new KeyGenParameterSpec.Builder(
                    KEYSTORE_FALLBACK_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(AES_KEY_BITS)
                    .build());
            return generator.generateKey();
        } catch (Throwable error) {
            Logger.e(TAG, "初始化 AndroidKeyStore 兜底密钥失败", error);
            return null;
        }
    }
}
