package com.huixin.outbound.util;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON 工具：共享 {@link Gson} 单例，任何畸形输入都不抛异常，返回空集合或 null 并记录日志。
 */
public final class JsonUtil {

    private static final String TAG = "JsonUtil";
    private static final Gson GSON = new Gson();

    private static final Type STRING_LIST_TYPE = new TypeToken<List<String>>() {
    }.getType();
    private static final Type STRING_MAP_TYPE = new TypeToken<Map<String, String>>() {
    }.getType();

    private JsonUtil() {
    }

    public static Gson get() {
        return GSON;
    }

    /**
     * 序列化为 JSON 字符串，失败返回空串。
     */
    public static String toJson(Object value) {
        if (value == null) {
            return "";
        }
        try {
            return GSON.toJson(value);
        } catch (Throwable error) {
            Logger.w(TAG, "JSON 序列化失败: " + value.getClass().getName(), error);
            return "";
        }
    }

    /**
     * 反序列化为对象，失败或空输入返回 null。
     */
    public static <T> T fromJson(String json, Class<T> clazz) {
        if (json == null || json.trim().isEmpty() || clazz == null) {
            return null;
        }
        try {
            return GSON.fromJson(json, clazz);
        } catch (Throwable error) {
            Logger.w(TAG, "JSON 反序列化失败: " + clazz.getName(), error);
            return null;
        }
    }

    /**
     * 反序列化为列表，失败或空输入返回空列表。
     */
    public static <T> List<T> fromJsonList(String json, Type type) {
        List<T> empty = new ArrayList<>();
        if (json == null || json.trim().isEmpty() || type == null) {
            return empty;
        }
        try {
            List<T> result = GSON.fromJson(json, type);
            return result == null ? empty : result;
        } catch (Throwable error) {
            Logger.w(TAG, "JSON 列表反序列化失败", error);
            return empty;
        }
    }

    /**
     * 解析字符串数组 JSON，失败返回空列表。
     */
    public static List<String> toStringList(String json) {
        List<String> result = new ArrayList<>();
        List<String> parsed = fromJsonList(json, STRING_LIST_TYPE);
        for (String item : parsed) {
            if (item != null) {
                result.add(item);
            }
        }
        return result;
    }

    /**
     * 序列化字符串列表，空列表返回 "[]"。
     */
    public static String fromStringList(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "[]";
        }
        String json = toJson(values);
        return json.isEmpty() ? "[]" : json;
    }

    /**
     * 解析字符串字典 JSON，失败返回空字典。
     */
    public static Map<String, String> toStringMap(String json) {
        Map<String, String> result = new LinkedHashMap<>();
        if (json == null || json.trim().isEmpty()) {
            return result;
        }
        try {
            Map<String, String> parsed = GSON.fromJson(json, STRING_MAP_TYPE);
            if (parsed == null) {
                return result;
            }
            for (Map.Entry<String, String> entry : parsed.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    result.put(entry.getKey(), entry.getValue());
                }
            }
            return result;
        } catch (Throwable error) {
            Logger.w(TAG, "JSON 字典反序列化失败", error);
            return result;
        }
    }

    /**
     * 序列化字符串字典，空字典返回 "{}"。
     */
    public static String fromStringMap(Map<String, String> values) {
        if (values == null || values.isEmpty()) {
            return "{}";
        }
        String json = toJson(values);
        return json.isEmpty() ? "{}" : json;
    }
}
