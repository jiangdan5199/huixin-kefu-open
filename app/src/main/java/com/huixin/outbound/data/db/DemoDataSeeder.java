package com.huixin.outbound.data.db;

import android.content.Context;

import com.huixin.outbound.data.db.DemoDataModel.DemoAgent;
import com.huixin.outbound.data.db.DemoDataModel.DemoAttempt;
import com.huixin.outbound.data.db.DemoDataModel.DemoCallback;
import com.huixin.outbound.data.db.DemoDataModel.DemoChunk;
import com.huixin.outbound.data.db.DemoDataModel.DemoCustomer;
import com.huixin.outbound.data.db.DemoDataModel.DemoData;
import com.huixin.outbound.data.db.DemoDataModel.DemoDim;
import com.huixin.outbound.data.db.DemoDataModel.DemoDoc;
import com.huixin.outbound.data.db.DemoDataModel.DemoIds;
import com.huixin.outbound.data.db.DemoDataModel.DemoIntent;
import com.huixin.outbound.data.db.DemoDataModel.DemoLine;
import com.huixin.outbound.data.db.DemoDataModel.DemoNote;
import com.huixin.outbound.data.db.DemoDataModel.DemoQueueItem;
import com.huixin.outbound.data.db.DemoDataModel.DemoRecord;
import com.huixin.outbound.data.db.DemoDataModel.DemoStage;
import com.huixin.outbound.data.db.DemoDataModel.DemoTask;
import com.huixin.outbound.data.db.DemoDataModel.NoteSeed;
import com.huixin.outbound.data.db.dao.AgentDao;
import com.huixin.outbound.data.db.dao.CallbackDao;
import com.huixin.outbound.data.db.dao.CallDao;
import com.huixin.outbound.data.db.dao.CustomerDao;
import com.huixin.outbound.data.db.dao.KnowledgeDao;
import com.huixin.outbound.data.db.dao.TaskDao;
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.db.entity.CallbackReminderEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.db.entity.KnowledgeChunkEntity;
import com.huixin.outbound.data.db.entity.KnowledgeDocEntity;
import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.data.db.entity.TaskQueueItemEntity;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.data.repository.TaskRepository;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.CsvCharsetParser;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 演示数据写入器：把 {@code assets/demo/demo_data.json} 中的自检数据一次性写入数据库，
 * 并把插入的各表主键记录到加密偏好中，供「一键清除」精确回滚。
 *
 * <p>约束：
 * <ul>
 *   <li>演示数据全部带「演示」标识（客户标签、任务名、文档标题、智能体名），不与真实数据混淆；</li>
 *   <li>演示号码为虚拟固话号段，任务一律写入「已暂停 / 已完成」，绝不自动触发真实拨打；</li>
 *   <li>与真实数据冲突时（手机号、号码已有通话记录）整条跳过，绝不覆盖用户数据。</li>
 * </ul>
 */
public final class DemoDataSeeder {

    private static final String TAG = "DemoSeed";
    private static final String ASSET = "demo/demo_data.json";
    private static final String PROMPT_ASSET = "prompts/system_prompt_main.txt";

    private static final long MINUTE_MS = 60_000L;
    private static final long HOUR_MS = 60L * MINUTE_MS;
    private static final long DAY_MS = 24L * HOUR_MS;

    private DemoDataSeeder() {
    }

    /** 写入 / 清除结果统计。 */
    public static final class Summary {
        public int agents;
        public int stages;
        public int intents;
        public int customers;
        public int tasks;
        public int queueItems;
        public int records;
        public int attempts;
        public int docs;
        public int chunks;
        public int callbacks;

        public int total() {
            return agents + customers + tasks + records + attempts + docs + callbacks;
        }
    }

    // ---------------- 对外入口 ----------------

    /** 是否已写入演示数据。 */
    public static boolean hasDemoData(Context context) {
        return !isEmpty(loadIds(SecurePrefsManager.get(context.getApplicationContext())));
    }

    /** 已写入演示数据的条目统计（用于设置页展示）。 */
    public static Summary storedSummary(Context context) {
        DemoIds ids = loadIds(SecurePrefsManager.get(context.getApplicationContext()));
        Summary summary = new Summary();
        summary.agents = size(ids.agents);
        summary.customers = size(ids.customers);
        summary.tasks = size(ids.tasks);
        summary.records = size(ids.records);
        summary.docs = size(ids.docs);
        summary.callbacks = size(ids.callbacks);
        return summary;
    }

