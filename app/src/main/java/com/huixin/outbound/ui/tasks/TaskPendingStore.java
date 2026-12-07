package com.huixin.outbound.ui.tasks;

import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.util.PhoneUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 任务新建页的待入队名单：客户库勾选 + CSV / 粘贴 / 手工录入的待导入行，按手机号去重。
 */
final class TaskPendingStore {

    private final Map<Long, CustomerEntity> selected = new LinkedHashMap<>();
    private final List<TaskPendingAdapter.Row> pending = new ArrayList<>();

    /** 客户库勾选集合（供多选列表适配器直接读取）。 */
    Map<Long, CustomerEntity> selected() {
        return selected;
    }

    /** 待导入行（CSV / 粘贴 / 手工录入）。 */
    List<TaskPendingAdapter.Row> pendingRows() {
        return pending;
    }

    int selectedCount() {
        return selected.size();
    }

    int pendingCount() {
        return pending.size();
    }

    int total() {
        return selected.size() + pending.size();
    }

    boolean isEmpty() {
        return total() == 0;
    }

    /** 追加一条待导入行，号码重复时返回 false。 */
    boolean addPending(CustomerEntity customer, String source) {
        String phone = PhoneUtil.normalize(customer.phone);
        for (TaskPendingAdapter.Row row : pending) {
            if (PhoneUtil.normalize(row.customer.phone).equals(phone)) {
                return false;
            }
        }
        pending.add(new TaskPendingAdapter.Row(customer, source));
        return true;
    }

    /** 预览行：先客户库已选，再待导入名单。 */
    List<TaskPendingAdapter.Row> previewRows(String crmSource) {
        List<TaskPendingAdapter.Row> rows = new ArrayList<>();
        for (CustomerEntity customer : selected.values()) {
            rows.add(new TaskPendingAdapter.Row(customer, crmSource));
        }
        rows.addAll(pending);
        return rows;
    }

    /** 按预览下标移除：前半段回退客户库勾选，后半段回退待导入行。 */
    void removeAt(int index) {
        if (index < 0) {
            return;
        }
        int selectedSize = selected.size();
        if (index < selectedSize) {
            Long customerId = new ArrayList<>(selected.keySet()).get(index);
            selected.remove(customerId);
            return;
        }
        int pendingIndex = index - selectedSize;
        if (pendingIndex < pending.size()) {
            pending.remove(pendingIndex);
        }
    }

    void clear() {
        selected.clear();
        pending.clear();
    }
}
