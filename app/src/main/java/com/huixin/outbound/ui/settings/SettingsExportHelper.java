package com.huixin.outbound.ui.settings;

import android.content.Context;

import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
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
 * 外呼数据与客户导出：把客户名单与通话记录写成 JSON 备份文件，落在应用私有外部目录。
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
        CustomerRepository.get(app).loadPage("", "", 1, MAX_ROWS,
                new RepositoryCallback<List<CustomerEntity>>() {
                    @Override
                    public void onSuccess(List<CustomerEntity> customers) {
                        List<CustomerEntity> rows = customers == null ? new ArrayList<>() : customers;
                        loadRecords(app, rows, listener);
                    }

                    @Override
                    public void onError(Throwable error) {
                        listener.onFailed(error);
                    }
                });
    }

    private static void loadRecords(Context app, List<CustomerEntity> customers,
                                    OnExportedListener listener) {
        CallRepository.get(app).loadRecentRecords(MAX_ROWS,
                new RepositoryCallback<List<CallRecordEntity>>() {
                    @Override
                    public void onSuccess(List<CallRecordEntity> records) {
                        List<CallRecordEntity> rows = records == null ? new ArrayList<>() : records;
                        write(app, customers, rows, listener);
                    }

                    @Override
                    public void onError(Throwable error) {
                        listener.onFailed(error);
                    }
                });
    }

    private static void write(Context app, List<CustomerEntity> customers,
                              List<CallRecordEntity> records, OnExportedListener listener) {
        AppExecutors.io().execute(() -> {
            try {
                File dir = app.getExternalFilesDir("exports");
                if (dir == null) {
                    throw new IOException("无法访问应用私有目录");
                }
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new IOException("无法创建导出目录");
                }
                File target = new File(dir, "huixin_backup_" + System.currentTimeMillis() + ".json");
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("exportedAt", System.currentTimeMillis());
                payload.put("customers", customers);
                payload.put("callRecords", records);
                String json = JsonUtil.toJson(payload);
                try (Writer writer = new OutputStreamWriter(new FileOutputStream(target), StandardCharsets.UTF_8)) {
                    writer.write(json);
                }
                Logger.i(TAG, "export done, customers=" + customers.size() + " records=" + records.size());
                AppExecutors.runOnMain(() ->
                        listener.onExported(customers.size(), records.size(), target.getAbsolutePath()));
            } catch (Throwable error) {
                Logger.w(TAG, "导出失败", error);
                AppExecutors.runOnMain(() -> listener.onFailed(error));
            }
        });
    }
}
