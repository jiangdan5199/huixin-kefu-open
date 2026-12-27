package com.huixin.outbound.service.call;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.data.db.entity.TaskQueueItemEntity;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.data.repository.TaskRepository;
import com.huixin.outbound.hardware.hfp.UsbBtDongleManager;
import com.huixin.outbound.service.ai.BailianKeyVerifier;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 外呼前台服务：单通实况通话 + 批量外呼防频呼状态机。
 *
 * <p>状态机：IDLE → CHECK_WINDOW → CHECK_DAILY_LIMIT → DIALING → RINGING → CONNECTED
 * → AI_LOOP → HANGUP → POST_ANALYZE → RANDOM_COOLDOWN → IDLE。
 */
public class OutboundCallService extends Service {

    private static final String TAG = "CallService";
    private static final long POLL_INTERVAL_MS = 500L;
    private static final long IDLE_POLL_MS = 15_000L;

    public static final String ACTION_START = "com.huixin.outbound.action.START";
    public static final String ACTION_PAUSE = "com.huixin.outbound.action.PAUSE";
    public static final String ACTION_RESUME = "com.huixin.outbound.action.RESUME";
    public static final String ACTION_REFRESH = "com.huixin.outbound.action.REFRESH";
    public static final String ACTION_STOP = "com.huixin.outbound.action.STOP";
    public static final String ACTION_PROMOTE_MIC = "com.huixin.outbound.action.PROMOTE_MIC";

    private enum State {
        IDLE, CHECK_WINDOW, CHECK_DAILY_LIMIT, DIALING, RINGING, CONNECTED, AI_LOOP,
        HANGUP, POST_ANALYZE, RANDOM_COOLDOWN, NEXT
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private SecurePrefsManager prefs;
    private final BatchCallWindowHelper windowHelper = new BatchCallWindowHelper();
    private volatile State state = State.IDLE;
    private volatile boolean paused;
    private volatile boolean pauseAfterCurrentCall;
    private volatile boolean running;
    private volatile boolean idleLogged;
    private volatile long stepSeq;
    private volatile OutboundTaskEntity currentTask;
    private volatile long lastTaskId;
    private volatile List<OutboundTaskEntity> runningSnapshot = new ArrayList<>();
    private volatile TaskQueueItemEntity currentItem;
    private volatile long dialStartedAtMs;
    private volatile long connectedAtMs;
    private volatile long serviceStartedAtMs;
    private volatile boolean startupResetDone;
    private volatile boolean dialInFlight;
    private volatile String lastEngineErrorMsg = "";
    private volatile boolean lastEngineErrorFatal;
    private volatile String lastNotifyTitle = "慧欣客服待命";
    private volatile String lastNotifyContent = "等待拨号指令";

    private final CallSessionManager.Listener sessionListener = new CallSessionManager.Listener() {
        @Override
        public void onSensitiveWord(String word) {
            Logger.w(TAG, "sensitive word in call: " + word);
        }

        @Override
        public void onCallEnded(long recordId, long attemptId) {
            Logger.i(TAG, "call ended record=" + recordId + " attempt=" + attemptId);
        }

        @Override
        public void onError(String message) {
            Logger.e(TAG, "session error: " + message);
            if (message != null && !message.trim().isEmpty()) {
                lastEngineErrorMsg = message.trim();
                if (BailianKeyVerifier.isAuthOrQuotaError(message)
                        || message.contains("重连失败") || message.contains("信号突然")) {
                    lastEngineErrorFatal = true;
                }
            }
        }
    };

    private final UsbBtDongleManager.Listener usbListener = new UsbBtDongleManager.Listener() {
        @Override
        public void onUsbStateChanged(int usbState, android.hardware.usb.UsbDevice device) {
            if (usbState == UsbBtDongleManager.STATE_DETACHED) {
                pauseOrDefer("USB 适配器拔出，任务已暂停", true);
            }
        }

        @Override
        public void onUsbConnectionReady(android.hardware.usb.UsbDevice device,
                                         android.hardware.usb.UsbDeviceConnection connection) {
            Logger.i(TAG, "usb connection ready");
        }
    };