    private static final java.util.concurrent.atomic.AtomicBoolean OPERATION_BUSY =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** 写入演示数据；已存在时回调错误，提示先清除。 */
    public static void write(Context context, RepositoryCallback<Summary> cb) {
        final Context app = context.getApplicationContext();
        if (!OPERATION_BUSY.compareAndSet(false, true)) {
            deliverError(cb, new IllegalStateException("演示数据正在处理中，请稍候"));
            return;
        }
        AppExecutors.io().execute(() -> {
            try {
                SecurePrefsManager prefs = SecurePrefsManager.get(app);
                if (!isEmpty(loadIds(prefs))) {
                    throw new IllegalStateException("演示数据已存在，请先清除再写入");
                }
                DemoData data = readAsset(app);
                AppDatabase db = AppDatabase.get(app);
                DemoIds ids = new DemoIds();
                Summary summary = new Summary();
                db.runInTransaction(() -> insertAll(app, db, data, ids, summary));
                prefs.setDemoIdsJson(JsonUtil.toJson(ids));
                Logger.i(TAG, "演示数据写入完成，共 " + summary.total() + " 条");
                refreshTasks(app, new ArrayList<>(ids.tasks), () -> {
                    OPERATION_BUSY.set(false);
                    deliver(cb, summary);
                });
            } catch (Throwable error) {
                OPERATION_BUSY.set(false);
                Logger.e(TAG, "写入演示数据失败", error);
                deliverError(cb, error);
            }
        });
    }

    /** 按记录的主键精确删除演示数据，并重算受影响任务的计数器。 */
    public static void clear(Context context, RepositoryCallback<Summary> cb) {
        final Context app = context.getApplicationContext();
        if (!OPERATION_BUSY.compareAndSet(false, true)) {
            deliverError(cb, new IllegalStateException("演示数据正在处理中，请稍候"));
            return;
        }
        AppExecutors.io().execute(() -> {
            try {
                SecurePrefsManager prefs = SecurePrefsManager.get(app);
                DemoIds ids = loadIds(prefs);
                if (isEmpty(ids)) {
                    throw new IllegalStateException("当前没有可清除的演示数据");
                }
                AppDatabase db = AppDatabase.get(app);
                Summary removed = new Summary();
                removed.agents = size(ids.agents);
                removed.customers = size(ids.customers);
                removed.tasks = size(ids.tasks);
                removed.records = size(ids.records);
                removed.docs = size(ids.docs);
                removed.callbacks = size(ids.callbacks);
                List<String> recordingPaths = new ArrayList<>();
                db.runInTransaction(() -> deleteAll(db, ids, recordingPaths));
                deleteRecordingFiles(recordingPaths);
                long selectedAgentId = prefs.getSelectedAgentId();
                if (selectedAgentId > 0L && ids.agents.contains(selectedAgentId)) {
                    prefs.setSelectedAgentId(0L);
                }
                prefs.setDemoIdsJson("");
                com.huixin.outbound.service.call.CallScheduleManager.rescheduleNextCallback(app);
                com.huixin.outbound.service.call.OutboundCallService.refresh(app);
                Logger.i(TAG, "演示数据已清除，共 " + removed.total() + " 条");
                List<Long> remaining = new ArrayList<>();
                List<OutboundTaskEntity> tasks = db.taskDao().loadAll();
                if (tasks != null) {
                    for (OutboundTaskEntity task : tasks) {
                        remaining.add(task.id);
                    }
                }
                refreshTasks(app, remaining, () -> {
                    OPERATION_BUSY.set(false);
                    deliver(cb, removed);
                });
            } catch (Throwable error) {
                OPERATION_BUSY.set(false);
                Logger.e(TAG, "清除演示数据失败", error);
                deliverError(cb, error);
            }
        });
    }

    // ---------------- 写入 ----------------

