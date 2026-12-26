package com.huixin.outbound.service.ai;

import android.content.Context;

import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.db.entity.CallbackReminderEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.CallbackRepository;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.service.ai.dto.PostCallAnalysis;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * 挂断后 4 维意向分析与纪要提取（开发规范 8.3）。
 *
 * <p>后台异步调用，结果写入 call_attempts 并驱动 call_records.intentEvolution 与客户意向等级更新。
 */
public class PostCallIntentAnalyzer {

    private static final String TAG = "PostCallAnalyzer";

    /** 分析回调。 */
    public interface Callback {
        void onResult(PostCallAnalysis analysis);

        void onError(Throwable error);
    }

    private final Context appContext;
    private final BailianDuplexVoiceEngine engine;

    public PostCallIntentAnalyzer(Context context) {
        this(context, null);
    }

    public PostCallIntentAnalyzer(Context context, BailianDuplexVoiceEngine engine) {
        this.appContext = context.getApplicationContext();
        this.engine = engine;
    }

    public void analyze(String fullTranscript, long recordId, long attemptId, long customerId,
                        String customerName, String phone, Callback callback) {
        analyze(fullTranscript, recordId, attemptId, customerId, customerName, phone, "", callback);
    }

    /**
     * 执行分析并落库（支持带入通话中 AI 承诺的待核实待办写入客户档案）。
     *
     * @param fullTranscript 完整双边转写文本
     */
    public void analyze(String fullTranscript, long recordId, long attemptId, long customerId,
                        String customerName, String phone, String pendingTodoNote, Callback callback) {
        String transcript = fullTranscript == null ? "" : fullTranscript.trim();
        if (transcript.isEmpty()) {
            deliverError(callback, new IllegalStateException("通话转写为空，无法分析意向"));
            return;
        }
        String prompt = PromptTemplates.render(
                PromptTemplates.load(appContext, PromptTemplates.POST_CALL_INTENT),
                PromptTemplates.vars("full_transcript", transcript));

        List<BailianLlmClient.Message> messages = new ArrayList<>();
        messages.add(BailianLlmClient.Message.system("你是企业级外呼质检与商机分析专家，只输出严格 JSON。"));
        messages.add(BailianLlmClient.Message.user(prompt));

        BailianLlmClient.Callback llmCallback = new BailianLlmClient.Callback() {
            @Override
            public void onToken(String delta) {
                // 非流式
            }

            @Override
            public void onComplete(String fullText) {
                PostCallAnalysis analysis = parse(fullText);
                if (analysis == null) {
                    deliverError(callback, new IllegalStateException("意向分析结果解析失败"));
                    return;
                }
                persist(analysis, recordId, attemptId, customerId, customerName, phone, pendingTodoNote, callback);
            }

            @Override
            public void onError(Throwable error) {
                deliverError(callback, error);
            }
        };
        if (engine != null) {
            engine.completeOnce(messages, 0.0f, 700, llmCallback);
        } else {
            BailianConfig cfg = BailianConfig.from(com.huixin.outbound.data.prefs.SecurePrefsManager.get(appContext));
            if (!cfg.isConfigured()) {
                deliverError(callback, new IllegalStateException("未配置百炼 API Key，无法执行挂断后分析"));
                return;
            }
            new BailianLlmClient(cfg, BailianAsrClient.defaultHttpClient())
                    .completeOnce(messages, 0.0f, 700, llmCallback);
        }
    }

    private void persist(PostCallAnalysis analysis, long recordId, long attemptId, long customerId,
                         String customerName, String phone, String pendingTodoNote, Callback callback) {
        String dimsJson = JsonUtil.toJson(analysis.safeDims());
        String slotsJson = JsonUtil.toJson(analysis.safeSlots());

        CallRepository.get(appContext).loadRecord(recordId, new RepositoryCallback<CallRecordEntity>() {
            @Override
            public void onSuccess(CallRecordEntity record) {
                int previousScore = record == null ? 0 : record.latestScore;
                int delta = analysis.intentScore - previousScore;
                CallRepository.get(appContext).saveIntentResult(recordId, attemptId,
                        safeGrade(analysis.intentGrade), analysis.intentScore,
                        safeText(analysis.intentReason), safeText(analysis.summary),
                        dimsJson, slotsJson, delta,
                        new RepositoryCallback<Boolean>() {
                            @Override
                            public void onSuccess(Boolean result) {
                                updateCustomer(analysis, customerId, pendingTodoNote);
                                if (analysis.needCallback
                                        && CallbackTimeParser.hasExplicitTime(analysis.callbackTimeText)) {
                                    insertReminder(analysis, customerId, customerName, phone);
                                }
                                if (callback != null) {
                                    callback.onResult(analysis);
                                }
                            }

                            @Override
                            public void onError(Throwable error) {
                                deliverError(callback, error);
                            }
                        });
            }

            @Override
            public void onError(Throwable error) {
                deliverError(callback, error);
            }
        });
    }

