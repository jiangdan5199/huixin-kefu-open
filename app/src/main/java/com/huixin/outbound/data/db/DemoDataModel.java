package com.huixin.outbound.data.db;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 演示数据文件（{@code assets/demo/demo_data.json}）的结构定义，以及已写入演示数据的主键记录。
 *
 * <p>字段名与 JSON 键一一对应，由 Gson 直接反序列化；仅供 {@link DemoDataSeeder} 使用。
 */
final class DemoDataModel {

    private DemoDataModel() {
    }

    // ---------------- 演示数据 ID 记录 ----------------

    static final class DemoIds {
        List<Long> agents = new ArrayList<>();
        List<Long> customers = new ArrayList<>();
        List<Long> tasks = new ArrayList<>();
        List<Long> records = new ArrayList<>();
        List<Long> docs = new ArrayList<>();
        List<Long> callbacks = new ArrayList<>();
    }

    // ---------------- 演示数据文件结构 ----------------

    static final class DemoData {
        DemoAgent agent;
        List<DemoCustomer> customers;
        List<DemoTask> tasks;
        List<DemoRecord> records;
        List<DemoDoc> docs;
        List<DemoCallback> callbacks;
    }

    static final class DemoAgent {
        String name;
        String shortName;
        String avatar;
        String scenario;
        String voiceId;
        String dialect;
        String bgAudio;
        int bgVolume;
        String customerRole;
        String openingText;
        String interruptLevel;
        List<String> whisperPresets;
        List<DemoStage> stages;
        List<DemoIntent> intents;
    }

    static final class DemoStage {
        int sortOrder;
        String stageName;
        String targetSlots;
        String advanceCondition;
        String stagePrompt;
    }

    static final class DemoIntent {
        String intentName;
        String triggerExamples;
        String actionType;
        int targetStageSortOrder;
        String responsePrompt;
        boolean enabled;
    }

    static final class DemoCustomer {
        String name;
        String phone;
        String intentGrade;
        String followStatus;
        String tag;
        Map<String, String> customVars;
        List<DemoNote> notes;
        long lastCallHoursAgo;
    }

    static final class DemoNote {
        String text;
        long hoursAgo;
    }

    static final class DemoTask {
        String name;
        String agentRef;
        String status;
        String scheduleWindow;
        int intervalMinSec;
        int intervalMaxSec;
        String retryPolicy;
        String note;
        List<DemoQueueItem> queue;
    }

    static final class DemoQueueItem {
        int customer;
        String callStatus;
        int retryCount;
        long nextRetryHours;
    }

    static final class DemoRecord {
        int customer;
        String agentRef;
        List<DemoAttempt> attempts;
    }

    static final class DemoAttempt {
        int dayOffset;
        int hour;
        int minute;
        String status;
        int durationSec;
        String missReason;
        String note;
        String intentGrade;
        int intentScore;
        String intentReason;
        String summary;
        List<DemoDim> dims;
        Map<String, String> slots;
        List<DemoLine> transcript;
    }

    static final class DemoDim {
        String label;
        int score;
    }

    static final class DemoLine {
        String role;
        String text;
        long startMs;
        String marker;
    }

    static final class DemoDoc {
        String title;
        String category;
        String docType;
        String contentPreview;
        int hitCount;
        List<DemoChunk> chunks;
    }

    static final class DemoChunk {
        String text;
        String keywords;
    }

    static final class DemoCallback {
        int customer;
        long hoursFromNow;
        String reason;
    }

    /** 与 {@code customers.notesJson} 结构一致的跟进记录。 */
    static final class NoteSeed {
        final String text;
        final long createdAt;

        NoteSeed(String text, long createdAt) {
            this.text = text;
            this.createdAt = createdAt;
        }
    }
}
