package com.huixin.outbound.service.call;

import android.content.Context;

import com.huixin.outbound.util.Logger;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * 转写关键节点关键词检测：从 {@code assets/markers/markers.json} 加载规则并判定每句话的命中类型。
 */
final class CallMarkerDetector {

    private static final String TAG = "CallMarkers";
    private final Map<String, List<String>> markerKeywords = new HashMap<>();

    void load(Context context) {
        markerKeywords.clear();
        try (InputStream in = context.getApplicationContext().getAssets().open("markers/markers.json");
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            JSONObject root = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONArray array = root.optJSONArray(key);
                if (array == null) {
                    continue;
                }
                List<String> values = new ArrayList<>();
                for (int i = 0; i < array.length(); i++) {
                    String value = array.optString(i, "");
                    if (!value.isEmpty()) {
                        values.add(value);
                    }
                }
                markerKeywords.put(key, values);
            }
            Logger.i(TAG, "marker keywords loaded: " + markerKeywords.size());
        } catch (Exception error) {
            Logger.w(TAG, "load marker keywords failed", error);
        }
    }

    String detect(String text) {
        if (text == null || text.isEmpty() || markerKeywords.isEmpty()) {
            return TranscriptLine.MARKER_NONE;
        }
        if (containsAny(text, markerKeywords.get(TranscriptLine.MARKER_PRICE))) {
            return TranscriptLine.MARKER_PRICE;
        }
        if (containsAny(text, markerKeywords.get(TranscriptLine.MARKER_OBJECTION))) {
            return TranscriptLine.MARKER_OBJECTION;
        }
        if (containsAny(text, markerKeywords.get(TranscriptLine.MARKER_KB_HIT))) {
            return TranscriptLine.MARKER_KB_HIT;
        }
        if (containsAny(text, markerKeywords.get(TranscriptLine.MARKER_HIGH_INTENT))) {
            return TranscriptLine.MARKER_HIGH_INTENT;
        }
        return TranscriptLine.MARKER_NONE;
    }

    private static boolean containsAny(String text, List<String> keywords) {
        if (keywords == null) {
            return false;
        }
        for (String keyword : keywords) {
            if (keyword != null && !keyword.isEmpty() && text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