    private void updateCustomer(PostCallAnalysis analysis, long customerId, String pendingTodoNote) {
        if (customerId <= 0) {
            return;
        }
        final String grade = safeGrade(analysis.intentGrade);
        final String derivedStatus = deriveActionableFollowStatus(analysis, pendingTodoNote);
        String noteToSave = pendingTodoNote == null ? "" : pendingTodoNote.trim();
        if (noteToSave.isEmpty() && !derivedStatus.isEmpty()) {
            String nextStep = analysis.safeSlots().get("下一步动作");
            String actionDetail = (nextStep != null && !nextStep.trim().isEmpty())
                    ? nextStep.trim()
                    : safeText(analysis.summary);
            noteToSave = derivedStatus + (actionDetail.isEmpty() ? "" : "：" + actionDetail);
        }
        CustomerRepository.get(appContext).mergePostCallCustomerInfo(
                customerId, grade, System.currentTimeMillis(),
                analysis.safeSlots(), noteToSave, derivedStatus,
                new RepositoryCallback<Boolean>() {
                    @Override
                    public void onSuccess(Boolean result) {
                        Logger.i(TAG, "customer profile updated post-call: " + grade
                                + (derivedStatus.isEmpty() ? "" : " status=" + derivedStatus));
                        com.huixin.outbound.data.repository.TaskRepository
                                .get(appContext).refreshRunningCounters();
                    }

                    @Override
                    public void onError(Throwable error) {
                        Logger.w(TAG, "update customer profile failed", error);
                    }
                });
    }

    static String deriveActionableFollowStatus(PostCallAnalysis analysis, String pendingTodoNote) {
        String note = pendingTodoNote == null ? "" : pendingTodoNote.trim();
        String nextStep = analysis == null || analysis.safeSlots().get("下一步动作") == null
                ? "" : analysis.safeSlots().get("下一步动作").trim();
        String summary = analysis == null ? "" : safeText(analysis.summary);
        String grade = analysis == null ? "" : safeGrade(analysis.intentGrade);
        String combined = (nextStep + " " + summary + " " + note);
        if (!"D".equals(grade)) {
            if (combined.contains("面谈") || combined.contains("邀约")
                    || combined.contains("约访") || combined.contains("拜访")
                    || (combined.contains("上门") && !combined.contains("核实"))) {
                return "已约面谈";
            }
            if (combined.contains("加微信") || combined.contains("加微")
                    || (combined.contains("微信") && (combined.contains("加") || combined.contains("通过")))) {
                return "待加微信";
            }
            if (combined.contains("发资料") || combined.contains("发方案")
                    || combined.contains("发测算") || combined.contains("文字明细")) {
                return "待发资料";
            }
        }
        return note.isEmpty() ? "" : "待核实信息";
    }

    private void insertReminder(PostCallAnalysis analysis, long customerId, String customerName, String phone) {
        CallbackReminderEntity reminder = new CallbackReminderEntity();
        reminder.customerId = customerId;
        reminder.customerName = customerName == null ? "" : customerName;
        reminder.phone = phone == null ? "" : phone;
        reminder.remindAt = CallbackTimeParser.parse(analysis.callbackTimeText, System.currentTimeMillis());
        reminder.reason = "通话后质检判定需回拨：" + safeText(analysis.summary);
        reminder.isDone = false;
        CallbackRepository.get(appContext).insert(reminder, new RepositoryCallback<Long>() {
            @Override
            public void onSuccess(Long result) {
                Logger.i(TAG, "callback reminder created at " + reminder.remindAt);
            }

            @Override
            public void onError(Throwable error) {
                Logger.w(TAG, "insert reminder failed", error);
            }
        });
    }

    private PostCallAnalysis parse(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String text = raw.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        String json = text.substring(start, end + 1);
        try {
            PostCallAnalysis analysis = JsonUtil.get().fromJson(json, PostCallAnalysis.class);
            if (analysis == null) {
                return null;
            }
            if (analysis.intentGrade == null || analysis.intentGrade.trim().isEmpty()) {
                analysis.intentGrade = "D";
            }
            if (analysis.dims == null) {
                analysis.dims = new ArrayList<>();
            }
            return analysis;
        } catch (Exception error) {
            Logger.w(TAG, "parse analysis failed: " + json, error);
            return null;
        }
    }

    private static String safeGrade(String grade) {
        if (grade == null) {
            return "D";
        }
        String value = grade.trim().toUpperCase();
        if (value.startsWith("A") || value.startsWith("B") || value.startsWith("C")) {
            return value.substring(0, 1);
        }
        return "D";
    }

    private static String safeText(String text) {
        return text == null ? "" : text.trim();
    }

    private static void deliverError(Callback callback, Throwable error) {
        if (callback != null) {
            callback.onError(error);
        }
    }

    /** 供会话层把转写行拼成完整文本。 */
    public static String buildTranscriptText(List<com.huixin.outbound.service.call.TranscriptLine> lines) {
        if (lines == null || lines.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (com.huixin.outbound.service.call.TranscriptLine line : lines) {
            if (line == null || line.text == null || line.text.trim().isEmpty()) {
                continue;
            }
            String speaker = line.isCustomer() ? "客户" : (line.isAi() ? "AI" : "系统");
            builder.append('[').append(speaker).append("] ").append(line.text.trim()).append('\n');
        }
        return builder.toString();
    }

    /** 把转写行序列化为 transcriptJson。 */
    public static String buildTranscriptJson(List<com.huixin.outbound.service.call.TranscriptLine> lines) {
        List<com.huixin.outbound.service.ai.dto.TranscriptEntry> entries = new ArrayList<>();
        if (lines != null) {
            for (com.huixin.outbound.service.call.TranscriptLine line : lines) {
                if (line == null) {
                    continue;
                }
                entries.add(new com.huixin.outbound.service.ai.dto.TranscriptEntry(
                        line.role, line.text, line.startMs, line.marker, line.reasoning));
            }
        }
        return JsonUtil.toJson(entries);
    }

    /** 供统计使用：把意向等级映射为分数区间校验。 */
    public static boolean isValidScore(int score) {
        return score >= 0 && score <= 100;
    }

    /** 读取某次呼叫的录音路径（用于详情页播放）。 */
    public static void loadAttemptRecording(Context context, long attemptId,
                                            RepositoryCallback<CallAttemptEntity> callback) {
        CallRepository.get(context).loadAttempt(attemptId, callback);
    }
}
