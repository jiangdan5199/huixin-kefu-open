package com.huixin.outbound.ui.workbench;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.github.mikephil.charting.charts.BarChart;
import com.github.mikephil.charting.components.Legend;
import com.github.mikephil.charting.components.XAxis;
import com.github.mikephil.charting.components.YAxis;
import com.github.mikephil.charting.data.BarData;
import com.github.mikephil.charting.data.BarDataSet;
import com.github.mikephil.charting.data.BarEntry;
import com.github.mikephil.charting.formatter.IndexAxisValueFormatter;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.db.entity.CallbackReminderEntity;
import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.CallbackRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.data.repository.TaskRepository;
import com.huixin.outbound.service.call.DialPreflight;
import com.huixin.outbound.databinding.WbFragmentWorkbenchBinding;
import com.huixin.outbound.hardware.hfp.HfpBridgeController;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.dialer.OutboundDialHelper;
import com.huixin.outbound.ui.main.MainNavigator;
import com.huixin.outbound.util.FormatUtil;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作台（Tab 0）：问候与 HFP 状态、今日外呼数据、4 象限快捷入口、预约回拨提醒条，
 * 以及「最近通话 / 待办任务 / 时段趋势」三段切换。
 */
public class WorkbenchFragment extends BaseFragment {

    private static final int RECENT_LIMIT = 20;
    private static final String TAG = "Workbench";
    private static final int TAB_RECENT = 0;
    private static final int TAB_TODO = 1;
    private static final int TAB_TREND = 2;
    private static final float CHART_TEXT_SIZE = 11f;
    private static final float CHART_BAR_WIDTH = 0.3f;
    private static final float CHART_GROUP_SPACE = 0.12f;
    private static final float CHART_BAR_SPACE = 0.02f;

    private WbFragmentWorkbenchBinding binding;
    private RecentCallAdapter recentAdapter;
    private TodoTaskAdapter todoAdapter;
    private int currentTab = TAB_RECENT;
    private boolean trendLoading;
    private boolean hasAgents;
    private boolean hfpReadyOrBound;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = WbFragmentWorkbenchBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Context context = requireContext();

        binding.wbRecentList.setLayoutManager(new LinearLayoutManager(context));
        binding.wbRecentList.setHasFixedSize(false);
        recentAdapter = new RecentCallAdapter(record -> {
            MainNavigator navigator = nav();
            if (navigator != null) {
                navigator.openCallDetail(record.id);
            }
        });
        binding.wbRecentList.setAdapter(recentAdapter);

        binding.wbTodoList.setLayoutManager(new LinearLayoutManager(context));
        binding.wbTodoList.setHasFixedSize(false);
        todoAdapter = new TodoTaskAdapter(task -> {
            MainNavigator navigator = nav();
            if (navigator != null) {
                navigator.openTaskForm(task.id);
            }
        }, this::toggleTask);
        binding.wbTodoList.setAdapter(todoAdapter);

        setupTrendChart();
        wireClicks();
        setupQuickstartCard();