    private static void insertAll(Context app, AppDatabase db, DemoData data, DemoIds ids, Summary summary) {
        long now = TimeUtil.now();
        AgentDao agentDao = db.agentDao();
        CustomerDao customerDao = db.customerDao();
        CallDao callDao = db.callDao();
        TaskDao taskDao = db.taskDao();
        KnowledgeDao knowledgeDao = db.knowledgeDao();
        CallbackDao callbackDao = db.callbackDao();

        long demoAgentId = insertAgent(app, agentDao, data.agent, now, ids, summary);
        long defaultAgentId = resolveDefaultAgent(agentDao, demoAgentId);

        List<Long> customerIds = insertCustomers(customerDao, data.customers, now, ids, summary);
        insertRecords(customerDao, callDao, data.records, customerIds, demoAgentId, defaultAgentId,
                now, ids, summary);
        insertTasks(taskDao, data.tasks, customerIds, demoAgentId, defaultAgentId, now, ids, summary);
        List<Long> docIds = insertDocs(knowledgeDao, data.docs, now, ids, summary);
        linkDocsToDemoAgent(agentDao, demoAgentId, docIds);
        insertCallbacks(customerDao, callbackDao, data.callbacks, customerIds, now, ids, summary);
    }

    /** 把演示文档关联到演示智能体，验证「知识库 → 召回 → 注入」链路。 */
    private static void linkDocsToDemoAgent(AgentDao dao, long demoAgentId, List<Long> docIds) {
        if (demoAgentId <= 0 || docIds.isEmpty()) {
            return;
        }
        AgentEntity agent = dao.loadById(demoAgentId);
        if (agent == null) {
            return;
        }
        List<String> values = new ArrayList<>();
        for (Long docId : docIds) {
            values.add(String.valueOf(docId));
        }
        agent.kbIdsJson = JsonUtil.fromStringList(values);
        dao.update(agent);
    }

    private static long insertAgent(Context app, AgentDao dao, DemoAgent seed, long now,
                                    DemoIds ids, Summary summary) {
        if (seed == null) {
            return 0L;
        }
        AgentEntity agent = new AgentEntity();
        agent.name = safe(seed.name);
        agent.shortName = safe(seed.shortName);
        agent.avatarUri = safe(seed.avatar);
        agent.scenario = safe(seed.scenario);
        agent.enabled = true;
        agent.voiceId = safe(seed.voiceId);
        agent.dialect = safe(seed.dialect);
        agent.bgAudio = safe(seed.bgAudio);
        agent.bgVolume = seed.bgVolume;
        agent.customerRole = safe(seed.customerRole);
        agent.openingText = safe(seed.openingText);
        agent.systemPrompt = readPromptTemplate(app);
        agent.interruptLevel = safe(seed.interruptLevel);
        agent.kbIdsJson = "[]";
        agent.whisperPresetsJson = JsonUtil.fromStringList(seed.whisperPresets);
        agent.createdAt = now;
        long agentId = dao.insert(agent);
        if (agentId <= 0) {
            return 0L;
        }
        ids.agents.add(agentId);
        summary.agents++;

        Map<Integer, Long> stageIdBySort = new HashMap<>();
        if (seed.stages != null) {
            for (DemoStage stageSeed : seed.stages) {
                if (stageSeed == null) {
                    continue;
                }
                AgentStageEntity stage = new AgentStageEntity();
                stage.agentId = agentId;
                stage.sortOrder = stageSeed.sortOrder;
                stage.stageName = safe(stageSeed.stageName);
                stage.targetSlots = safe(stageSeed.targetSlots);
                stage.advanceCondition = safe(stageSeed.advanceCondition);
                stage.stagePrompt = safe(stageSeed.stagePrompt);
                long stageId = dao.insertStage(stage);
                stageIdBySort.put(stageSeed.sortOrder, stageId);
                summary.stages++;
            }
        }
        if (seed.intents != null) {
            for (DemoIntent intentSeed : seed.intents) {
                if (intentSeed == null) {
                    continue;
                }
                AgentGlobalIntentEntity intent = new AgentGlobalIntentEntity();
                intent.agentId = agentId;
                intent.intentName = safe(intentSeed.intentName);
                intent.triggerExamples = safe(intentSeed.triggerExamples);
                intent.actionType = safe(intentSeed.actionType);
                Long targetStageId = intentSeed.targetStageSortOrder < 0
                        ? null : stageIdBySort.get(intentSeed.targetStageSortOrder);
                intent.targetStageId = targetStageId == null ? 0L : targetStageId;
                intent.responsePrompt = safe(intentSeed.responsePrompt);
                intent.enabled = intentSeed.enabled;
                dao.insertIntent(intent);
                summary.intents++;
            }
        }
        return agentId;
    }

