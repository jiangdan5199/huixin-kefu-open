package com.huixin.outbound.data.repository;

import android.content.Context;
import android.database.Cursor;

import androidx.lifecycle.LiveData;

import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.dao.CustomerDao;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 客户聚合仓储：分页查询、批量删除与去重导入。
 */
public final class CustomerRepository {

    private static volatile CustomerRepository instance;

    private final Context appContext;
    private final AppDatabase db;
    private final CustomerDao customerDao;

    private CustomerRepository(Context context) {
        this.appContext = context.getApplicationContext();
        this.db = AppDatabase.get(this.appContext);
        this.customerDao = db.customerDao();
    }

    public static CustomerRepository get(Context context) {
        if (instance == null) {
            synchronized (CustomerRepository.class) {
                if (instance == null) {
                    instance = new CustomerRepository(context);
                }
            }
        }
        return instance;
    }

    public LiveData<List<CustomerEntity>> observeAll() {
        return customerDao.observeAll();
    }

    public void loadById(long id, RepositoryCallback<CustomerEntity> cb) {
        Repositories.exec(() -> customerDao.loadById(id), cb);
    }

    /** 转义 SQLite LIKE 通配符，配合 DAO 的 ESCAPE '\' 避免用户输入 % / _ 误匹配。 */
    public static String escapeLikeKeyword(String keyword) {
        if (keyword == null) {
            return "";
        }
        String trimmed = keyword.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        return trimmed.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /**
     * 分页查询，页码从 1 开始；keyword 与 grade 为空时不过滤。
     */
    public void loadPage(String keyword, String grade, int page, int pageSize,
                         RepositoryCallback<List<CustomerEntity>> cb) {
        final String kw = escapeLikeKeyword(keyword);
        final String gd = grade == null ? "" : grade.trim();
        final int size = pageSize <= 0 ? 20 : pageSize;
        final int index = page <= 0 ? 1 : page;
        Repositories.exec(() -> customerDao.loadPage(kw, gd, size, (index - 1) * size), cb);
    }

    public void countPage(String keyword, String grade, RepositoryCallback<Integer> cb) {
        final String kw = escapeLikeKeyword(keyword);
        final String gd = grade == null ? "" : grade.trim();
        Repositories.exec(() -> customerDao.countPage(kw, gd), cb);
    }

    public void save(CustomerEntity customer, RepositoryCallback<Long> cb) {
        Repositories.exec(() -> {
            if (customer == null) {
                throw new IllegalArgumentException("客户不能为空");
            }
            customer.phone = PhoneUtil.normalize(customer.phone);
            if (customer.phone.isEmpty()) {
                throw new IllegalArgumentException("客户手机号不能为空");
            }
            CustomerEntity conflict = customerDao.loadByPhone(customer.phone);
            if (conflict != null && conflict.id != customer.id) {
                throw new IllegalArgumentException("该手机号客户已存在");
            }
            if (com.huixin.outbound.service.call.CustomerDncPolicy.isDncStatus(customer.followStatus)) {
                customer.doNotCall = true;
                if (customer.dncReason == null || customer.dncReason.trim().isEmpty()) {
                    customer.dncReason = customer.followStatus.trim();
                }
            } else {
                customer.doNotCall = false;
                customer.dncReason = "";
            }
            long now = TimeUtil.now();
            if (customer.id <= 0) {
                customer.id = 0;
                customer.createdAt = now;
                return customerDao.insert(customer);
            }
            if (customer.createdAt <= 0) {
                customer.createdAt = now;
            }
            CustomerEntity previous = customerDao.loadById(customer.id);
            String oldPhone = previous == null ? "" : PhoneUtil.normalize(previous.phone);
            db.runInTransaction(() -> {
                customerDao.update(customer);
                String safeName = customer.name == null ? "" : customer.name.trim();
                String targetOldPhone = oldPhone.isEmpty() ? customer.phone : oldPhone;
                db.callDao().syncCustomerInfo(targetOldPhone, customer.phone, safeName);
                db.callbackDao().syncCustomerInfo(customer.id, safeName, customer.phone);
            });
            return customer.id;
        }, cb);
    }

    public void updateLastCallAt(long customerId, long calledAt, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            if (customerId > 0) {
                customerDao.updateLastCallAt(customerId, calledAt);
            }
        }, cb);
    }

    public void updateIntentGradeAndLastCallAt(long customerId, String grade, long calledAt,
                                               RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            if (customerId > 0) {
                customerDao.updateIntentGradeAndLastCallAt(customerId, grade == null ? "" : grade, calledAt);
            }
        }, cb);
    }

    private static final java.util.Set<String> TRANSIENT_CALL_SLOTS = new java.util.HashSet<>(
            java.util.Arrays.asList("核心关切", "下一步动作", "续费意向", "使用体验", "是否方便通话", "真实顾虑"));

    /** 判断是否属于可长期沉淀进客户 CRM 档案的持久性业务属性。 */
    public static boolean isDurableProfileSlot(String slotKey) {
        if (slotKey == null) {
            return false;
        }
        String k = slotKey.trim();
        return !k.isEmpty() && !TRANSIENT_CALL_SLOTS.contains(k);
    }

    /** 挂断后把质检抽取的新槽位与 AI 承诺的待核实待办回写进 CRM 客户表，形成跨通记忆闭环（绝不覆盖 DNC 状态）。 */
    public void mergePostCallCustomerInfo(long customerId, String grade, long calledAt,
                                          java.util.Map<String, String> newSlots,
                                          String pendingTodoNote, String pendingFollowStatus,
                                          RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            if (customerId <= 0) {
                return;
            }
            CustomerEntity entity = customerDao.loadById(customerId);
            if (entity == null) {
                return;
            }
            boolean dncLocked = entity.doNotCall
                    || com.huixin.outbound.service.call.CustomerDncPolicy.isDncStatus(entity.followStatus);
            if (!dncLocked && grade != null && !grade.trim().isEmpty()) {
                entity.intentGrade = grade.trim();
            }
            if (calledAt > 0L) {
                entity.lastCallAt = calledAt;
            }
            if (newSlots != null && !newSlots.isEmpty()) {
                java.util.Map<String, String> merged =
                        com.huixin.outbound.ui.workbench.CallJsonParser.parseSlots(entity.customVarsJson);
                boolean dirty = false;
                for (java.util.Map.Entry<String, String> entry : newSlots.entrySet()) {
                    String k = entry.getKey() == null ? "" : entry.getKey().trim();
                    String v = entry.getValue() == null ? "" : entry.getValue().trim();
                    if (isDurableProfileSlot(k) && !v.isEmpty() && !"无".equals(v)) {
                        merged.put(k, v);
                        dirty = true;
                    }
                }
                if (dirty) {
                    entity.customVarsJson = com.huixin.outbound.util.JsonUtil.fromStringMap(merged);
                }
            }
            if (!dncLocked && pendingTodoNote != null && !pendingTodoNote.trim().isEmpty()) {
                String todo = pendingTodoNote.trim();
                java.util.List<com.huixin.outbound.ui.crm.CustomerNote> notes =
                        com.huixin.outbound.ui.crm.CustomerNote.parse(entity.notesJson);
                if (notes.isEmpty() || !todo.equals(notes.get(0).text)) {
                    notes.add(0, new com.huixin.outbound.ui.crm.CustomerNote(todo,
                            calledAt > 0L ? calledAt : TimeUtil.now()));
                    while (notes.size() > 20) {
                        notes.remove(notes.size() - 1);
                    }
                    entity.notesJson = com.huixin.outbound.ui.crm.CustomerNote.serialize(notes);
                }
                if (pendingFollowStatus != null && !pendingFollowStatus.trim().isEmpty()) {
                    entity.followStatus = pendingFollowStatus.trim();
                }
            }
            customerDao.update(entity);
        }, cb);
    }

    public void updateIntentGradeAndFollowStatus(long customerId, String grade, String followStatus,
                                                   RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            if (customerId > 0) {
                String safeStatus = followStatus == null ? "" : followStatus;
                boolean dnc = com.huixin.outbound.service.call.CustomerDncPolicy.isDncStatus(safeStatus);
                customerDao.updateIntentGradeAndDnc(customerId,
                        grade == null ? "" : grade,
                        safeStatus,
                        dnc,
                        dnc ? safeStatus : "");
            }
        }, cb);
    }

    public void updateIntentGradeAndDnc(long customerId, String grade, String followStatus,
                                          boolean doNotCall, String dncReason,
                                          RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            if (customerId > 0) {
                customerDao.updateIntentGradeAndDnc(customerId,
                        grade == null ? "" : grade,
                        followStatus == null ? "" : followStatus,
                        doNotCall,
                        dncReason == null ? "" : dncReason);
            }
        }, cb);
    }

    public void loadByIdOrPhone(long customerId, String normalizedPhone, RepositoryCallback<CustomerEntity> cb) {
        Repositories.exec(() -> {
            if (customerId > 0) {
                CustomerEntity byId = customerDao.loadById(customerId);
                if (byId != null) {
                    return byId;
                }
            }
            if (normalizedPhone != null && !normalizedPhone.isEmpty()) {
                return customerDao.loadByPhone(normalizedPhone);
            }
            return null;
        }, cb);
    }

    public void delete(List<Long> ids, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            if (ids == null || ids.isEmpty()) {
                return;
            }
            db.runInTransaction(() -> {
                Set<Long> affectedTaskIds = queryAffectedTaskIds(ids);
                deleteCallbacksByCustomerIds(ids);
                Repositories.forEachChunk(ids, customerDao::deleteByIds);
                TaskRepository taskRepo = TaskRepository.get(appContext);
                for (Long taskId : affectedTaskIds) {
                    taskRepo.recomputeTaskCountersSync(taskId);
                }
            });
            com.huixin.outbound.service.call.CallScheduleManager.rescheduleNextCallback(appContext);
        }, cb);
    }

    /** 仅更新客户跟进记录 JSON，避免整行覆盖并发回写的 DNC/等级/通话槽位。 */
    public void updateNotesJson(long customerId, String notesJson, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            if (customerId <= 0) {
                return;
            }
            CustomerEntity entity = customerDao.loadById(customerId);
            if (entity == null) {
                return;
            }
            entity.notesJson = notesJson == null || notesJson.isEmpty() ? "[]" : notesJson;
            customerDao.update(entity);
        }, cb);
    }

    private void deleteCallbacksByCustomerIds(List<Long> customerIds) {
        Repositories.forEachChunk(customerIds, chunk -> {
            if (chunk.isEmpty()) {
                return;
            }
            StringBuilder placeholders = new StringBuilder();
            Object[] args = new Object[chunk.size()];
            for (int i = 0; i < chunk.size(); i++) {
                if (i > 0) {
                    placeholders.append(',');
                }
                placeholders.append('?');
                args[i] = chunk.get(i);
            }
            db.getOpenHelper().getWritableDatabase().execSQL(
                    "DELETE FROM callback_reminders WHERE customerId IN (" + placeholders + ")", args);
        });
    }

    private Set<Long> queryAffectedTaskIds(List<Long> customerIds) {
        Set<Long> taskIds = new LinkedHashSet<>();
        Repositories.forEachChunk(customerIds, chunk -> {
            if (chunk.isEmpty()) {
                return;
            }
            StringBuilder placeholders = new StringBuilder();
            Object[] args = new Object[chunk.size()];
            for (int i = 0; i < chunk.size(); i++) {
                if (i > 0) {
                    placeholders.append(',');
                }
                placeholders.append('?');
                args[i] = chunk.get(i);
            }
            Cursor cursor = null;
            try {
                cursor = db.query("SELECT DISTINCT taskId FROM task_queue_items WHERE customerId IN ("
                        + placeholders + ")", args);
                if (cursor != null) {
                    while (cursor.moveToNext()) {
                        taskIds.add(cursor.getLong(0));
                    }
                }
            } catch (Throwable error) {
                Logger.w("CustomerRepo", "query affected task ids failed", error);
            } finally {
                if (cursor != null) {
                    cursor.close();
                }
            }
        });
        return taskIds;
    }

    /**
     * 批量导入：按归一化手机号去重（库内已存在或本次批次内重复均跳过）。
     *
     * @param customers 待导入客户
     * @param cb        返回导入统计
     */
    public void importCustomers(List<CustomerEntity> customers, RepositoryCallback<ImportResult> cb) {
        Repositories.exec(() -> {
            final ImportResult result = new ImportResult();
            if (customers == null || customers.isEmpty()) {
                return result;
            }
            final long now = TimeUtil.now();
            db.runInTransaction(() -> {
                Set<String> seen = new HashSet<>();
                for (CustomerEntity item : customers) {
                    if (item == null) {
                        result.invalid++;
                        continue;
                    }
                    String name = item.name == null ? "" : item.name.trim();
                    String phone = PhoneUtil.normalize(item.phone);
                    if (name.isEmpty() || !PhoneUtil.isValid(phone)) {
                        result.invalid++;
                        continue;
                    }
                    if (!seen.add(phone) || customerDao.loadByPhone(phone) != null) {
                        result.skippedDuplicate++;
                        continue;
                    }
                    CustomerEntity entity = new CustomerEntity();
                    entity.name = name;
                    entity.phone = phone;
                    entity.intentGrade = safe(item.intentGrade);
                    entity.followStatus = safe(item.followStatus);
                    if (com.huixin.outbound.service.call.CustomerDncPolicy.isDncStatus(entity.followStatus)) {
                        entity.doNotCall = true;
                        entity.dncReason = entity.followStatus.trim();
                    }
                    entity.tag = safe(item.tag);
                    entity.customVarsJson = item.customVarsJson == null || item.customVarsJson.isEmpty()
                            ? "{}" : item.customVarsJson;
                    entity.notesJson = item.notesJson == null || item.notesJson.isEmpty()
                            ? "[]" : item.notesJson;
                    entity.lastCallAt = item.lastCallAt;
                    entity.createdAt = now;
                    long id = customerDao.insert(entity);
                    if (id > 0) {
                        result.inserted++;
                    } else {
                        result.skippedDuplicate++;
                    }
                }
            });
            return result;
        }, cb);
    }

    public LiveData<Integer> observeHighIntentCount() {
        return customerDao.observeHighIntentCount();
    }

    public void loadByIds(List<Long> ids, RepositoryCallback<List<CustomerEntity>> cb) {
        Repositories.exec(() -> {
            if (ids == null || ids.isEmpty()) {
                return new ArrayList<CustomerEntity>();
            }
            return Repositories.collectChunks(ids, customerDao::loadByIds);
        }, cb);
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    /** 导入结果统计。 */
    public static final class ImportResult {
        /** 成功入库条数 */
        public int inserted;
        /** 因手机号重复被跳过的条数 */
        public int skippedDuplicate;
        /** 姓名或手机号不合法的条数 */
        public int invalid;

        public int total() {
            return inserted + skippedDuplicate + invalid;
        }
    }
}
