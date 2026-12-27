package com.huixin.outbound.service.ai;

import com.huixin.outbound.data.prefs.SecurePrefsManager;

/**
 * 阿里云百炼接入配置：ASR / LLM / TTS 共用同一 API Key 与业务空间。
 *
 * <p>推荐全部部署在华北2（北京），避免跨区网络抖动。
 */
public final class BailianConfig {

    /** WebSocket 双向流式端点（ASR 与 TTS 共用）。 */
    private static final String WS_HOST_TEMPLATE = "wss://%s.%s.maas.aliyuncs.com/api-ws/v1/inference";

    /** OpenAI 兼容流式对话端点。 */
    private static final String CHAT_HOST_TEMPLATE = "https://%s.%s.maas.aliyuncs.com/compatible-mode/v1/chat/completions";

    /** 未填写业务空间时的公共域名（实测可用）。 */
    private static final String WS_LEGACY = "wss://dashscope.aliyuncs.com/api-ws/v1/inference";
    private static final String CHAT_LEGACY = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions";

    private static final String REGION_BEIJING = "cn-beijing";
    private static final String REGION_SINGAPORE = "ap-southeast-1";

    private final String apiKey;
    private final String workspaceId;
    private final String region;
    private final String asrModel;
    private final String llmModel;
    private final String ttsModel;
    private final int ttsSampleRate;
    private final String ttsVoice;
    private final String ttsInstruction;
    private final float llmTemperature;
    private final int llmMaxTokens;

    private BailianConfig(String apiKey, String workspaceId, String region, String asrModel, String llmModel,
                          String ttsModel, int ttsSampleRate, String ttsVoice, String ttsInstruction,
                          float llmTemperature, int llmMaxTokens) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        String trimmedWs = workspaceId == null ? "" : workspaceId.trim();
        this.workspaceId = validateWorkspaceId(trimmedWs) == null ? trimmedWs : "";
        this.region = region;
        this.asrModel = asrModel;
        this.llmModel = llmModel;
        this.ttsModel = ttsModel;
        this.ttsSampleRate = ttsSampleRate;
        this.ttsVoice = ttsVoice;
        this.ttsInstruction = ttsInstruction;
        this.llmTemperature = llmTemperature;
        this.llmMaxTokens = llmMaxTokens;
    }

    public static BailianConfig from(SecurePrefsManager prefs) {
        return createDraft(
                prefs.getBailianApiKey(),
                prefs.getBailianWorkspaceId(),
                prefs.getBailianRegion(),
                prefs.getAsrModel(),
                prefs.getLlmModel(),
                prefs.getTtsModel(),
                prefs);
    }

    /** 纯 JVM 单测专用构造器。 */
    static BailianConfig createForTest(String apiKey, String region, String asrModel, String llmModel, String ttsModel) {
        return new BailianConfig(apiKey, "", region, asrModel, llmModel, ttsModel, 8000,
                TtsVoiceCatalog.DEFAULT_QWEN_VOICE, "", 0.72f, 90);
    }

    /** 基于表单草稿构造临时配置，用于保存前连通性实测。 */
    public static BailianConfig createDraft(String apiKey, String workspaceId, String region,
                                            String asrModel, String llmModel, String ttsModel,
                                            SecurePrefsManager prefs) {
        return new BailianConfig(
                apiKey,
                workspaceId,
                normalizeRegion(region),
                asrModel,
                llmModel,
                ttsModel,
                prefs.getTtsSampleRate(),
                TtsVoiceCatalog.resolveApiVoice(prefs.getTtsVoice(), ttsModel),
                prefs.getTtsInstruction(),
                prefs.getLlmTemperature(),
                prefs.getLlmMaxTokens());
    }

    private static String normalizeRegion(String region) {
        if (region == null || region.trim().isEmpty()) {
            return REGION_BEIJING;
        }
        String value = region.trim();
        if (REGION_SINGAPORE.equals(value)) {
            return REGION_SINGAPORE;
        }
        return REGION_BEIJING;
    }

    public boolean isConfigured() {
        return apiKey != null && !apiKey.trim().isEmpty();
    }

    /** API Key（仅用于校验指纹计算，严禁打印到日志）。 */
    public String getApiKey() {
        return apiKey == null ? "" : apiKey;
    }

    public boolean hasWorkspaceId() {
        return workspaceId != null && !workspaceId.trim().isEmpty();
    }

    public String authorizationHeader() {
        return "Bearer " + apiKey;
    }

    /** WebSocket 端点：填写了业务空间则用专属域名，否则回退到公共域名。 */
    public String websocketUrl() {
        if (!hasWorkspaceId()) {
            return WS_LEGACY;
        }
        return String.format(WS_HOST_TEMPLATE, workspaceId, region);
    }

    /** 对话端点：填写了业务空间则用专属域名，否则回退到公共域名。 */
    public String chatCompletionsUrl() {
        if (!hasWorkspaceId()) {
            return CHAT_LEGACY;
        }
        return String.format(CHAT_HOST_TEMPLATE, workspaceId, region);
    }

    public String getAsrModel() {
        return asrModel;
    }

    public String getLlmModel() {
        return llmModel;
    }

    public String getTtsModel() {
        return ttsModel;
    }

    public int getTtsSampleRate() {
        return ttsSampleRate;
    }

    public String getTtsVoice() {
        return ttsVoice;
    }

    public String getTtsInstruction() {
        return ttsInstruction;
    }

    public float getLlmTemperature() {
        return llmTemperature;
    }

    public int getLlmMaxTokens() {
        return llmMaxTokens;
    }

    /** ASR 采样率：8kHz 模型与蓝牙 HFP SCO 零重采样直连。 */
    public int getAsrSampleRate() {
        return asrModel != null && asrModel.contains("8k") ? 8000 : 16000;
    }

    public String getRegion() {
        return region;
    }

    public String getWorkspaceId() {
        return workspaceId == null ? "" : workspaceId;
    }

    /** 校验 API Key 仅含可见 ASCII 字符且以 sk- 开头（允许空值表示清空配置）。 */
    public static String validateApiKey(String rawKey) {
        String key = rawKey == null ? "" : rawKey.trim();
        if (key.isEmpty()) {
            return null;
        }
        if (!key.startsWith("sk-")) {
            return "API Key 格式有误，应以 sk- 开头";
        }
        if (!isVisibleAscii(key)) {
            return "API Key 包含空格或非 ASCII 字符，请重新粘贴";
        }
        return null;
    }

    /** 校验 WorkspaceId 仅含字母、数字、连字符或下划线，防止 URL authority/路径注入。 */
    public static String validateWorkspaceId(String rawWorkspaceId) {
        String id = rawWorkspaceId == null ? "" : rawWorkspaceId.trim();
        if (id.isEmpty()) {
            return null;
        }
        if (id.length() > 64 || !id.matches("[A-Za-z0-9_-]+")) {
            return "WorkspaceId 仅支持字母、数字、连字符或下划线";
        }
        return null;
    }

    private static boolean isVisibleAscii(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x20 || c >= 0x7f) {
                return false;
            }
        }
        return true;
    }
}
