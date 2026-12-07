package com.huixin.outbound.ui.tasks;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.ui.crm.CustomerBatchHelper;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.PhoneUtil;
import java.util.LinkedHashMap;
import java.util.Map;

/** 任务建单页名单导入与手动校验辅助。 */
final class TaskFormImportHelper {

    interface Host {
        boolean isUiAlive();
        boolean addPendingRow(@NonNull CustomerEntity customer, @NonNull String source);
        void onCsvMessage(@NonNull String message);
        void toast(@NonNull String message);
        void toastError(@NonNull Throwable error);
        void clearManualInputs();
        void refreshPending();
    }

    private TaskFormImportHelper() {
    }

    static void importCsv(@NonNull Context context, @NonNull Uri uri,
                          @NonNull String sourceCsv, @NonNull Host host) {
        CustomerBatchHelper.parseCsv(context, uri, new RepositoryCallback<CustomerBatchHelper.ParsedCsv>() {
            @Override
            public void onSuccess(CustomerBatchHelper.ParsedCsv parsed) {
                if (!host.isUiAlive()) {
                    return;
                }
                if (!parsed.headerRecognized) {
                    host.onCsvMessage("未识别到「姓名 / 手机号」表头，请检查文件后重试");
                    host.toast("未识别到姓名或手机号列");
                    return;
                }
                int added = 0;
                for (CustomerEntity row : parsed.rows) {
                    if (host.addPendingRow(row, sourceCsv)) {
                        added++;
                    }
                }
                host.onCsvMessage("解析 " + parsed.totalRows + " 行：有效 " + parsed.rows.size()
                        + " 行，无效 " + parsed.invalidRows + " 行，新增待导入 " + added + " 位");
                if (parsed.rows.isEmpty()) {
                    host.toast("未识别到有效客户");
                }
                host.refreshPending();
            }

            @Override
            public void onError(Throwable error) {
                if (host.isUiAlive()) {
                    host.onCsvMessage("文件解析失败，请确认选择的是 CSV 文本文件");
                }
                host.toastError(error);
            }
        });
    }

    static void addManualCustomer(@Nullable String rawName, @Nullable String rawPhone,
                                  @NonNull String sourceManual, @NonNull Host host) {
        String name = rawName == null ? "" : rawName.trim();
        String phone = PhoneUtil.normalize(rawPhone == null ? "" : rawPhone.trim());
        if (name.isEmpty()) {
            host.toast("请输入客户姓名");
            return;
        }
        if (!PhoneUtil.isValid(phone)) {
            host.toast("请输入有效的手机号");
            return;
        }
        CustomerEntity entity = new CustomerEntity();
        entity.name = name;
        entity.phone = phone;
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("来源", sourceManual);
        entity.customVarsJson = JsonUtil.fromStringMap(vars);
        if (!host.addPendingRow(entity, sourceManual)) {
            host.toast("该号码已在待导入名单中");
            return;
        }
        host.clearManualInputs();
        host.refreshPending();
    }
}
