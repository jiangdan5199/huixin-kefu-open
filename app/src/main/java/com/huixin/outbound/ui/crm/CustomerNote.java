package com.huixin.outbound.ui.crm;

import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;
import com.huixin.outbound.util.JsonUtil;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

/**
 * 客户跟进记录：存储在 {@code customers.notesJson} 数组中，最新记录排在最前。
 */
public final class CustomerNote {

    private static final Type LIST_TYPE = new TypeToken<List<CustomerNote>>() {
    }.getType();

    @SerializedName("text")
    public String text = "";
    @SerializedName("createdAt")
    public long createdAt;

    public CustomerNote() {
    }

    public CustomerNote(String text, long createdAt) {
        this.text = text == null ? "" : text;
        this.createdAt = createdAt;
    }

    /** 解析跟进记录；兼容早期仅存纯字符串数组的写法。 */
    public static List<CustomerNote> parse(String notesJson) {
        List<CustomerNote> result = new ArrayList<>();
        List<CustomerNote> parsed = JsonUtil.fromJsonList(notesJson, LIST_TYPE);
        for (CustomerNote note : parsed) {
            if (note != null && note.text != null && !note.text.trim().isEmpty()) {
                result.add(note);
            }
        }
        if (!result.isEmpty()) {
            return result;
        }
        for (String text : JsonUtil.toStringList(notesJson)) {
            if (!text.trim().isEmpty()) {
                result.add(new CustomerNote(text, 0L));
            }
        }
        return result;
    }

    /** 序列化为 JSON 数组，失败时回退为空数组。 */
    public static String serialize(List<CustomerNote> notes) {
        String json = JsonUtil.toJson(notes == null ? new ArrayList<CustomerNote>() : notes);
        return json == null || json.isEmpty() ? "[]" : json;
    }

    /** 最新一条跟进记录文本，没有则返回空串。 */
    public static String latestText(String notesJson) {
        List<CustomerNote> notes = parse(notesJson);
        return notes.isEmpty() ? "" : notes.get(0).text;
    }
}