    public static void start(Context context) {
        sendAction(context, ACTION_START);
    }

    public static void refresh(Context context) {
        sendAction(context, ACTION_REFRESH);
    }

    private static void sendAction(Context context, String action) {
        if (context == null) {
            return;
        }
        try {
            Intent intent = new Intent(context, OutboundCallService.class).setAction(action);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Exception error) {
            Logger.w(TAG, "send service action failed: " + action, error);
        }
    }

    /** 仅在人工接管切换且已授录音权限时在前台晋升麦克风前台服务类型。 */
    public static void promoteMicrophone(Context context) {
        if (context == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return;
        }
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return;
        }
        sendAction(context, ACTION_PROMOTE_MIC);
    }

    public static void stop(Context context) {
        if (context != null) {
            context.stopService(new Intent(context, OutboundCallService.class));
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = SecurePrefsManager.get(this);
        serviceStartedAtMs = System.currentTimeMillis();
        CallSessionManager.get().init(this);
        CallSessionManager.get().setListener(sessionListener);
        UsbBtDongleManager.getInstance(this).addListener(usbListener);
        if (!CallSession.get().current().isActive()) {
            TaskRepository.get(this).resetStuckDialingItems(new RepositoryCallback<Boolean>() {
                @Override public void onSuccess(Boolean result) {
                    startupResetDone = true;
                }

                @Override public void onError(Throwable error) {
                    startupResetDone = true;
                }
            });
        } else {
            startupResetDone = true;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        boolean includeMic = ACTION_PROMOTE_MIC.equals(action)
                || CallSession.get().current().humanTakeover;
        String initTitle = running ? lastNotifyTitle : "慧欣客服运行中";
        String initContent = running ? lastNotifyContent : "等待拨号指令";
        if (!startAsForeground(initTitle, initContent, includeMic)) {
            running = false;
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_STOP.equals(action)) {
            running = false;
            dialInFlight = false;
            stepSeq++;
            CallScheduleManager.cancelTaskWake(this);
            releaseWakeLock();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_PAUSE.equals(action)) {
            running = true;
            pauseOrDefer("已暂停", true);
            return START_STICKY;
        }
        if (ACTION_RESUME.equals(action)) {
            running = true;
            resumeTask();
            return START_STICKY;
        }
        if (ACTION_REFRESH.equals(action)) {
            running = true;
            handleRefreshAction();
            return START_STICKY;
        }

        if (!running) {
            running = true;
            paused = false;
            acquireWakeLock();
            scheduleNext(0L);
        } else if (state == State.IDLE && !CallSession.get().current().isActive()) {
            paused = false;
            scheduleNext(0L);
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (CallSession.get().current().isActive()) {
            Logger.w(TAG, "task removed while call active, hangup gracefully");
            CallController.get().hangup(getApplicationContext());
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        running = false;
        dialInFlight = false;
        stepSeq++;
        CallScheduleManager.cancelTaskWake(this);
        CallSessionManager.get().setListener(null);
        UsbBtDongleManager.getInstance(this).removeListener(usbListener);
        releaseWakeLock();
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void handleRefreshAction() {
        if (CallSession.get().current().isActive() && currentItem != null && currentTask != null) {
            final long activeTaskId = currentTask.id;
            TaskRepository.get(this).loadById(activeTaskId, new RepositoryCallback<OutboundTaskEntity>() {
                @Override
                public void onSuccess(OutboundTaskEntity refreshed) {
                    if (refreshed == null || !OutboundTaskEntity.STATUS_RUNNING.equals(refreshed.status)) {
                        pauseAfterCurrentCall = true;
                        updateNotification("将在本通结束后暂停", "已收到暂停指令");
                    } else {
                        currentTask = refreshed;
                    }
                }

                @Override
                public void onError(Throwable error) {
                    Logger.w(TAG, "refresh active task failed", error);
                }
            });
            return;
        }
        paused = false;
        pauseAfterCurrentCall = false;
        stepSeq++;
        acquireWakeLock();
        state = State.IDLE;
        scheduleNext(0L);
    }

    // ---------------- 状态机 ----------------

    private void scheduleNext(long delayMs) {
        if (!running) {
            return;
        }
        mainHandler.removeCallbacks(stepRunnable);
        mainHandler.postDelayed(stepRunnable, Math.max(0L, delayMs));
    }

    private final Runnable stepRunnable = () -> AppExecutors.single().execute(this::step);

    private void step() {
        if (!running) {
            return;
        }
        if (paused && state != State.HANGUP && state != State.POST_ANALYZE) {
            Logger.i(TAG, "task paused, idle");
            releaseWakeLock();
            return;
        }
        if (running && !paused) {
            acquireWakeLock();
        }
        if (!startupResetDone && state == State.IDLE) {
            scheduleNext(200L);
            return;
        }
        if (isManualCallActive() && (state == State.IDLE || state == State.CHECK_WINDOW
                || state == State.CHECK_DAILY_LIMIT || state == State.DIALING)) {
            scheduleNext(2000L);
            return;
        }
        switch (state) {
            case IDLE:
                loadRunningTask();
                break;
            case CHECK_WINDOW:
                checkWindow();
                break;
            case CHECK_DAILY_LIMIT:
                checkDailyLimit();
                break;
            case DIALING:
                pickNextAndDial();
                break;
            case RINGING:
            case CONNECTED:
            case AI_LOOP:
                pollCallState();
                break;
            case HANGUP:
                hangupCurrentCall();
                break;
            case POST_ANALYZE:
                postAnalyze();
                break;
            case RANDOM_COOLDOWN:
                enterCooldown();
                break;
            case NEXT:
            default:
                state = State.IDLE;
                scheduleNext(0L);
                break;
        }
    }

    private void loadRunningTask() {
        final long expectedSeq = stepSeq;
        TaskRepository.get(this).loadAll(new RepositoryCallback<List<OutboundTaskEntity>>() {
            @Override
            public void onSuccess(List<OutboundTaskEntity> tasks) {
                if (!running || expectedSeq != stepSeq) {
                    return;
                }
                List<OutboundTaskEntity> runningTasks = new ArrayList<>();
                if (tasks != null) {
                    for (OutboundTaskEntity task : tasks) {
                        if (task != null && OutboundTaskEntity.STATUS_RUNNING.equals(task.status)) {
                            runningTasks.add(task);
                        }
                    }
                }
                runningSnapshot = runningTasks;
                if (runningTasks.isEmpty()) {
                    if (!idleLogged) {
                        idleLogged = true;
                        Logger.i(TAG, "no running task");
                    }
                    paused = false;
                    pauseAfterCurrentCall = false;
                    currentTask = null;
                    currentItem = null;
                    CallScheduleManager.cancelTaskWake(OutboundCallService.this);
                    if (!CallSession.get().current().isActive()) {
                        releaseWakeLock();
                    }
                    updateNotification("慧欣客服待命", "暂无运行中的任务");
                    state = State.IDLE;
                    scheduleNext(IDLE_POLL_MS);
                    return;
                }
                idleLogged = false;
                paused = false;
                acquireWakeLock();
                OutboundTaskEntity chosen = BatchCallWindowHelper.pickNextRunning(runningTasks, lastTaskId);
                currentTask = chosen;
                lastTaskId = chosen.id;
                state = State.CHECK_WINDOW;
                scheduleNext(0L);
            }

            @Override
            public void onError(Throwable error) {
                if (!running || expectedSeq != stepSeq) {
                    return;
                }
                Logger.e(TAG, "load running task failed", error);
                state = State.IDLE;
                scheduleNext(3000L);
            }
        });
    }

    private void checkWindow() {
        OutboundTaskEntity task = currentTask;
        if (task == null) {
            state = State.IDLE;
            scheduleNext(1000L);
            return;
        }
        long now = System.currentTimeMillis();
        if (task.scheduleWindow != null && !task.scheduleWindow.trim().isEmpty()
                && !TimeUtil.hasValidWindows(task.scheduleWindow)) {
            pauseSingleTask(task, "拨打时段格式无效，请在任务配置中修正");
            return;
        }
        if (TimeUtil.isWithinWindow(task.scheduleWindow, now)) {
            CallScheduleManager.cancelTaskWake(this);
            state = State.CHECK_DAILY_LIMIT;
            scheduleNext(0L);
            return;
        }
        OutboundTaskEntity alt = BatchCallWindowHelper.findAlternativeInWindow(runningSnapshot, task.id, now);
        if (alt != null) {
            currentTask = alt;
            lastTaskId = alt.id;
            state = State.CHECK_DAILY_LIMIT;
            scheduleNext(0L);
            return;
        }
        long wakeAt = BatchCallWindowHelper.earliestWindowStart(runningSnapshot, now);
        CallScheduleManager.scheduleTaskWake(this, wakeAt);
        releaseWakeLock();
        updateNotification("任务已挂起", "不在拨打时段，将在时段开启时自动继续");
        Logger.i(TAG, "outside schedule window, wakeAt=" + wakeAt);
        state = State.IDLE;
        scheduleNext(Math.min(Math.max(5000L, wakeAt - now), 30L * 60_000L));
    }

    private void checkDailyLimit() {
        final long expectedSeq = stepSeq;
        final long tomorrowWakeAt = TimeUtil.endOfToday() + 60_000L;
        int limit = prefs.getDailyCallLimit();
        CallRepository.get(this).todayStats(new RepositoryCallback<CallRepository.TodayStats>() {
            @Override
            public void onSuccess(CallRepository.TodayStats stats) {
                if (!running || expectedSeq != stepSeq) {
                    return;
                }
                if (stats != null && stats.totalCalls >= limit) {
                    Logger.w(TAG, "daily limit reached: " + stats.totalCalls + "/" + limit + ", schedule tomorrow");
                    long wakeAt = tomorrowWakeAt;
                    CallScheduleManager.scheduleTaskWake(OutboundCallService.this, wakeAt);
                    releaseWakeLock();
                    updateNotification("已达单日外呼上限", "将于明日自动恢复继续拨打");
                    state = State.IDLE;
                    scheduleNext(Math.min(Math.max(60_000L, wakeAt - System.currentTimeMillis()), 30L * 60_000L));
                    return;
                }
                state = State.DIALING;
                scheduleNext(0L);
            }

            @Override
            public void onError(Throwable error) {
                if (!running || expectedSeq != stepSeq) {
                    return;
                }
                Logger.e(TAG, "today stats failed", error);
                state = State.DIALING;
                scheduleNext(0L);
            }
        });
    }

    private void pickNextAndDial() {
        if (dialInFlight) {
            return;
        }
        OutboundTaskEntity task = currentTask;
        if (task == null) {
            state = State.IDLE;
            scheduleNext(1000L);
            return;
        }
        final long expectedSeq = stepSeq;
        final long now = System.currentTimeMillis();
        dialInFlight = true;
        TaskRepository.get(this).loadNextPending(task.id, now, new RepositoryCallback<TaskQueueItemEntity>() {
            @Override
            public void onSuccess(TaskQueueItemEntity item) {
                if (!running || expectedSeq != stepSeq) {
                    dialInFlight = false;
                    return;
                }
                if (item != null) {
                    currentItem = item;
                    loadCustomerAndAgent(task, item, expectedSeq);
                    return;
                }
                checkFutureRetryOrFinish(task, now, expectedSeq);
            }

            @Override
            public void onError(Throwable error) {
                dialInFlight = false;
                if (!running || expectedSeq != stepSeq) {
                    return;
                }
                Logger.e(TAG, "load next pending failed", error);
                state = State.IDLE;
                scheduleNext(2000L);
            }
        });
    }

    private void checkFutureRetryOrFinish(OutboundTaskEntity task, long now, long expectedSeq) {
        final List<OutboundTaskEntity> snapshotCopy = runningSnapshot == null
                ? null : new ArrayList<>(runningSnapshot);
        AppExecutors.io().execute(() -> {
            if (!running || expectedSeq != stepSeq) {
                dialInFlight = false;
                return;
            }
            if (snapshotCopy != null && snapshotCopy.size() > 1) {
                for (OutboundTaskEntity alt : snapshotCopy) {
                    if (alt == null || alt.id == task.id) {
                        continue;
                    }
                    if (!TimeUtil.isWithinWindow(alt.scheduleWindow, now)) {
                        continue;
                    }
                    TaskQueueItemEntity altItem = TaskRepository.get(this).loadNextPendingSync(alt.id, now);
                    if (altItem != null) {
                        if (!running || expectedSeq != stepSeq) {
                            dialInFlight = false;
                            return;
                        }
                        currentTask = alt;
                        lastTaskId = alt.id;
                        currentItem = altItem;
                        loadCustomerAndAgent(alt, altItem, expectedSeq);
                        return;
                    }
                }
            }
            TaskRepository.get(this).loadEarliestNextRetryAt(task.id, now, new RepositoryCallback<Long>() {
                @Override
                public void onSuccess(Long earliestRetryAt) {
                    dialInFlight = false;
                    if (!running || expectedSeq != stepSeq) {
                        return;
                    }
                    long retryAt = earliestRetryAt == null ? 0L : earliestRetryAt;
                    if (retryAt <= 0L) {
                        finishTask(task);
                        return;
                    }
                    CallScheduleManager.scheduleTaskWake(OutboundCallService.this, retryAt);
                    releaseWakeLock();
                    updateNotification("等待未接重呼", "队列客户在重呼冷却期，到点自动续播");
                    state = State.IDLE;
                    scheduleNext(Math.min(Math.max(5000L, retryAt - System.currentTimeMillis()), 15L * 60_000L));
                }

                @Override
                public void onError(Throwable error) {
                    dialInFlight = false;
                    if (!running || expectedSeq != stepSeq) {
                        return;
                    }
                    state = State.IDLE;
                    scheduleNext(3000L);
                }
            });
        });
    }

    private void loadCustomerAndAgent(OutboundTaskEntity task, TaskQueueItemEntity item, long expectedSeq) {
        CustomerRepository.get(this).loadById(item.customerId, new RepositoryCallback<CustomerEntity>() {
            @Override
            public void onSuccess(CustomerEntity customer) {
                if (!running || expectedSeq != stepSeq) {
                    return;
                }
                if (customer == null) {
                    skipItem(item, "客户不存在");
                    return;
                }
                if (!PhoneUtil.isValid(customer.phone)) {
                    skipItem(item, "客户号码无效");
                    return;
                }
                String dncReason = CustomerDncPolicy.blockReason(customer);
                if (!dncReason.isEmpty()) {
                    skipItem(item, dncReason);
                    return;
                }
                long crossCoolingMs = 10L * 60_000L;
                long nowMs = System.currentTimeMillis();
                if (nowMs - customer.lastCallAt < crossCoolingMs && item.retryCount == 0) {
                    dialInFlight = false;
                    item.nextRetryAt = customer.lastCallAt + crossCoolingMs;
                    TaskRepository.get(OutboundCallService.this).updateQueueItem(item, null);
                    currentItem = null;
                    state = State.IDLE;
                    scheduleNext(1000L);
                    return;
                }
                AgentRepository.get(getApplicationContext()).loadById(task.agentId,
                        new RepositoryCallback<AgentEntity>() {
                            @Override
                            public void onSuccess(AgentEntity agent) {
                                if (!running || expectedSeq != stepSeq) {
                                    dialInFlight = false;
                                    return;
                                }
                                if (agent == null || !agent.enabled) {
                                    dialInFlight = false;
                                    currentItem = null;
                                    pauseSingleTask(task, "关联智能体不存在或已停用");
                                    return;
                                }
                                dialCurrentAsync(customer, agent, item, expectedSeq);
                            }

                            @Override
                            public void onError(Throwable error) {
                                dialInFlight = false;
                                if (!running || expectedSeq != stepSeq) {
                                    return;
                                }
                                skipItem(item, "智能体加载失败");
                            }
                        });
            }

            @Override
            public void onError(Throwable error) {
                dialInFlight = false;
                if (!running || expectedSeq != stepSeq) {
                    return;
                }
                skipItem(item, "客户加载失败");
            }
        });
    }

    private void dialCurrentAsync(CustomerEntity customer, AgentEntity agent,
                                  TaskQueueItemEntity item, long expectedSeq) {
        DialPreflight.Result preflight = DialPreflight.task(this);
        if (preflight.mode != DialPreflight.Mode.AI) {
            dialInFlight = false;
            if (System.currentTimeMillis() - serviceStartedAtMs < 25_000L
                    && preflight.message != null
                    && (preflight.message.contains("HFP") || preflight.message.contains("USB"))) {
                Logger.i(TAG, "waiting hardware init before pausing task: " + preflight.message);
                updateNotification("等待蓝牙适配器就绪", "设备初始化中，就绪后自动继续外呼");
                currentItem = null;
                state = State.IDLE;
                scheduleNext(3000L);
                return;
            }
            currentItem = null;
            pauseOrDefer(preflight.message, true);
            return;
        }
        if (CallController.get().isPeerPhoneBusy() || CallController.get().isHangupClearing()) {
            dialInFlight = false;
            Logger.i(TAG, "peer phone busy or clearing hangup, defer next dial");
            currentItem = null;
            state = State.IDLE;
            scheduleNext(1200L);
            return;
        }
        lastEngineErrorMsg = "";
        lastEngineErrorFatal = false;
        BailianKeyVerifier.verify(this, keyResult -> {
            if (!running || expectedSeq != stepSeq) {
                dialInFlight = false;
                return;
            }
            if (keyResult == null || !keyResult.ok) {
                dialInFlight = false;
                currentItem = null;
                String reason = "百炼 Key 校验失败：" + (keyResult == null ? "未知错误" : keyResult.message);
                pauseOrDefer(reason, true);
                return;
            }
            AgentRepository.get(getApplicationContext()).loadStages(agent.id,
                    new RepositoryCallback<List<AgentStageEntity>>() {
                        @Override
                        public void onSuccess(List<AgentStageEntity> stages) {
                            if (!running || expectedSeq != stepSeq) {
                                dialInFlight = false;
                                return;
                            }
                            startDial(agent, customer, item, stages == null ? 0 : stages.size(), expectedSeq);
                        }

                        @Override
                        public void onError(Throwable error) {
                            if (!running || expectedSeq != stepSeq) {
                                dialInFlight = false;
                                return;
                            }
                            Logger.w(TAG, "load stages failed, dial without stage count", error);
                            startDial(agent, customer, item, 0, expectedSeq);
                        }
                    });
        });
    }

    private void startDial(AgentEntity agent, CustomerEntity customer, TaskQueueItemEntity item,
                           int stageTotal, long expectedSeq) {
        dialStartedAtMs = System.currentTimeMillis();
        connectedAtMs = 0L;
        CallController.get().dial(this, agent.id, customer.id, customer.name, customer.phone, stageTotal,
                (success, message) -> {
                    dialInFlight = false;
                    if (!running || expectedSeq != stepSeq) {
                        return;
                    }
                    if (!success) {
                        Logger.w(TAG, "dial failed: " + message);
                        if (TaskQueueOutcomeHelper.isEnvironmentFailure(message)) {
                            currentItem = null;
                            pauseOrDefer(message, true);
                            return;
                        }
                        markMissedAndContinue("拨号失败：" + message);
                        return;
                    }
                    item.callStatus = TaskQueueItemEntity.STATUS_DIALING;
                    TaskRepository.get(this).updateQueueItem(item, null);
                    state = State.RINGING;
                    updateNotification("正在外呼", customer.name + " · " + maskPhone(customer.phone));
                    scheduleNext(POLL_INTERVAL_MS);
                });
    }

    private boolean isManualCallActive() {
        CallSession.Snapshot snapshot = CallSession.get().current();
        return snapshot.isActive() && currentItem == null;
    }

    private void pollCallState() {
        CallSession.Snapshot snapshot = CallSession.get().current();
        long now = System.currentTimeMillis();
        if (!snapshot.isActive()) {
            state = State.POST_ANALYZE;
            scheduleNext(0L);
            return;
        }
        if (snapshot.isConnected() && connectedAtMs <= 0L) {
            connectedAtMs = now;
            state = State.AI_LOOP;
        }
        if (connectedAtMs <= 0L && now - dialStartedAtMs > prefs.getRingTimeoutSec() * 1000L) {
            Logger.w(TAG, "ring timeout, send hangup");
            CallController.get().hangup(this);
            state = State.HANGUP;
            scheduleNext(300L);
            return;
        }
        int maxDurationSec = prefs.getMaxCallDurationSec();
        if (maxDurationSec > 0 && connectedAtMs > 0L
                && now - connectedAtMs > maxDurationSec * 1000L) {
            Logger.w(TAG, "max call duration reached, hangup");
            CallController.get().hangup(this);
            state = State.HANGUP;
            scheduleNext(300L);
            return;
        }
        scheduleNext(POLL_INTERVAL_MS);
    }

    private void hangupCurrentCall() {
        if (!CallSession.get().current().isActive() && !CallController.get().isHangupClearing()) {
            state = State.POST_ANALYZE;
            scheduleNext(0L);
            return;
        }
        scheduleNext(POLL_INTERVAL_MS);
    }

    private void postAnalyze() {
        TaskQueueItemEntity item = currentItem;
        currentItem = null;
        if (item != null && CallSessionManager.get().wasLastCallInvalidNumber()) {
            TaskQueueOutcomeHelper.skipItem(
                    this, currentTask, item, "运营商提示空号或停机", this::finishPostAnalyze);
            return;
        }
        boolean errorAborted = CallSessionManager.get().wasLastCallErrorAborted() || lastEngineErrorFatal;
        boolean connected = !errorAborted && CallSessionManager.get().wasLastCallConnected();
        if (errorAborted) {
            BailianKeyVerifier.invalidate(this);
            pauseAfterCurrentCall = true;
            String err = lastEngineErrorMsg.isEmpty() ? "模型或网络异常" : lastEngineErrorMsg;
            updateNotification("AI 异常触发熔断暂停", err);
            Logger.w(TAG, "batch circuit-breaker pause after call error: " + err);
        }
        TaskQueueOutcomeHelper.settleAttempt(
                this, currentTask, item, connected, prefs.getMaxRetry(), this::finishPostAnalyze);
    }

    private void finishPostAnalyze() {
        if (pauseAfterCurrentCall) {
            pauseAfterCurrentCall = false;
            paused = true;
            state = State.IDLE;
            updateNotification("任务已暂停", "已于本通通话结束后暂停");
            releaseWakeLock();
            return;
        }
        state = State.RANDOM_COOLDOWN;
        scheduleNext(0L);
    }

    private void enterCooldown() {
        int[] range = TaskRetryPolicy.cooldownRangeSec(
                currentTask, prefs.getCooldownMinSec(), prefs.getCooldownMaxSec());
        int seconds = ThreadLocalRandom.current().nextInt(range[0], range[1] + 1);
        Logger.i(TAG, "cooldown " + seconds + "s before next call");
        updateNotification("外呼任务进行中", "防频呼间隔 " + seconds + " 秒后拨打下一通");
        state = State.NEXT;
        scheduleNext(seconds * 1000L);
    }

    private void markMissedAndContinue(String reason) {
        dialInFlight = false;
        Logger.w(TAG, "call missed: " + reason);
        TaskQueueItemEntity item = currentItem;
        currentItem = null;
        TaskQueueOutcomeHelper.settleAttempt(this, currentTask, item, false, prefs.getMaxRetry(), this::finishPostAnalyze);
    }

    private void skipItem(TaskQueueItemEntity item, String reason) {
        dialInFlight = false;
        currentItem = null;
        TaskQueueOutcomeHelper.skipItem(this, currentTask, item, reason, this::finishPostAnalyze);
    }

    private void finishTask(OutboundTaskEntity task) {
        Logger.i(TAG, "task queue exhausted: " + task.name);
        currentItem = null;
        TaskQueueOutcomeHelper.updateTaskStatus(this, task.id, OutboundTaskEntity.STATUS_DONE, () -> {
            currentTask = null; state = State.IDLE; scheduleNext(0L);
        }, () -> { state = State.IDLE; scheduleNext(1000L); });
    }

    private void pauseSingleTask(OutboundTaskEntity task, String reason) {
        TaskQueueOutcomeHelper.updateTaskStatus(this, task.id, OutboundTaskEntity.STATUS_PAUSED, () -> {
            currentTask = null; currentItem = null; updateNotification("任务已暂停", reason);
            state = State.IDLE; scheduleNext(0L);
        }, () -> pauseOrDefer(reason, true));
    }

    private void pauseOrDefer(String reason, boolean syncDb) {
        if (CallSession.get().current().isActive() && currentItem != null) {
            pauseAfterCurrentCall = true;
            if (syncDb) {
                TaskRepository.get(this).pauseAllRunning(null);
            }
            updateNotification("将在本通结束后暂停", reason);
            return;
        }
        paused = true;
        dialInFlight = false;
        pauseAfterCurrentCall = false;
        currentItem = null;
        stepSeq++;
        CallScheduleManager.cancelTaskWake(this);
        if (syncDb) {
            TaskRepository.get(this).pauseAllRunning(null);
        }
        updateNotification("任务已暂停", reason);
        releaseWakeLock();
        Logger.i(TAG, "task paused: " + reason);
    }

    public void pauseTask(String reason) {
        pauseOrDefer(reason, true);
    }

    public void resumeTask() {
        paused = false;
        pauseAfterCurrentCall = false;
        acquireWakeLock();
        updateNotification("任务已恢复", "正在重新调度");
        CallSession.Snapshot snapshot = CallSession.get().current();
        if (snapshot.isActive() && currentItem != null) {
            state = snapshot.isConnected() ? State.AI_LOOP : State.RINGING;
            scheduleNext(POLL_INTERVAL_MS);
            return;
        }
        state = State.IDLE;
        scheduleNext(0L);
    }

    // ---------------- 通知与保活 ----------------

    private boolean startAsForeground(String title, String content, boolean includeMicrophone) {
        if (BatchCallNotifier.startForeground(this, title, content, paused, includeMicrophone)) {
            lastNotifyTitle = title;
            lastNotifyContent = content;
            return true;
        }
        return false;
    }

    private void updateNotification(String title, String content) {
        lastNotifyTitle = title;
        lastNotifyContent = content;
        BatchCallNotifier.update(this, title, content, paused);
    }

    private void acquireWakeLock() {
        windowHelper.acquireWakeLock(this);
    }

    private void releaseWakeLock() {
        windowHelper.releaseWakeLock();
    }

    private static String maskPhone(String phone) {
        return PhoneUtil.mask(phone);
    }
}
