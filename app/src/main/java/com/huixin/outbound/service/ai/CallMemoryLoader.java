package com.huixin.outbound.service.ai;

import android.content.Context;

import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.ui.crm.CustomerNote;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.PhoneUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 跨通话历史记忆加载器：在呼出准备阶段读取最近 1–2 次已接通摘要、槽位及客户备注，
 * 生成极简“上次通话”上下文，让回访复呼自然接上老话头、不像首次陌生外呼。
 */
public final class CallMemoryLoader {

    private static final String TAG = "CallMemory";

    private CallMemoryLoader() {
    }

    public static void loadAsync(Context context, long customerId, String phone, java.util.function.Consumer<String> onLoaded) {
        if (context == null || onLoaded == null) {
            return;
        }
        Context appCtx = context.getApplicationContext();
        com.huixin.outbound.util.AppExecutors.io().execute(() -> onLoaded.accept(loadForCustomer(appCtx, customerId, phone)));
    }

    public static String loadForCustomer(Context context, long customerId, String phone) {
        if (context == null) {
            return "";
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
            return formatMemoryBlock(attempts, customer, System.currentTimeMillis());
        } catch (Throwable error) {
            Logger.w(TAG, "load previous call memory skipped", error);
            return "";
        }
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
