package com.huixin.outbound.service.ai;

import android.content.Context;

import com.huixin.outbound.util.Logger;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * AI 运行时文案与内置系统意图配置（来自 assets/prompts/system_intents.json）。
 *
 * <p>把「内置系统意图」与「每轮动态指令」从代码中抽出，便于运营侧直接调整，无需改代码。
 */
public final class AiRuntimeConfig {

    private static final String TAG = "AiRuntimeConfig";
    private static final String ASSET = "prompts/system_intents.json";

    /** 内置系统意图。 */
    public static final class SystemIntent {
        public final String id;
        public final String name;
        public final String triggerExamples;
        public final String actionType;

        SystemIntent(String id, String name, String triggerExamples, String actionType) {
            this.id = id;
            this.name = name;
            this.triggerExamples = triggerExamples;
            this.actionType = actionType;
        }
    }

    private static volatile AiRuntimeConfig instance;

    private final List<SystemIntent> systemIntents = new ArrayList<>();
    private JSONObject turnInstructions = new JSONObject();

    private AiRuntimeConfig(Context context) {
        load(context);
    }

    private AiRuntimeConfig(List<SystemIntent> intents) {
        if (intents != null) {
            systemIntents.addAll(intents);
        }
    }

    static AiRuntimeConfig forTest(List<SystemIntent> intents) {
        return new AiRuntimeConfig(intents);
    }

    public static AiRuntimeConfig get(Context context) {
        if (instance == null) {
            synchronized (AiRuntimeConfig.class) {
                if (instance == null) {
                    instance = new AiRuntimeConfig(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private void load(Context context) {
        try (InputStream in = context.getAssets().open(ASSET);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            JSONObject root = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            JSONArray array = root.optJSONArray("systemIntents");
            if (array != null) {
                for (int i = 0; i < array.length(); i++) {
                    JSONObject item = array.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    systemIntents.add(new SystemIntent(
                            item.optString("intentId", ""),
                            item.optString("intentName", ""),
                            item.optString("triggerExamples", ""),
                            item.optString("actionType", "")));
                }
            }
            JSONObject instructions = root.optJSONObject("turnInstructions");
            if (instructions != null) {
                turnInstructions = instructions;
            }
            Logger.i(TAG, "system intents loaded: " + systemIntents.size());
        } catch (Exception error) {
            Logger.e(TAG, "load " + ASSET + " failed", error);
        }
    }

    public List<SystemIntent> systemIntents() {
        return Collections.unmodifiableList(systemIntents);
    }

    /** 读取每轮动态指令文案；缺失时返回兜底值。 */
    public String instruction(String key, String fallback) {
        String value = turnInstructions.optString(key, "");
        return value.isEmpty() ? fallback : value;
    }
}
