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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 槽位提取：从客户语句中按槽位名做轻量规则抽取。
 *
 * <p>抽取规则（城市词典、各类正则）全部来自 assets/prompts/slot_extractors.json，
 * 不在代码中硬编码业务词典。仅用于通话中实时填充「已采集槽位」，
 * 最终槽位以挂断后质检模型输出为准。
 */
public final class SlotExtractor {

    private static final String TAG = "SlotExtractor";
    private static final String ASSET = "prompts/slot_extractors.json";

    /** 单条抽取规则。 */
    private static final class Rule {
        final List<String> nameKeywords;
        final Pattern pattern;
        final List<String> dictionary;

        Rule(List<String> nameKeywords, Pattern pattern, List<String> dictionary) {
            this.nameKeywords = nameKeywords;
            this.pattern = pattern;
            this.dictionary = dictionary;
        }
    }

    private static volatile List<Rule> rules = Collections.emptyList();
    private static volatile boolean loaded;

    private SlotExtractor() {
    }

    /** 加载抽取规则（幂等，建议在应用启动或首次使用时调用）。 */
    public static synchronized void init(Context context) {
        if (loaded) {
            return;
        }
        List<Rule> parsed = new ArrayList<>();
        try (InputStream in = context.getApplicationContext().getAssets().open(ASSET);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            JSONObject root = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            JSONArray array = root.optJSONArray("slots");
            if (array != null) {
                for (int i = 0; i < array.length(); i++) {
                    JSONObject item = array.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    List<String> keywords = toStringList(item.optJSONArray("nameKeywords"));
                    String type = item.optString("type", "");
                    if ("dictionary".equals(type)) {
                        parsed.add(new Rule(keywords, null, toStringList(item.optJSONArray("values"))));
                    } else {
                        String pattern = item.optString("pattern", "");
                        if (!pattern.isEmpty()) {
                            parsed.add(new Rule(keywords, Pattern.compile(pattern), null));
                        }
                    }
                }
            }
            rules = parsed;
            loaded = true;
            Logger.i(TAG, "slot rules loaded: " + parsed.size());
        } catch (Exception error) {
            Logger.e(TAG, "load " + ASSET + " failed", error);
        }
    }

    private static List<String> toStringList(JSONArray array) {
        List<String> values = new ArrayList<>();
        if (array == null) {
            return values;
        }
        for (int i = 0; i < array.length(); i++) {
            String value = array.optString(i, "");
            if (!value.isEmpty()) {
                values.add(value);
            }
        }
        return values;
    }

    /**
     * 按槽位名尝试抽取。
     *
     * @return 抽取到的值；未命中返回 null
     */
    public static String extract(String slotName, String customerText) {
        if (slotName == null || customerText == null || customerText.trim().isEmpty() || !loaded) {
            return null;
        }
        String name = slotName.trim();
        String text = customerText.trim();
        for (Rule rule : rules) {
            if (!matchesName(rule, name)) {
                continue;
            }
            if (rule.dictionary != null) {
                for (String value : rule.dictionary) {
                    if (text.contains(value)) {
                        return value;
                    }
                }
                return null;
            }
            if (rule.pattern != null) {
                Matcher matcher = rule.pattern.matcher(text);
                String lastMatch = null;
                while (matcher.find()) {
                    lastMatch = matcher.group(0);
                }
                return lastMatch;
            }
        }
        return null;
    }

    private static boolean matchesName(Rule rule, String slotName) {
        for (String keyword : rule.nameKeywords) {
            if (slotName.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /** 批量更新已采集槽位（同一通电话中客户改口/纠偏时允许覆盖最新值）。 */
    public static void update(Map<String, String> collected, String slotsSpec, String customerText) {
        if (collected == null || slotsSpec == null || customerText == null) {
            return;
        }
        for (String slot : slotsSpec.split("[,，、\\s]+")) {
            String name = slot.trim();
            if (name.isEmpty()) {
                continue;
            }
            String value = extract(name, customerText);
            if (value != null && !value.trim().isEmpty()) {
                collected.put(name, value.trim());
            }
        }
    }

    /** 判断当前阶段的必填槽位是否已全部采集（支持“城市/所在城市”等常见别名归一化匹配）。 */
    public static boolean allCollected(String slotsSpec, Map<String, String> collected) {
        if (slotsSpec == null || slotsSpec.trim().isEmpty()) {
            return true;
        }
        Map<String, String> safe = collected == null ? new LinkedHashMap<>() : collected;
        for (String slot : slotsSpec.split("[,，、\\s]+")) {
            String name = slot.trim();
            if (!name.isEmpty() && !hasSlotMatch(safe, name)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasSlotMatch(Map<String, String> safe, String requiredSlot) {
        String direct = safe.get(requiredSlot);
        if (direct != null && !direct.trim().isEmpty()) {
            return true;
        }
        for (Map.Entry<String, String> entry : safe.entrySet()) {
            String key = entry.getKey();
            String val = entry.getValue();
            if (key == null || val == null || val.trim().isEmpty()) {
                continue;
            }
            if ((key.contains("城市") && requiredSlot.contains("城市"))
                    || (key.contains("预算") && requiredSlot.contains("预算"))
                    || (key.contains("称呼") && requiredSlot.contains("称呼"))) {
                return true;
            }
        }
        return false;
    }

    /** 把已采集槽位格式化为 Prompt 变量。 */
    public static String format(Map<String, String> collected) {
        if (collected == null || collected.isEmpty()) {
            return "暂无";
        }
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : collected.entrySet()) {
            if (builder.length() > 0) {
                builder.append("；");
            }
            builder.append(entry.getKey()).append("=").append(entry.getValue());
        }
        return builder.toString();
    }
}