    private static List<Long> insertCustomers(CustomerDao dao, List<DemoCustomer> seeds, long now,
                                              DemoIds ids, Summary summary) {
        List<Long> customerIds = new ArrayList<>();
        if (seeds == null) {
            return customerIds;
        }
        for (int index = 0; index < seeds.size(); index++) {
            DemoCustomer seed = seeds.get(index);
            if (seed == null) {
                customerIds.add(0L);
                continue;
            }
            String phone = PhoneUtil.normalize(seed.phone);
            if (phone.isEmpty() || dao.loadByPhone(phone) != null) {
                customerIds.add(0L);
                continue;
            }
            CustomerEntity entity = new CustomerEntity();
            entity.name = safe(seed.name);
            entity.phone = phone;
            entity.intentGrade = safe(seed.intentGrade);
            entity.followStatus = safe(seed.followStatus);
            entity.tag = safe(seed.tag);
            entity.customVarsJson = JsonUtil.fromStringMap(seed.customVars);
            entity.notesJson = buildNotesJson(seed.notes, now);
            entity.lastCallAt = seed.lastCallHoursAgo > 0 ? now - seed.lastCallHoursAgo * HOUR_MS : 0L;
            entity.createdAt = now - (index + 1L) * 3L * HOUR_MS;
            long id = dao.insert(entity);
            if (id <= 0) {
                customerIds.add(0L);
                continue;
            }
            customerIds.add(id);
            ids.customers.add(id);
            summary.customers++;
        }
        return customerIds;
    }

    private static void insertRecords(CustomerDao customerDao, CallDao callDao, List<DemoRecord> seeds,
                                      List<Long> customerIds, long demoAgentId, long defaultAgentId,
                                      long now, DemoIds ids, Summary summary) {
        if (seeds == null) {
            return;
        }
        for (DemoRecord seed : seeds) {
            if (seed == null) {
                continue;
            }
            long customerId = idAt(customerIds, seed.customer);
            if (customerId <= 0) {
                continue;
            }
            CustomerEntity customer = customerDao.loadById(customerId);
            if (customer == null || callDao.loadRecordByPhone(customer.phone) != null) {
                continue;
            }
            CallRecordEntity record = new CallRecordEntity();
            record.customerId = customerId;
            record.customerName = customer.name;
            record.phone = customer.phone;
            record.agentId = "demo".equals(seed.agentRef) ? demoAgentId : defaultAgentId;
            record.latestIntent = "";
            record.latestScore = 0;
            record.attemptCount = 0;
            record.connectedCount = 0;
            record.intentEvolution = "";
            record.updatedAt = now;
            long recordId = callDao.insertRecord(record);
            if (recordId <= 0) {
                continue;
            }
            // Room 的 @Insert 只返回主键，不会回写实体字段，必须手动赋值，否则后续 updateRecord 会更新不到行
            record.id = recordId;
            ids.records.add(recordId);
            summary.records++;

            List<CallAttemptEntity> attempts = new ArrayList<>();
            int seqNo = 0;
            int previousScore = 0;
            long latestCalledAt = 0L;
            if (seed.attempts != null) {
                for (DemoAttempt attemptSeed : seed.attempts) {
                    if (attemptSeed == null) {
                        continue;
                    }
                    seqNo++;
                    CallAttemptEntity attempt = new CallAttemptEntity();
                    attempt.recordId = recordId;
                    attempt.seqNo = seqNo;
                    attempt.calledAt = attemptTime(attemptSeed, now, seqNo);
                    latestCalledAt = Math.max(latestCalledAt, attempt.calledAt);
                    attempt.status = CallAttemptEntity.STATUS_CONNECTED.equals(attemptSeed.status)
                            ? CallAttemptEntity.STATUS_CONNECTED : CallAttemptEntity.STATUS_MISSED;
                    attempt.durationSec = Math.max(0, attemptSeed.durationSec);
                    attempt.recordingPath = "";
                    attempt.intentGrade = safe(attemptSeed.intentGrade);
                    attempt.intentScore = attemptSeed.intentScore;
                    attempt.scoreDelta = attemptSeed.intentScore - previousScore;
                    attempt.intentReason = safe(attemptSeed.intentReason);
                    attempt.dimsJson = JsonUtil.toJson(attemptSeed.dims == null
                            ? new ArrayList<DemoDim>() : attemptSeed.dims);
                    attempt.slotsJson = JsonUtil.fromStringMap(attemptSeed.slots);
                    attempt.transcriptJson = JsonUtil.toJson(attemptSeed.transcript == null
                            ? new ArrayList<DemoLine>() : attemptSeed.transcript);
                    attempt.missReason = safe(attemptSeed.missReason);
                    attempt.summary = safe(attemptSeed.summary);
                    attempt.note = safe(attemptSeed.note);
                    long attemptId = callDao.insertAttempt(attempt);
                    if (attemptId > 0) {
                        attempt.id = attemptId;
                        attempts.add(attempt);
                        summary.attempts++;
                        if (!attempt.intentGrade.isEmpty()) {
                            previousScore = attempt.intentScore;
                        }
                    }
                }
            }
            CallRepository.applyAttempts(record, attempts);
            record.updatedAt = latestCalledAt > 0 ? latestCalledAt : now;
            callDao.updateRecord(record);

            // 与挂断后分析保持同一口径：客户最近通话时间与意向等级取最新一条已接通明细
            if (latestCalledAt > 0) {
                customer.lastCallAt = latestCalledAt;
                if (!record.latestIntent.isEmpty()) {
                    customer.intentGrade = record.latestIntent;
                }
                customerDao.update(customer);
            }
        }
    }

