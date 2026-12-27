package com.huixin.outbound.ui.settings;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import androidx.core.content.FileProvider;

import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.db.entity.CallbackReminderEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.Logger;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 外呼数据与客户完整导出：导出客户、通话主记录、每次呼叫明细/转写、预约回拨、外呼任务与智能体配置为 JSON，
 * 并支持通过系统 FileProvider 分享转发到微信或系统文件管理。
 */
final class SettingsExportHelper {

    private static final String TAG = "SettingsExport";
    private static final int MAX_ROWS = 10000;

    /** 导出结果。 */
    interface OnExportedListener {
        void onExported(int customerCount, int recordCount, String path);

        void onFailed(Throwable error);
    }

    private SettingsExportHelper() {
    }

    static void export(Context context, OnExportedListener listener) {
        final Context app = context.getApplicationContext();
        AppExecutors.io().execute(() -> {
            try {
                AppDatabase db = AppDatabase.get(app);
                List<CustomerEntity> customers = db.customerDao().loadPage("", "", MAX_ROWS, 0);
                if (customers == null) {
                    customers = new ArrayList<>();
                }
                List<CallRecordEntity> records = db.callDao().loadRecentRecords(MAX_ROWS);
                if (records == null) {
                    records = new ArrayList<>();
                }
                List<CallAttemptEntity> attempts = new ArrayList<>();
                for (CallRecordEntity rec : records) {
                    if (rec != null && rec.id > 0) {
                        List<CallAttemptEntity> sub = db.callDao().loadAttempts(rec.id);
                        if (sub != null) {
                            attempts.addAll(sub);
                        }
                    }
                }
                List<CallbackReminderEntity> callbacks = db.callbackDao().loadPending();
                List<OutboundTaskEntity> tasks = db.taskDao().loadAll();
                List<AgentEntity> agents = db.agentDao().loadAll();

                File dir = new File(app.getFilesDir(), "exports");
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new IOException("无法创建导出目录");
                }
                pruneOldBackups(dir, 4);
                File target = new File(dir, "huixin_backup_" + System.currentTimeMillis() + ".json");
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("exportedAt", System.currentTimeMillis());
                payload.put("customers", customers);
                payload.put("callRecords", records);
                payload.put("callAttempts", attempts);
                payload.put("callbackReminders", callbacks == null ? new ArrayList<>() : callbacks);
                payload.put("outboundTasks", tasks == null ? new ArrayList<>() : tasks);
                payload.put("agents", agents == null ? new ArrayList<>() : agents);
                String json = JsonUtil.toJson(payload);
                try (Writer writer = new OutputStreamWriter(new FileOutputStream(target), StandardCharsets.UTF_8)) {
                    writer.write(json);
                }
                final int customerCount = customers.size();
                final int recordCount = records.size();
                final String path = target.getAbsolutePath();
                Logger.i(TAG, "export done, customers=" + customerCount
                        + " records=" + recordCount + " attempts=" + attempts.size());
                AppExecutors.runOnMain(() -> listener.onExported(customerCount, recordCount, path));
            } catch (Throwable error) {
                Logger.w(TAG, "导出失败", error);
                AppExecutors.runOnMain(() -> listener.onFailed(error));
            }
        });
    }

    static boolean shareBackupFile(Context context, String path) {
        if (context == null || path == null || path.trim().isEmpty()) {
            return false;
        }
        File file = new File(path);
        if (!file.isFile()) {
            return false;
        }
        try {
            Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", file);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("application/json");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, file.getName());
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(send, "分享或保存数据备份");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(chooser);
            return true;
        } catch (Throwable error) {
            Logger.w(TAG, "分享备份文件失败", error);
            return false;
        }
    }

    private static void pruneOldBackups(File dir, int maxKeep) {
        File[] files = dir.listFiles((d, name) -> name != null && name.startsWith("huixin_backup_") && name.endsWith(".json"));
        if (files == null || files.length <= maxKeep) {
            return;
        }
        java.util.Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = maxKeep; i < files.length; i++) {
            if (files[i] != null && !files[i].delete()) {
                Logger.w(TAG, "清理旧备份失败: " + files[i].getName());
            }
        }
    }
}
