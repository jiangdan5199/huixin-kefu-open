package com.huixin.outbound.service.ai;

import android.content.Context;
import android.content.res.AssetManager;

import com.huixin.outbound.util.Logger;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Prompt 模板加载与渲染：模板位于 assets/prompts/*.txt，占位符形如 {{variable}}。
 */
public final class PromptTemplates {

    private static final String TAG = "PromptTemplates";
    private static final String DIR = "prompts/";

    public static final String SYSTEM_PROMPT_MAIN = "system_prompt_main.txt";
    public static final String PERSONA_PATCH = "persona_patch.txt";
    public static final String INTENT_CLASSIFIER = "intent_classifier.txt";
    public static final String POST_CALL_INTENT = "post_call_intent.txt";

    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();

    private PromptTemplates() {
    }

    /** 读取模板原文（带缓存）。 */
    public static String load(Context context, String fileName) {
        String cached = CACHE.get(fileName);
        if (cached != null) {
            return cached;
        }
        String content = readAsset(context, DIR + fileName);
        if (content != null) {
            CACHE.put(fileName, content);
        }
        return content == null ? "" : content;
    }

    /** 用变量表渲染模板；未提供的占位符替换为空串。 */
    public static String render(String template, Map<String, String> variables) {
        if (template == null || template.isEmpty()) {
            return "";
        }
        Map<String, String> safe = variables == null ? new HashMap<>() : variables;
        StringBuilder builder = new StringBuilder(template.length() + 256);
        int index = 0;
        while (index < template.length()) {
            int open = template.indexOf("{{", index);
            if (open < 0) {
                builder.append(template, index, template.length());
                break;
            }
            int close = template.indexOf("}}", open + 2);
            if (close < 0) {
                builder.append(template, index, template.length());
                break;
            }
            builder.append(template, index, open);
            String key = template.substring(open + 2, close).trim();
            String value = safe.get(key);
            builder.append(value == null ? "" : value);
            index = close + 2;
        }
        return builder.toString();
    }

    public static Map<String, String> vars(String... keyValues) {
        Map<String, String> map = new HashMap<>();
        if (keyValues == null) {
            return map;
        }
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put(keyValues[i], keyValues[i + 1] == null ? "" : keyValues[i + 1]);
        }
        return map;
    }

    private static String readAsset(Context context, String path) {
        AssetManager assets = context.getApplicationContext().getAssets();
        try (InputStream in = assets.open(path); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException error) {
            Logger.e(TAG, "read prompt asset failed: " + path, error);
            return null;
        }
    }
}