        com.huixin.outbound.ui.settings.BailianConfigDialog.addSavedListener(bailianSavedListener);
        refreshQuickstartState();
        observeData();
        applyTabState();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshQuickstartState();
        loadTodayStats();
    }

    @Override
    public void onDestroyView() {
        com.huixin.outbound.ui.settings.BailianConfigDialog.removeSavedListener(bailianSavedListener);
        binding = null;
        recentAdapter = null;
        todoAdapter = null;
        trendLoading = false;
        lastQuickstartAllDone = null;
        quickstartUserToggledWhenReady = false;
        super.onDestroyView();
    }

    private final Runnable bailianSavedListener = this::refreshQuickstartState;
    private Boolean lastQuickstartAllDone;
    private boolean quickstartUserToggledWhenReady;

    @Override
    public String pageTitle() {
        return "";
    }

    @Override
    public boolean showsHeaderActions() {
        return true;
    }

    @Override
    public void onPageShown() {
        refreshQuickstartState();
        loadTodayStats();
        applyTabState();
    }

    // ---------------- 交互绑定 ----------------

    private void wireClicks() {
        MainNavigator navigator = nav();
        binding.wbTryCall.setOnClickListener(v -> {
            if (navigator == null) {
                return;
            }
            // 预填最近一次通话的客户与号码（只预填，不自动起呼）
            com.huixin.outbound.data.repository.CallRepository.get(requireContext())
                    .loadRecentRecords(1, new com.huixin.outbound.data.repository.RepositoryCallback<
                            java.util.List<com.huixin.outbound.data.db.entity.CallRecordEntity>>() {
                        @Override
                        public void onSuccess(java.util.List<com.huixin.outbound.data.db.entity.CallRecordEntity> records) {
                            if (records == null || records.isEmpty()) {
                                navigator.openDialerWithCustomer(0L, "", "");
                                return;
                            }
                            com.huixin.outbound.data.db.entity.CallRecordEntity latest = records.get(0);
                            navigator.openDialerWithCustomer(latest.customerId, latest.customerName, latest.phone);
                        }

                        @Override
                        public void onError(Throwable error) {
                            navigator.openDialerWithCustomer(0L, "", "");
                        }
                    });
        });
        binding.wbHighIntentEntry.setOnClickListener(v -> {
            if (navigator != null) {
                navigator.openIntentOverview();
            }
        });
        binding.wbQuickDialer.setOnClickListener(v -> {
            if (navigator != null) {
                navigator.selectTab(MainNavigator.TAB_DIALER);
            }
        });
        binding.wbQuickNewTask.setOnClickListener(v -> {
            if (navigator != null) {
                navigator.openTaskForm(0L);
            }
        });
        binding.wbQuickKb.setOnClickListener(v -> {
            if (navigator != null) {
                navigator.openKnowledgeBase();
            }
        });
        binding.wbQuickSettings.setOnClickListener(v -> {
            if (navigator != null) {
                navigator.openSettings();
            }
        });
        binding.wbCallbackBanner.setOnClickListener(v -> openCallbackReminders());
        binding.wbTabRecent.setOnClickListener(v -> switchTab(TAB_RECENT));
        binding.wbTabTodo.setOnClickListener(v -> switchTab(TAB_TODO));
        binding.wbTabTrend.setOnClickListener(v -> switchTab(TAB_TREND));
        binding.wbMore.setOnClickListener(v -> {
            if (navigator == null) {
                return;
            }
            if (currentTab == TAB_TODO) {
                navigator.selectTab(MainNavigator.TAB_TASKS);
            } else if (currentTab == TAB_TREND) {
                navigator.openStatistics();
            } else {
                navigator.openCallRecords();
            }
        });
    }

    // ---------------- 新机 3 步快速就绪 ----------------

    private void setupQuickstartCard() {
        if (binding == null) {
            return;
        }
        SecurePrefsManager prefs = SecurePrefsManager.get(requireContext());
        applyQuickstartCollapsed(prefs.isQuickstartCollapsed());
        binding.wbQuickstart.wbQuickstartToggle.setOnClickListener(v -> {
            boolean next = binding.wbQuickstart.wbQuickstartBody.getVisibility() == View.VISIBLE;
            if (Boolean.TRUE.equals(lastQuickstartAllDone)) {
                quickstartUserToggledWhenReady = true;
            } else {
                prefs.setQuickstartCollapsed(next);
            }
            applyQuickstartCollapsed(next);
        });
        binding.wbQuickstart.wbStepHfp.setOnClickListener(v -> {
            MainNavigator navigator = nav();
            if (navigator != null) {
                navigator.openHfpPairingDialog();
            }
        });
        binding.wbQuickstart.wbStepBailian.setOnClickListener(v -> {
            MainNavigator navigator = nav();
            if (navigator != null) {
                navigator.openBailianKeyDialog();
            }
        });
        binding.wbQuickstart.wbStepAgent.setOnClickListener(v -> {
            MainNavigator navigator = nav();
            if (navigator != null) {
                navigator.selectTab(MainNavigator.TAB_AGENTS);
            }
        });
    }

    private void applyQuickstartCollapsed(boolean collapsed) {
        if (binding == null) {
            return;
        }
        binding.wbQuickstart.wbQuickstartBody.setVisibility(collapsed ? View.GONE : View.VISIBLE);
        binding.wbQuickstart.wbQuickstartChevron.setImageResource(
                collapsed ? R.drawable.ic_chevron_down : R.drawable.ic_chevron_up);
    }

    private void refreshQuickstartState() {
        if (binding == null) {
            return;
        }
        Context context = requireContext();
        SecurePrefsManager prefs = SecurePrefsManager.get(context);
        boolean hfpDone = hfpReadyOrBound || !prefs.getBoundMac().isEmpty();
        boolean bailianDone = prefs.hasBailianConfig();
        boolean agentDone = hasAgents;
        int completed = (hfpDone ? 1 : 0) + (bailianDone ? 1 : 0) + (agentDone ? 1 : 0);

        binding.wbQuickstart.wbQuickstartProgress.setText(completed + "/3 已完成");
        boolean allDone = completed == 3;
        Boolean prevAllDone = lastQuickstartAllDone;
        lastQuickstartAllDone = allDone;
        if (allDone) {
            if (!Boolean.TRUE.equals(prevAllDone)) {
                quickstartUserToggledWhenReady = false;
                prefs.setQuickstartCollapsed(true);
            }
            if (!quickstartUserToggledWhenReady) {
                applyQuickstartCollapsed(true);
            }
        } else if (Boolean.TRUE.equals(prevAllDone)) {
            quickstartUserToggledWhenReady = false;
            prefs.setQuickstartCollapsed(false);
            applyQuickstartCollapsed(false);
        }
        binding.wbQuickstart.wbQuickstartProgress.setBackgroundResource(
                allDone ? R.drawable.bg_chip_green : R.drawable.bg_chip_brand);
        binding.wbQuickstart.wbQuickstartProgress.setTextColor(context.getColor(
                allDone ? R.color.semantic_green : R.color.brand_primary));

        bindQuickstartStep(binding.wbQuickstart.wbStepHfpNum,
                binding.wbQuickstart.wbStepHfpState, "1", hfpDone, "已配对", "去配对");
        bindQuickstartStep(binding.wbQuickstart.wbStepBailianNum,
                binding.wbQuickstart.wbStepBailianState, "2", bailianDone, "已配置", "去配置");
        bindQuickstartStep(binding.wbQuickstart.wbStepAgentNum,
                binding.wbQuickstart.wbStepAgentState, "3", agentDone, "已就绪", "去创建");
    }

    private void bindQuickstartStep(TextView numView, TextView stateView, String stepNum,
                                    boolean done, String doneText, String todoText) {
        Context context = requireContext();
        numView.setText(done ? "✓" : stepNum);
        numView.setBackgroundResource(done ? R.drawable.bg_chip_green : R.drawable.bg_chip_brand);
        numView.setTextColor(context.getColor(done ? R.color.semantic_green : R.color.brand_primary));
        stateView.setText(done ? doneText : todoText);
        stateView.setTextColor(context.getColor(done ? R.color.semantic_green : R.color.brand_primary));
    }

    private void observeData() {
        Context context = requireContext();

        CallRepository.get(context).observeAllRecords().observe(getViewLifecycleOwner(), records -> {
            if (binding == null || recentAdapter == null) {
                return;
            }
            List<CallRecordEntity> data = records == null ? new ArrayList<>() : records;
            List<CallRecordEntity> limited = data.size() > RECENT_LIMIT
                    ? new ArrayList<>(data.subList(0, RECENT_LIMIT)) : new ArrayList<>(data);
            recentAdapter.submit(limited);
            loadRecordBriefs(limited);
            loadTodayStats();
            if (currentTab == TAB_TREND) {
                loadTrend();
            }
            refreshEmptyState();
        });

        TaskRepository.get(context).observeAll().observe(getViewLifecycleOwner(), tasks -> {
            if (binding == null || todoAdapter == null) {
                return;
            }
            List<OutboundTaskEntity> filtered = new ArrayList<>();
            if (tasks != null) {
                for (OutboundTaskEntity task : tasks) {
                    if (task == null) {
                        continue;
                    }
                    if (OutboundTaskEntity.STATUS_RUNNING.equals(task.status)
                            || OutboundTaskEntity.STATUS_PAUSED.equals(task.status)) {
                        filtered.add(task);
                    }
                }
            }
            todoAdapter.submit(filtered);
            refreshEmptyState();
        });

        AgentRepository.get(context).observeAll().observe(getViewLifecycleOwner(), agents -> {
            if (binding == null || todoAdapter == null) {
                return;
            }
            Map<Long, TodoTaskAdapter.AgentBrief> briefs = new HashMap<>();
            if (agents != null) {
                for (AgentEntity agent : agents) {
                    if (agent != null) {
                        briefs.put(agent.id, new TodoTaskAdapter.AgentBrief(agent.shortName, agent.avatarUri));
                    }
                }
            }
            todoAdapter.submitAgents(briefs);
            hasAgents = !briefs.isEmpty();
            refreshQuickstartState();
        });

        CallbackRepository.get(context).observePending().observe(getViewLifecycleOwner(), reminders -> {
            if (binding == null) {
                return;
            }
            bindCallbackBanner(reminders);
        });

        HfpBridgeController.get(context).observeState().observe(getViewLifecycleOwner(), state -> {
            if (binding == null) {
                return;
            }
            hfpReadyOrBound = state != null && (state.hfpConnected || !state.boundMac.isEmpty());
            refreshQuickstartState();
        });
    }

    /** 工作台直接启动 / 暂停任务：启动前做 AI 模式环境预检，状态落库后由外呼前台服务自动接管调度。 */
    private void toggleTask(OutboundTaskEntity task) {
        boolean running = OutboundTaskEntity.STATUS_RUNNING.equals(task.status);
        if (!running) {
            DialPreflight.Result preflight = DialPreflight.task(requireContext());
            if (preflight.mode != DialPreflight.Mode.AI) {
                toast(preflight.message);
                return;
            }
        }
        String next = running ? OutboundTaskEntity.STATUS_PAUSED : OutboundTaskEntity.STATUS_RUNNING;
        final Context appContext = requireContext().getApplicationContext();
        TaskRepository.get(appContext).setStatus(task.id, next, new RepositoryCallback<Boolean>() {
            @Override
            public void onSuccess(Boolean result) {
                if (running) {
                    toast("任务已暂停");
                    com.huixin.outbound.service.call.OutboundCallService.refresh(appContext);
                } else {
                    toast("任务已启动，将按拨打时段自动拨打");
                    // 唤醒外呼前台服务立即调度
                    com.huixin.outbound.service.call.OutboundCallService.refresh(appContext);
                }
            }

            @Override
            public void onError(Throwable error) {
                toastError(error);
            }
        });
    }

    private void loadRecordBriefs(List<CallRecordEntity> records) {        if (records.isEmpty()) {
            if (recentAdapter != null) {
                recentAdapter.submitBriefs(null);
            }
            return;
        }
        List<Long> ids = new ArrayList<>();
        for (CallRecordEntity record : records) {
            ids.add(record.id);
        }
        Context context = getContext();
        if (context == null) {
            return;
        }
        CallStatsQuery.recordBriefs(context, ids,
                new RepositoryCallback<Map<Long, CallStatsQuery.RecordBrief>>() {
                    @Override
                    public void onSuccess(Map<Long, CallStatsQuery.RecordBrief> result) {
                        if (recentAdapter != null) {
                            recentAdapter.submitBriefs(result);
                        }
                    }

                    @Override
                    public void onError(Throwable error) {
                        Logger.w(TAG, "读取通话摘要失败", error);
                    }
                });
    }

    private void loadTodayStats() {
        Context context = getContext();
        if (context == null || binding == null) {
            return;
        }
        CallRepository.get(context).todayStats(new RepositoryCallback<CallRepository.TodayStats>() {
            @Override
            public void onSuccess(CallRepository.TodayStats stats) {
                if (binding == null || stats == null) {
                    return;
                }
                int total = Math.max(0, stats.totalCalls);
                int connected = Math.max(0, Math.min(stats.connectedCalls, total));
                int dailyLimit = Math.max(1, SecurePrefsManager.get(context).getDailyCallLimit());
                binding.wbTotalCalls.setText(String.valueOf(total));
                binding.wbTotalSub.setText("/ " + dailyLimit + " 通");
                int percent = Math.min(100, Math.round(total * 100f / dailyLimit));
                ProgressFill.apply(binding.wbProgressFill, binding.wbProgressRest, percent);
                binding.wbProgressText.setText("已完成 " + total + " / " + dailyLimit + " 通 · 接通 " + connected + " 通");
                binding.wbConnectRate.setText(FormatUtil.percent(connected, total));
                binding.wbHighIntentValue.setText(Math.max(0, stats.highIntentCalls) + " 位");
                binding.wbAvgDuration.setText(TimeUtil.formatDuration(stats.avgDurationSec));
            }

            @Override
            public void onError(Throwable error) {
                toastError(error);
            }
        });
    }

    private void bindCallbackBanner(List<CallbackReminderEntity> reminders) {
        if (reminders == null || reminders.isEmpty()) {
            binding.wbCallbackBanner.setVisibility(View.GONE);
            return;
        }
        CallbackReminderEntity nearest = reminders.get(0);
        for (CallbackReminderEntity item : reminders) {
            if (item != null && (nearest == null || item.remindAt < nearest.remindAt)) {
                nearest = item;
            }
        }
        if (nearest == null) {
            binding.wbCallbackBanner.setVisibility(View.GONE);
            return;
        }
        binding.wbCallbackBanner.setVisibility(View.VISIBLE);
        String name = TextUtils.isEmpty(nearest.customerName)
                ? com.huixin.outbound.util.PhoneUtil.mask(nearest.phone) : nearest.customerName;
        String time = TimeUtil.formatRelative(nearest.remindAt);
        binding.wbCallbackTitle.setText(reminders.size() > 1
                ? "预约回拨 · " + name + "（" + time + "）等 " + reminders.size() + " 位"
                : "预约回拨 · " + name + "（" + time + "）");
        binding.wbCallbackCount.setVisibility(View.VISIBLE);
        binding.wbCallbackCount.setText(String.valueOf(reminders.size()));
    }

    // ---------------- 时段趋势 ----------------

    private void setupTrendChart() {
        BarChart chart = binding.wbTrendChart;
        Context context = requireContext();
        chart.getDescription().setEnabled(false);
        chart.setDrawGridBackground(false);
        chart.setDrawBarShadow(false);
        chart.setDrawValueAboveBar(false);
        chart.setScaleEnabled(false);
        chart.setPinchZoom(false);
        chart.setDoubleTapToZoomEnabled(false);
        chart.setHighlightPerTapEnabled(false);
        chart.setNoDataText("今日暂无外呼数据");
        chart.setNoDataTextColor(context.getColor(R.color.ink_muted));
        chart.setExtraBottomOffset(4f);

        XAxis xAxis = chart.getXAxis();
        xAxis.setPosition(XAxis.XAxisPosition.BOTTOM);
        xAxis.setDrawGridLines(false);
        xAxis.setGranularity(1f);
        xAxis.setCenterAxisLabels(true);
        xAxis.setTextSize(CHART_TEXT_SIZE);
        xAxis.setTextColor(context.getColor(R.color.ink_secondary));
        xAxis.setAxisLineColor(context.getColor(R.color.divider_soft));

        YAxis left = chart.getAxisLeft();
        left.setAxisMinimum(0f);
        left.setDrawAxisLine(false);
        left.setGridColor(context.getColor(R.color.divider_soft));
        left.setTextSize(CHART_TEXT_SIZE);
        left.setTextColor(context.getColor(R.color.ink_muted));
        left.setGranularity(1f);
        chart.getAxisRight().setEnabled(false);

        Legend legend = chart.getLegend();
        legend.setEnabled(true);
        legend.setOrientation(Legend.LegendOrientation.HORIZONTAL);
        legend.setHorizontalAlignment(Legend.LegendHorizontalAlignment.RIGHT);
        legend.setVerticalAlignment(Legend.LegendVerticalAlignment.TOP);
        legend.setDrawInside(false);
        legend.setFormSize(8f);
        legend.setTextSize(CHART_TEXT_SIZE);
        legend.setTextColor(context.getColor(R.color.ink_secondary));
    }

    private void loadTrend() {
        Context context = getContext();
        if (context == null || binding == null || trendLoading) {
            return;
        }
        trendLoading = true;
        CallStatsQuery.hourlyTrend(context, TimeUtil.startOfToday(), TimeUtil.endOfToday(),
                new RepositoryCallback<List<CallStatsQuery.HourBucket>>() {
                    @Override
                    public void onSuccess(List<CallStatsQuery.HourBucket> result) {
                        trendLoading = false;
                        if (binding == null) {
                            return;
                        }
                        bindTrend(result);
                    }

                    @Override
                    public void onError(Throwable error) {
                        trendLoading = false;
                        Logger.w(TAG, "读取时段趋势失败", error);
                    }
                });
    }

    private void bindTrend(List<CallStatsQuery.HourBucket> buckets) {
        List<CallStatsQuery.HourBucket> data = buckets == null ? new ArrayList<>() : buckets;
        if (!data.isEmpty()) {
            int firstHour = data.get(0).hour;
            int lastHour = data.get(data.size() - 1).hour;
            binding.wbTrendWindow.setText(String.format(java.util.Locale.CHINA,
                    "%02d:00 - %02d:00", firstHour, lastHour));
        }
        List<BarEntry> totalEntries = new ArrayList<>();
        List<BarEntry> connectedEntries = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        int sum = 0;
        for (int index = 0; index < data.size(); index++) {
            CallStatsQuery.HourBucket bucket = data.get(index);
            totalEntries.add(new BarEntry(index, bucket.total));
            connectedEntries.add(new BarEntry(index, bucket.connected));
            labels.add(bucket.label());
            sum += bucket.total;
        }
        setVisible(binding.wbTrendEmpty, sum == 0);
        if (totalEntries.isEmpty()) {
            binding.wbTrendChart.clear();
            binding.wbTrendChart.invalidate();
            return;
        }

        Context context = requireContext();
        BarDataSet totalSet = new BarDataSet(totalEntries, "外呼量");
        totalSet.setColor(context.getColor(R.color.brand_tint_pressed));
        totalSet.setDrawValues(false);
        BarDataSet connectedSet = new BarDataSet(connectedEntries, "接通量");
        connectedSet.setColor(context.getColor(R.color.brand_primary));
        connectedSet.setDrawValues(false);

        BarData barData = new BarData(totalSet, connectedSet);
        barData.setBarWidth(CHART_BAR_WIDTH);
        binding.wbTrendChart.getXAxis().setValueFormatter(new IndexAxisValueFormatter(labels));
        binding.wbTrendChart.setData(barData);
        binding.wbTrendChart.groupBars(0f, CHART_GROUP_SPACE, CHART_BAR_SPACE);
        binding.wbTrendChart.invalidate();
    }

    // ---------------- 交互 ----------------

    private void switchTab(int tab) {
        if (currentTab == tab) {
            return;
        }
        currentTab = tab;
        applyTabState();
    }

    private void applyTabState() {
        if (binding == null) {
            return;
        }
        setVisible(binding.wbRecentList, currentTab == TAB_RECENT);
        setVisible(binding.wbTodoList, currentTab == TAB_TODO);
        setVisible(binding.wbTrendCard, currentTab == TAB_TREND);
        applyTabStyle(binding.wbTabRecentLabel, binding.wbTabRecentLine, currentTab == TAB_RECENT);
        applyTabStyle(binding.wbTabTodoLabel, binding.wbTabTodoLine, currentTab == TAB_TODO);
        applyTabStyle(binding.wbTabTrendLabel, binding.wbTabTrendLine, currentTab == TAB_TREND);
        binding.wbMore.setVisibility(View.VISIBLE);
        if (currentTab == TAB_TREND) {
            loadTrend();
        }
        refreshEmptyState();
    }

    private void refreshEmptyState() {
        if (binding == null) {
            return;
        }
        boolean recentEmpty = recentAdapter == null || recentAdapter.getItemCount() == 0;
        boolean todoEmpty = todoAdapter == null || todoAdapter.getItemCount() == 0;
        boolean empty = currentTab == TAB_RECENT ? recentEmpty
                : (currentTab == TAB_TODO && todoEmpty);
        setVisible(binding.wbEmpty, empty);
        if (currentTab == TAB_RECENT) {
            binding.wbEmpty.bind(R.drawable.ic_phone, "暂无通话录音记录",
                    "发起第一通拨打后，这里会显示录音与意向分析");
        } else {
            binding.wbEmpty.bind(R.drawable.ic_clipboard_list, "暂无进行中的外呼任务",
                    "在任务页新建外呼任务后会自动开始拨打");
        }
    }

    private void applyTabStyle(TextView label, View indicator, boolean active) {
        label.setTextColor(requireContext().getColor(active
                ? R.color.ink_primary : R.color.ink_secondary));
        label.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        indicator.setVisibility(active ? View.VISIBLE : View.INVISIBLE);
    }

    /** 打开预约回拨与待跟进弹窗（支持通知直达触发）。 */
    public void openCallbackReminders() {
        Context context = getContext();
        if (context == null) {
            return;
        }
        CallbackRemindersDialog.show(context, reminder -> dialReminder(context, reminder));
    }

    private void dialReminder(Context context, CallbackReminderEntity reminder) {
        if (reminder == null) {
            return;
        }
        OutboundDialHelper.dial(context, reminder.customerId, reminder.customerName, reminder.phone,
                (success, message) -> {
                    if (!success) {
                        MainNavigator navigator = nav();
                        if (navigator != null) {
                            navigator.showToast(message);
                        } else {
                            toast(message);
                        }
                        return;
                    }
                    CallbackRepository.get(context).markDone(reminder.id, new RepositoryCallback<Boolean>() {
                        @Override
                        public void onSuccess(Boolean result) {
                            MainNavigator navigator = nav();
                            if (navigator != null) {
                                navigator.showToast("已发起回拨：" + reminder.customerName);
                                navigator.selectTab(MainNavigator.TAB_DIALER);
                            }
                        }

                        @Override
                        public void onError(Throwable error) {
                            toastError(error);
                        }
                    });
                });
    }
}
