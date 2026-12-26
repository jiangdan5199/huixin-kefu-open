package com.huixin.outbound.service.ai;

import android.content.Context;

import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.ui.crm.CustomerNote;
import com.huixin.outbound.ui.workbench.CallJsonParser;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.PhoneUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 跨通话历史记忆与 CRM 档案加载器：在呼出准备阶段读取最近 1–2 次已接通摘要、槽位、
 * 客户自定义变量（{@code customVarsJson} / {@code tag}）及跟进备注，打通 CRM 与实时对话账本。
 */
public final class CallMemoryLoader {

    private static final String TAG = "CallMemory";

    public static final class CustomerMemoryData {
        public final String memoryBlock;
        public final Map<String, String> customVars;

        public CustomerMemoryData(String memoryBlock, Map<String, String> customVars) {
            this.memoryBlock = memoryBlock == null ? "" : memoryBlock;
            this.customVars = customVars == null ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(customVars));
        }
    }

    private CallMemoryLoader() {
    }

    public static void loadAsync(Context context, long customerId, String phone, java.util.function.Consumer<String> onLoaded) {
        loadAsyncWithVars(context, customerId, phone, data -> onLoaded.accept(data == null ? "" : data.memoryBlock));
    }

    public static void loadAsyncWithVars(Context context, long customerId, String phone,
                                         java.util.function.Consumer<CustomerMemoryData> onLoaded) {
        if (context == null || onLoaded == null) {
            return;
        }
        Context appCtx = context.getApplicationContext();
        com.huixin.outbound.util.AppExecutors.io().execute(
                () -> onLoaded.accept(loadWithVars(appCtx, customerId, phone)));
    }

    public static String loadForCustomer(Context context, long customerId, String phone) {
        return loadWithVars(context, customerId, phone).memoryBlock;
    }

    public static CustomerMemoryData loadWithVars(Context context, long customerId, String phone) {
        if (context == null) {
            return new CustomerMemoryData("", Collections.emptyMap());
        }
        try {
            AppDatabase db = AppDatabase.get(context.getApplicationContext());
            CallRecordEntity record = null;
            String normalizedPhone = PhoneUtil.normalize(phone);
            if (!normalizedPhone.isEmpty()) {
                record = db.callDao().loadRecordByPhone(normalizedPhone);
            }
            List<CallAttemptEntity> attempts = record == null
                    ? null : db.callDao().loadAttempts(record.id);
            CustomerEntity customer = customerId > 0L
                    ? db.customerDao().loadById(customerId)
                    : (!normalizedPhone.isEmpty() ? db.customerDao().loadByPhone(normalizedPhone) : null);
            Map<String, String> vars = extractCustomerProfileVars(customer);
            String block = formatMemoryBlock(attempts, customer, System.currentTimeMillis());
            return new CustomerMemoryData(block, vars);
        } catch (Throwable error) {
            Logger.w(TAG, "load previous call memory skipped", error);
            return new CustomerMemoryData("", Collections.emptyMap());
        }
    }

    /** 提取 CRM 客户表 customVarsJson 与标签，供外呼首轮即带入已核实档案事实。 */
    public static Map<String, String> extractCustomerProfileVars(CustomerEntity customer) {
        Map<String, String> result = new LinkedHashMap<>();
        if (customer == null) {
            return result;
        }
        if (customer.customVarsJson != null && !customer.customVarsJson.trim().isEmpty()) {
            Map<String, String> parsed = CallJsonParser.parseSlots(customer.customVarsJson);
            for (Map.Entry<String, String> entry : parsed.entrySet()) {
                if (entry.getKey() != null && !entry.getKey().trim().isEmpty()
                        && entry.getValue() != null && !entry.getValue().trim().isEmpty()) {
                    result.put(entry.getKey().trim(), entry.getValue().trim());
                }
            }
        }
        if (customer.tag != null && !customer.tag.trim().isEmpty()) {
            result.putIfAbsent("客户标签", customer.tag.trim());
        }
        return result;
    }

    static String formatMemoryBlock(List<CallAttemptEntity> attempts, CustomerEntity customer, long nowMs) {
        List<String> lines = new ArrayList<>();
        if (attempts != null) {
            int added = 0;
            for (int i = attempts.size() - 1; i >= 0 && added < 2; i--) {
                CallAttemptEntity item = attempts.get(i);
                if (item == null || !CallAttemptEntity.STATUS_CONNECTED.equals(item.status)) {
                    continue;
                }
                String age = formatRelativeDays(item.calledAt, nowMs);
                StringBuilder entry = new StringBuilder("- ");
                entry.append(age);
                if (!item.intentGrade.isEmpty()) {
                    entry.append('（').append(item.intentGrade).append("类）");
                }
                entry.append('：');
                if (!item.summary.trim().isEmpty()) {
                    entry.append(item.summary.trim());
                } else if (!item.intentReason.trim().isEmpty()) {
                    entry.append(item.intentReason.trim());
                } else {
                    entry.append("已接通沟通 ").append(item.durationSec).append(" 秒");
                }
                if (item.slotsJson != null && !item.slotsJson.trim().isEmpty() && !"{}".equals(item.slotsJson.trim())) {
                    entry.append("；已记录信息=").append(item.slotsJson.trim());
                }
                lines.add(entry.toString());
                added++;
            }
        }
        Map<String, String> crmVars = extractCustomerProfileVars(customer);
        if (!crmVars.isEmpty()) {
            List<String> pairs = new ArrayList<>();
            for (Map.Entry<String, String> e : crmVars.entrySet()) {
                pairs.add(e.getKey() + "=" + e.getValue());
            }
            lines.add("- 已登记CRM档案：" + String.join("，", pairs));
        }
        if (customer != null && customer.notesJson != null && !customer.notesJson.trim().isEmpty()) {
            List<CustomerNote> notes = CustomerNote.parse(customer.notesJson);
            if (!notes.isEmpty() && !notes.get(0).text.trim().isEmpty()) {
                lines.add("- 跟进备注：" + notes.get(0).text.trim());
            }
        }
        if (lines.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("# 上次通话与跟进记忆（自然带一嘴即可，勿逐字背诵）\n");
        for (String l : lines) {
            sb.append(l).append('\n');
        }
        return sb.toString().trim();
    }

    private static String formatRelativeDays(long calledAtMs, long nowMs) {
        if (calledAtMs <= 0L || nowMs <= calledAtMs) {
            return "最近一次沟通";
        }
        long days = TimeUnit.MILLISECONDS.toDays(nowMs - calledAtMs);
        if (days <= 0L) {
            return "今天稍早通话";
        }
        if (days == 1L) {
            return "昨天通话";
        }
        return days + " 天前通话";
    }
}
