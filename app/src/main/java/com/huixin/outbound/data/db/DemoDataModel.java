package com.huixin.outbound.data.db;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 演示数据文件（{@code assets/demo/demo_data.json}）的结构定义，以及已写入演示数据的主键记录。
 *
 * <p>字段名与 JSON 键通过 {@code @SerializedName} 显式绑定，防止 R8 混淆破坏反序列化；仅供 {@link DemoDataSeeder} 使用。
 */
final class DemoDataModel {

    private DemoDataModel() {
    }

    // ---------------- 演示数据 ID 记录 ----------------

    static final class DemoIds {
        @SerializedName("agents")
        List<Long> agents = new ArrayList<>();
        @SerializedName("customers")
        List<Long> customers = new ArrayList<>();
        @SerializedName("tasks")
        List<Long> tasks = new ArrayList<>();
        @SerializedName("records")
        List<Long> records = new ArrayList<>();
        @SerializedName("docs")
        List<Long> docs = new ArrayList<>();
        @SerializedName("callbacks")
        List<Long> callbacks = new ArrayList<>();
    }

    // ---------------- 演示数据文件结构 ----------------

    static final class DemoData {
        @SerializedName("agent")
        DemoAgent agent;
        @SerializedName("customers")
        List<DemoCustomer> customers;
        @SerializedName("tasks")
        List<DemoTask> tasks;
        @SerializedName("records")
        List<DemoRecord> records;
        @SerializedName("docs")
        List<DemoDoc> docs;
        @SerializedName("callbacks")
        List<DemoCallback> callbacks;
    }

    static final class DemoAgent {
        @SerializedName("name")
        String name;
        @SerializedName("shortName")
        String shortName;
        @SerializedName("avatar")
        String avatar;
        @SerializedName("scenario")
        String scenario;
        @SerializedName("voiceId")
        String voiceId;
        @SerializedName("dialect")
        String dialect;
        @SerializedName("bgAudio")
        String bgAudio;
        @SerializedName("bgVolume")
        int bgVolume;
        @SerializedName("customerRole")
        String customerRole;
        @SerializedName("openingText")
        String openingText;
        @SerializedName("interruptLevel")
        String interruptLevel;
        @SerializedName("whisperPresets")
        List<String> whisperPresets;
        @SerializedName("stages")
        List<DemoStage> stages;
        @SerializedName("intents")
        List<DemoIntent> intents;
    }

    static final class DemoStage {
        @SerializedName("sortOrder")
        int sortOrder;
        @SerializedName("stageName")
        String stageName;
        @SerializedName("targetSlots")
        String targetSlots;
        @SerializedName("advanceCondition")
        String advanceCondition;
        @SerializedName("stagePrompt")
        String stagePrompt;
    }

    static final class DemoIntent {
        @SerializedName("intentName")
        String intentName;
        @SerializedName("triggerExamples")
        String triggerExamples;
        @SerializedName("actionType")
        String actionType;
        @SerializedName("targetStageSortOrder")
        int targetStageSortOrder;
        @SerializedName("responsePrompt")
        String responsePrompt;
        @SerializedName("enabled")
        boolean enabled;
    }

    static final class DemoCustomer {
        @SerializedName("name")
        String name;
        @SerializedName("phone")
        String phone;
        @SerializedName("intentGrade")
        String intentGrade;
        @SerializedName("followStatus")
        String followStatus;
        @SerializedName("tag")
        String tag;
        @SerializedName("customVars")
        Map<String, String> customVars;
        @SerializedName("notes")
        List<DemoNote> notes;
        @SerializedName("lastCallHoursAgo")
        long lastCallHoursAgo;
    }

    static final class DemoNote {
        @SerializedName("text")
        String text;
        @SerializedName("hoursAgo")
        long hoursAgo;
    }

    static final class DemoTask {
        @SerializedName("name")
        String name;
        @SerializedName("agentRef")
        String agentRef;
        @SerializedName("status")
        String status;
        @SerializedName("scheduleWindow")
        String scheduleWindow;
        @SerializedName("intervalMinSec")
        int intervalMinSec;
        @SerializedName("intervalMaxSec")
        int intervalMaxSec;
        @SerializedName("retryPolicy")
        String retryPolicy;
        @SerializedName("note")
        String note;
        @SerializedName("queue")
        List<DemoQueueItem> queue;
    }

    static final class DemoQueueItem {
        @SerializedName("customer")
        int customer;
        @SerializedName("callStatus")
        String callStatus;
        @SerializedName("retryCount")
        int retryCount;
        @SerializedName("nextRetryHours")
        long nextRetryHours;
    }

    static final class DemoRecord {
        @SerializedName("customer")
        int customer;
        @SerializedName("agentRef")
        String agentRef;
        @SerializedName("attempts")
        List<DemoAttempt> attempts;
    }

    static final class DemoAttempt {
        @SerializedName("dayOffset")
        int dayOffset;
        @SerializedName("hour")
        int hour;
        @SerializedName("minute")
        int minute;
        @SerializedName("status")
        String status;
        @SerializedName("durationSec")
        int durationSec;
        @SerializedName("missReason")
        String missReason;
        @SerializedName("note")
        String note;
        @SerializedName("intentGrade")
        String intentGrade;
        @SerializedName("intentScore")
        int intentScore;
        @SerializedName("intentReason")
        String intentReason;
        @SerializedName("summary")
        String summary;
        @SerializedName("dims")
        List<DemoDim> dims;
        @SerializedName("slots")
        Map<String, String> slots;
        @SerializedName("transcript")
        List<DemoLine> transcript;
    }

    static final class DemoDim {
        @SerializedName("label")
        String label;
        @SerializedName("score")
        int score;
    }

    static final class DemoLine {
        @SerializedName("role")
        String role;
        @SerializedName("text")
        String text;
        @SerializedName("startMs")
        long startMs;
        @SerializedName("marker")
        String marker;
    }

    static final class DemoDoc {
        @SerializedName("title")
        String title;
        @SerializedName("category")
        String category;
        @SerializedName("docType")
        String docType;
        @SerializedName("contentPreview")
        String contentPreview;
        @SerializedName("hitCount")
        int hitCount;
        @SerializedName("chunks")
        List<DemoChunk> chunks;
    }

    static final class DemoChunk {
        @SerializedName("text")
        String text;
        @SerializedName("keywords")
        String keywords;
    }

    static final class DemoCallback {
        @SerializedName("customer")
        int customer;
        @SerializedName("hoursFromNow")
        long hoursFromNow;
        @SerializedName("reason")
        String reason;
    }

    /** 与 {@code customers.notesJson} 结构一致的跟进记录。 */
    static final class NoteSeed {
        @SerializedName("text")
        String text = "";
        @SerializedName("createdAt")
        long createdAt;

        NoteSeed() {
        }

        NoteSeed(String text, long createdAt) {
            this.text = text == null ? "" : text;
            this.createdAt = createdAt;
        }
    }
}