    private static void insertTasks(TaskDao dao, List<DemoTask> seeds, List<Long> customerIds,
                                    long demoAgentId, long defaultAgentId, long now,
                                    DemoIds ids, Summary summary) {
        if (seeds == null) {
            return;
        }
        int taskIndex = 0;
        for (DemoTask seed : seeds) {
            if (seed == null) {
                continue;
            }
            taskIndex++;
            OutboundTaskEntity task = new OutboundTaskEntity();
            task.name = safe(seed.name);
            task.agentId = "demo".equals(seed.agentRef) ? demoAgentId : defaultAgentId;
            // 演示任务永远不进入运行态，避免自动拨打虚拟号码
            task.status = OutboundTaskEntity.STATUS_DONE.equals(seed.status)
                    ? OutboundTaskEntity.STATUS_DONE : OutboundTaskEntity.STATUS_PAUSED;
            task.scheduleWindow = safe(seed.scheduleWindow);
            task.intervalMinSec = seed.intervalMinSec;
            task.intervalMaxSec = seed.intervalMaxSec;
            task.retryPolicy = safe(seed.retryPolicy);
            task.note = safe(seed.note);
            task.createdAt = now - taskIndex * 12L * HOUR_MS;
            long taskId = dao.insert(task);
            if (taskId <= 0) {
                continue;
            }
            ids.tasks.add(taskId);
            summary.tasks++;

            int sortOrder = 0;
            if (seed.queue == null) {
                continue;
            }
            for (DemoQueueItem queueSeed : seed.queue) {
                if (queueSeed == null) {
                    continue;
                }
                long customerId = idAt(customerIds, queueSeed.customer);
                if (customerId <= 0) {
                    continue;
                }
                TaskQueueItemEntity item = new TaskQueueItemEntity();
                item.taskId = taskId;
                item.customerId = customerId;
                item.callStatus = safe(queueSeed.callStatus);
                item.retryCount = Math.max(0, queueSeed.retryCount);
                item.nextRetryAt = queueSeed.nextRetryHours > 0
                        ? now + queueSeed.nextRetryHours * HOUR_MS : 0L;
                item.sortOrder = sortOrder++;
                dao.insertQueueItem(item);
                summary.queueItems++;
            }
        }
    }

    private static List<Long> insertDocs(KnowledgeDao dao, List<DemoDoc> seeds, long now,
                                         DemoIds ids, Summary summary) {
        List<Long> docIds = new ArrayList<>();
        if (seeds == null) {
            return docIds;
        }
        int docIndex = 0;
        for (DemoDoc seed : seeds) {
            if (seed == null) {
                continue;
            }
            docIndex++;
            KnowledgeDocEntity doc = new KnowledgeDocEntity();
            doc.title = safe(seed.title);
            doc.category = safe(seed.category);
            doc.docType = safe(seed.docType);
            doc.sourceUri = "";
            doc.contentPreview = safe(seed.contentPreview);
            doc.chunkCount = seed.chunks == null ? 0 : seed.chunks.size();
            doc.hitCount = Math.max(0, seed.hitCount);
            doc.enabled = true;
            doc.updatedAt = now - docIndex * 6L * HOUR_MS;
            long docId = dao.insertDoc(doc);
            if (docId <= 0) {
                continue;
            }
            ids.docs.add(docId);
            docIds.add(docId);
            summary.docs++;

            if (seed.chunks == null || seed.chunks.isEmpty()) {
                continue;
            }
            List<KnowledgeChunkEntity> chunks = new ArrayList<>();
            int chunkIndex = 0;
            for (DemoChunk chunkSeed : seed.chunks) {
                if (chunkSeed == null) {
                    continue;
                }
                KnowledgeChunkEntity chunk = new KnowledgeChunkEntity();
                chunk.docId = docId;
                chunk.chunkIndex = chunkIndex++;
                chunk.chunkText = safe(chunkSeed.text);
                chunk.keywords = safe(chunkSeed.keywords);
                chunks.add(chunk);
            }
            if (!chunks.isEmpty()) {
                dao.insertChunks(chunks);
                summary.chunks += chunks.size();
            }
        }
        return docIds;
    }

