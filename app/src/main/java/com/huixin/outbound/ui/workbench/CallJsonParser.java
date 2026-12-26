package com.huixin.outbound.ui.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.huixin.outbound.service.call.TranscriptLine;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 通话明细 JSON 的容错解析：任何畸形内容都退化为空集合，绝不抛异常。
 *
 * <p>兼容写法：startMs 既接受毫秒数字，也接受 "mm:ss" 时间串；转写条目若带 kbHit 字段则视为知识库命中标记。
 */
public final class CallJsonParser {

    private static final String TAG = "CallJsonParser";

    private static final String KEY_ROLE = "role";
    private static final String KEY_TEXT = "text";
    private static final String KEY_START_MS = "startMs";
    private static final String KEY_TIME = "time";
    private static final String KEY_MARKER = "marker";
    private static final String KEY_KB_HIT = "kbHit";
    private static final String KEY_REASONING = "reasoning";
    private static final String KEY_LABEL = "label";
    private static final String KEY_SCORE = "score";

    private static final String[] NOTE_TEXT_KEYS = {"text", "content", "note", "remark", "desc"};

    private CallJsonParser() {
    }

    /** 4 维意向评分： [{"label":"需求明确度","score":96}, ...] */
    public static List<IntentDim> parseDims(String json) {
        List<IntentDim> result = new ArrayList<>();
        JsonArray array = readArray(json);
        if (array == null) {
            return result;
        }
        for (JsonElement element : array) {
            if (element == null || !element.isJsonObject()) {
                continue;
            }
            JsonObject object = element.getAsJsonObject();
            String label = readString(object, KEY_LABEL);
            if (label.isEmpty()) {
                continue;
            }
            result.add(new IntentDim(label, (int) readLong(object, KEY_SCORE)));
        }
        return result;
    }

    /** 槽位： {"所在城市":"杭州", ...} */
    public static Map<String, String> parseSlots(String json) {
        Map<String, String> result = new LinkedHashMap<>();
        JsonObject object = readObject(json);
        if (object == null) {
            return result;
        }
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            String key = entry.getKey();
            JsonElement value = entry.getValue();
            if (key == null || key.trim().isEmpty() || value == null || value.isJsonNull()) {
                continue;
            }
            String text = value.isJsonPrimitive() ? value.getAsString() : value.toString();
            if (text != null && !text.trim().isEmpty()) {
                result.put(key, text.trim());
            }
        }
        return result;
    }

    /** 转写： [{"role":"ai|customer","text":"...","startMs":0,"marker":""}] */
    public static List<TranscriptLine> parseTranscript(String json) {
        List<TranscriptLine> result = new ArrayList<>();
        JsonArray array = readArray(json);
        if (array == null) {
            return result;
        }
        for (JsonElement element : array) {
            if (element == null || !element.isJsonObject()) {
                continue;
            }
            JsonObject object = element.getAsJsonObject();
            String text = readString(object, KEY_TEXT);
            if (text.isEmpty()) {
                continue;
            }
            String role = readString(object, KEY_ROLE);
            long startMs = readLong(object, KEY_START_MS);
            if (startMs <= 0L) {
                startMs = parseClockToMs(readString(object, KEY_TIME));
            }
            String marker = readString(object, KEY_MARKER);
            if (marker.isEmpty() && !readString(object, KEY_KB_HIT).isEmpty()) {
                marker = TranscriptLine.MARKER_KB_HIT;
            }
            String reasoning = readString(object, KEY_REASONING);
            result.add(new TranscriptLine(role.isEmpty() ? TranscriptLine.ROLE_SYSTEM : role,
                    text, startMs, marker, reasoning));
        }
        return result;
    }

    /** 跟进记录：既接受字符串数组，也接受 [{"time":"...","text":"..."}] 对象数组。 */
    public static List<String> parseNotes(String json) {
        List<String> result = new ArrayList<>();
        JsonArray array = readArray(json);
        if (array == null) {
            return result;
        }
        for (JsonElement element : array) {
            if (element == null || element.isJsonNull()) {
                continue;
            }
            if (element.isJsonPrimitive()) {
                String text = element.getAsString();
                if (text != null && !text.trim().isEmpty()) {
                    result.add(text.trim());
                }
                continue;
            }
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject object = element.getAsJsonObject();
            String text = "";
            for (String key : NOTE_TEXT_KEYS) {
                text = readString(object, key);
                if (!text.isEmpty()) {
                    break;
                }
            }
            if (text.isEmpty()) {
                continue;
            }
            String time = readString(object, KEY_TIME);
            if (time.isEmpty() && object.has("createdAt")) {
                try {
                    long createdAt = object.get("createdAt").getAsLong();
                    if (createdAt > 0L) {
                        time = com.huixin.outbound.util.TimeUtil.formatRelative(createdAt);
                    }
                } catch (RuntimeException ignored) {
                    // 忽略异常时间戳
                }
            }
            result.add(time.isEmpty() ? text : time + " · " + text);
        }
        return result;
    }

    private static JsonArray readArray(String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            JsonElement element = JsonUtil.get().fromJson(json, JsonElement.class);
            return element != null && element.isJsonArray() ? element.getAsJsonArray() : null;
        } catch (Throwable error) {
            Logger.w(TAG, "JSON 数组解析失败，已退化为空列表", error);
            return null;
        }
    }

    private static JsonObject readObject(String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            JsonElement element = JsonUtil.get().fromJson(json, JsonElement.class);
            return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
        } catch (Throwable error) {
            Logger.w(TAG, "JSON 对象解析失败，已退化为空字典", error);
            return null;
        }
    }

    private static String readString(JsonObject object, String key) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return "";
        }
        String value = element.getAsString();
        return value == null ? "" : value.trim();
    }

    private static long readLong(JsonObject object, String key) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return 0L;
        }
        try {
            return Math.max(0L, element.getAsLong());
        } catch (Throwable error) {
            Logger.w(TAG, "数值字段解析失败: " + key);
            return 0L;
        }
    }

    /** "01:11" / "00:02" → 毫秒；非法返回 0。 */
    private static long parseClockToMs(String clock) {
        if (clock == null || clock.isEmpty()) {
            return 0L;
        }
        String[] parts = clock.split(":");
        if (parts.length < 2) {
            return 0L;
        }
        try {
            long minutes = Long.parseLong(parts[0].trim());
            long seconds = Long.parseLong(parts[1].trim());
            return Math.max(0L, (minutes * 60L + seconds) * 1000L);
        } catch (NumberFormatException error) {
            return 0L;
        }
    }
}