    private static void insertCallbacks(CustomerDao customerDao, CallbackDao dao, List<DemoCallback> seeds,
                                        List<Long> customerIds, long now, DemoIds ids, Summary summary) {
        if (seeds == null) {
            return;
        }
        for (DemoCallback seed : seeds) {
            if (seed == null) {
                continue;
            }
            long customerId = idAt(customerIds, seed.customer);
            if (customerId <= 0) {
                continue;
            }
            CustomerEntity customer = customerDao.loadById(customerId);
            if (customer == null) {
                continue;
            }
            CallbackReminderEntity reminder = new CallbackReminderEntity();
            reminder.customerId = customerId;
            reminder.customerName = customer.name;
            reminder.phone = customer.phone;
            reminder.remindAt = now + Math.max(1L, seed.hoursFromNow) * HOUR_MS;
            reminder.reason = safe(seed.reason);
            reminder.isDone = false;
            long id = dao.insert(reminder);
            if (id > 0) {
                ids.callbacks.add(id);
                summary.callbacks++;
            }
        }
    }

    // ---------------- 删除 ----------------

    private static void deleteAll(AppDatabase db, DemoIds ids, List<String> recordingPaths) {
        CallbackDao callbackDao = db.callbackDao();
        CallDao callDao = db.callDao();
        TaskDao taskDao = db.taskDao();
        KnowledgeDao knowledgeDao = db.knowledgeDao();
        CustomerDao customerDao = db.customerDao();
        AgentDao agentDao = db.agentDao();

        if (!ids.callbacks.isEmpty()) {
            com.huixin.outbound.data.repository.Repositories.forEachChunk(
                    new ArrayList<>(ids.callbacks), callbackDao::deleteByIds);
        }
        for (Long recordId : ids.records) {
            List<CallAttemptEntity> attempts = callDao.loadAttempts(recordId);
            if (attempts != null) {
                for (CallAttemptEntity attempt : attempts) {
                    if (attempt != null && attempt.recordingPath != null
                            && !attempt.recordingPath.trim().isEmpty()) {
                        recordingPaths.add(attempt.recordingPath.trim());
                    }
                }
            }
            callDao.deleteRecord(recordId);
        }
        for (Long taskId : ids.tasks) {
            taskDao.deleteById(taskId);
        }
        for (Long docId : ids.docs) {
            knowledgeDao.deleteDocById(docId);
        }
        if (!ids.customers.isEmpty()) {
            com.huixin.outbound.data.repository.Repositories.forEachChunk(
                    new ArrayList<>(ids.customers), customerDao::deleteByIds);
        }
        for (Long agentId : ids.agents) {
            agentDao.deleteById(agentId);
        }
    }

    private static void deleteRecordingFiles(List<String> paths) {
        for (String path : paths) {
            try {
                java.io.File file = new java.io.File(path);
                if (file.isFile() && !file.delete()) {
                    Logger.w(TAG, "删除演示通话录音失败: " + path);
                }
            } catch (Throwable error) {
                Logger.w(TAG, "清理演示通话录音异常: " + path, error);
            }
        }
    }

    // ---------------- 任务计数同步 ----------------

    private static void refreshTasks(Context app, List<Long> taskIds, Runnable done) {
        if (taskIds == null || taskIds.isEmpty()) {
            done.run();
            return;
        }
        refreshTaskAt(app, taskIds, 0, done);
    }

    private static void refreshTaskAt(Context app, List<Long> taskIds, int index, Runnable done) {
        if (index >= taskIds.size()) {
            done.run();
            return;
        }
        TaskRepository.get(app).refreshCounters(taskIds.get(index), new RepositoryCallback<Boolean>() {
            @Override
            public void onSuccess(Boolean result) {
                refreshTaskAt(app, taskIds, index + 1, done);
            }

            @Override
            public void onError(Throwable error) {
                Logger.w(TAG, "重算任务计数失败: " + taskIds.get(index), error);
                refreshTaskAt(app, taskIds, index + 1, done);
            }
        });
    }

    // ---------------- 工具 ----------------

    private static DemoData readAsset(Context app) throws IOException {
        try (InputStream in = app.getAssets().open(ASSET)) {
            String json = new String(CsvCharsetParser.readAll(in), StandardCharsets.UTF_8);
            DemoData data = JsonUtil.fromJson(json, DemoData.class);
            if (data == null) {
                throw new IllegalStateException("演示数据文件解析失败");
            }
            return data;
        }
    }

    private static String readPromptTemplate(Context app) {
        try (InputStream in = app.getAssets().open(PROMPT_ASSET)) {
            return new String(CsvCharsetParser.readAll(in), StandardCharsets.UTF_8).trim();
        } catch (IOException error) {
            Logger.w(TAG, "读取系统提示词模板失败", error);
            return "";
        }
    }

    private static String buildNotesJson(List<DemoNote> notes, long now) {
        List<NoteSeed> seeds = new ArrayList<>();
        if (notes != null) {
            for (DemoNote note : notes) {
                if (note == null || safe(note.text).isEmpty()) {
                    continue;
                }
                seeds.add(new NoteSeed(safe(note.text), now - Math.max(0L, note.hoursAgo) * HOUR_MS));
            }
        }
        String json = JsonUtil.toJson(seeds);
        return json == null || json.isEmpty() ? "[]" : json;
    }

    private static long attemptTime(DemoAttempt seed, long now, int seqNo) {
        long dayStart = TimeUtil.startOfToday();
        long base = dayStart - Math.max(0, seed.dayOffset) * DAY_MS
                + Math.max(0, seed.hour) * HOUR_MS
                + Math.max(0, seed.minute) * MINUTE_MS;
        if (base > now) {
            base = Math.max(dayStart + 1000L, now - seqNo * MINUTE_MS);
        }
        return base;
    }

    private static long resolveDefaultAgent(AgentDao dao, long demoAgentId) {
        List<AgentEntity> agents = dao.loadAll();
        long best = 0L;
        if (agents != null) {
            for (AgentEntity agent : agents) {
                if (agent == null || agent.id == demoAgentId) {
                    continue;
                }
                if (best == 0L || agent.id < best) {
                    best = agent.id;
                }
            }
        }
        return best == 0L ? demoAgentId : best;
    }

    private static DemoIds loadIds(SecurePrefsManager prefs) {
        DemoIds ids = JsonUtil.fromJson(prefs.getDemoIdsJson(), DemoIds.class);
        if (ids == null) {
            return new DemoIds();
        }
        if (ids.agents == null) {
            ids.agents = new ArrayList<>();
        }
        if (ids.customers == null) {
            ids.customers = new ArrayList<>();
        }
        if (ids.tasks == null) {
            ids.tasks = new ArrayList<>();
        }
        if (ids.records == null) {
            ids.records = new ArrayList<>();
        }
        if (ids.docs == null) {
            ids.docs = new ArrayList<>();
        }
        if (ids.callbacks == null) {
            ids.callbacks = new ArrayList<>();
        }
        return ids;
    }

    private static boolean isEmpty(DemoIds ids) {
        return size(ids.agents) + size(ids.customers) + size(ids.tasks)
                + size(ids.records) + size(ids.docs) + size(ids.callbacks) == 0;
    }

    private static int size(List<Long> values) {
        return values == null ? 0 : values.size();
    }

    private static long idAt(List<Long> ids, int index) {
        if (ids == null || index < 0 || index >= ids.size()) {
            return 0L;
        }
        Long value = ids.get(index);
        return value == null ? 0L : value;
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    private static void deliver(RepositoryCallback<Summary> cb, Summary summary) {
        if (cb != null) {
            AppExecutors.runOnMain(() -> cb.onSuccess(summary));
        }
    }

    private static void deliverError(RepositoryCallback<Summary> cb, Throwable error) {
        if (cb != null) {
            AppExecutors.runOnMain(() -> cb.onError(error));
        }
    }

}
