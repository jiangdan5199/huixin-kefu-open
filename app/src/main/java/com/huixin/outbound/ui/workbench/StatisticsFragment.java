package com.huixin.outbound.ui.workbench;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.github.mikephil.charting.charts.BarChart;
import com.github.mikephil.charting.components.Legend;
import com.github.mikephil.charting.components.XAxis;
import com.github.mikephil.charting.components.YAxis;
import com.github.mikephil.charting.data.BarData;
import com.github.mikephil.charting.data.BarDataSet;
import com.github.mikephil.charting.data.BarEntry;
import com.github.mikephil.charting.formatter.IndexAxisValueFormatter;
import com.huixin.outbound.R;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.databinding.WbFragmentStatisticsBinding;
import com.huixin.outbound.databinding.WbItemGradeRowBinding;
import com.huixin.outbound.databinding.WbItemStatAgentBinding;
import com.huixin.outbound.databinding.WbItemStatHourBinding;
import com.huixin.outbound.ui.agents.AgentAvatarLoader;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.common.PageSliceHelper;
import com.huixin.outbound.ui.main.MainNavigator;
import com.huixin.outbound.util.FormatUtil;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 外呼统计页面：时间窗口切换、核心外呼指标、时段趋势图、分时段分页明细、A/B/C/D 意向分布与智能体排行。
 */
public class StatisticsFragment extends BaseFragment {

    private static final int RANGE_TODAY = 0;
    private static final int RANGE_WEEK = 1;
    private static final int RANGE_ALL = 2;
    private static final int HOUR_PAGE_SIZE = 6;
    private static final int AGENT_PAGE_SIZE = 5;
    private static final long DAY_MILLIS = 86_400_000L;
    private static final float CHART_TEXT_SIZE = 11f;
    private static final float CHART_BAR_WIDTH = 0.3f;
    private static final float CHART_GROUP_SPACE = 0.12f;
    private static final float CHART_BAR_SPACE = 0.02f;

    private WbFragmentStatisticsBinding binding;
    private HourAdapter hourAdapter;
    private AgentAdapter agentAdapter;
    private CallStatsQuery.StatisticsSnapshot latestSnapshot;
    private final List<CallStatsQuery.HourBucket> nonEmptyHours = new ArrayList<>();
    private int currentRange = RANGE_TODAY;
    private int hourPage = 1;
    private int agentPage = 1;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = WbFragmentStatisticsBinding.inflate(inflater, container, false);
        com.huixin.outbound.ui.common.WindowInsetsHelper.applyScrollBottomInset(binding.getRoot());
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Context context = requireContext();

        hourAdapter = new HourAdapter();
        agentAdapter = new AgentAdapter();
        binding.statHourList.setLayoutManager(new LinearLayoutManager(context));
        binding.statHourList.setAdapter(hourAdapter);
        binding.statAgentList.setLayoutManager(new LinearLayoutManager(context));
        binding.statAgentList.setAdapter(agentAdapter);

        binding.statHourPager.setOnPageChangeListener(newPage -> {
            hourPage = newPage;
            bindHourPage();
        });
        binding.statAgentPager.setOnPageChangeListener(newPage -> {
            agentPage = newPage;
            bindAgentPage();
        });
        View.OnClickListener openIntent = v -> {
            MainNavigator navigator = nav();
            if (navigator != null) {
                navigator.openIntentOverview();
            }
        };
        binding.statToIntentOverview.setOnClickListener(openIntent);
        binding.statHighIntentBlock.setOnClickListener(openIntent);

        setupBarChart();
        buildRangeTabs();
        loadStats();
        com.huixin.outbound.data.repository.CallRepository.get(context)
                .observeAllRecords().observe(getViewLifecycleOwner(), records -> loadStats());
    }

    @Override
    public void onDestroyView() {
        binding = null;
        hourAdapter = null;
        agentAdapter = null;
        super.onDestroyView();
    }

    @Override
    public boolean showsBottomNav() {
        return false;
    }

    @Override
    public boolean showsHeaderActions() {
        return false;
    }

    @Override
    public String pageTitle() {
        return "外呼统计";
    }

    @Override
    public void onPageShown() {
        loadStats();
    }

    // ---------------- 时间窗口与数据加载 ----------------

    private void buildRangeTabs() {
        if (binding == null) {
            return;
        }
        Context context = requireContext();
        binding.statRangeTabs.removeAllViews();
        TabUnderlineHelper.addTab(context, binding.statRangeTabs, "今日",
                currentRange == RANGE_TODAY, v -> selectRange(RANGE_TODAY));
        TabUnderlineHelper.addTab(context, binding.statRangeTabs, "近 7 天",
                currentRange == RANGE_WEEK, v -> selectRange(RANGE_WEEK));
        TabUnderlineHelper.addTab(context, binding.statRangeTabs, "累计全部",
                currentRange == RANGE_ALL, v -> selectRange(RANGE_ALL));
    }

    private void selectRange(int range) {
        if (currentRange == range) {
            return;
        }
        currentRange = range;
        hourPage = 1;
        agentPage = 1;
        buildRangeTabs();
        loadStats();
    }

    private void loadStats() {
        Context context = getContext();
        if (context == null || binding == null) {
            return;
        }
        long startMs;
        long endMs = TimeUtil.endOfToday();
        if (currentRange == RANGE_WEEK) {
            startMs = TimeUtil.startOfToday() - 6L * DAY_MILLIS;
        } else if (currentRange == RANGE_ALL) {
            startMs = 0L;
            endMs = Long.MAX_VALUE;
        } else {
            startMs = TimeUtil.startOfToday();
        }
        CallStatsQuery.loadStatistics(context, startMs, endMs,
                new RepositoryCallback<CallStatsQuery.StatisticsSnapshot>() {
                    @Override
                    public void onSuccess(CallStatsQuery.StatisticsSnapshot result) {
                        if (binding == null || result == null) {
                            return;
                        }
                        latestSnapshot = result;
                        bindSnapshot(result);
                    }

                    @Override
                    public void onError(Throwable error) {
                        toastError(error);
                    }
                });
    }

    private void bindSnapshot(CallStatsQuery.StatisticsSnapshot snapshot) {
        binding.statTotalCalls.setText(String.valueOf(snapshot.totalCalls));
        binding.statConnectedSub.setText("接通 " + snapshot.connectedCalls + " 通");
        binding.statConnectRate.setText(FormatUtil.percent(snapshot.connectedCalls, snapshot.totalCalls));
        binding.statHighIntent.setText(String.valueOf(snapshot.highIntentCalls));
        binding.statHighRateSub.setText("占比 " + FormatUtil.percent(snapshot.highIntentCalls, snapshot.connectedCalls));
        binding.statAvgDuration.setText(TimeUtil.formatDuration(snapshot.avgDurationSec));
        binding.statTotalDurationSub.setText("总 " + TimeUtil.formatDuration(snapshot.totalDurationSec));
        binding.statEffectiveRate.setText(FormatUtil.percent(snapshot.effectiveCommCalls, snapshot.connectedCalls));
        binding.statEffectiveSub.setText("有效 " + snapshot.effectiveCommCalls + " 通");
        binding.statSilenceRecovery.setText(snapshot.totalSilenceProbes <= 0
                ? "—" : FormatUtil.percent(snapshot.totalSilenceRecoveries, snapshot.totalSilenceProbes));
        binding.statSilenceRecoverySub.setText("恢复 " + snapshot.totalSilenceRecoveries
                + "/" + snapshot.totalSilenceProbes + " 次");
        float avgBargeIn = snapshot.connectedCalls <= 0
                ? 0f : snapshot.totalBargeIns / (float) snapshot.connectedCalls;
        binding.statAvgBargeIn.setText(String.format(java.util.Locale.CHINA, "%.1f次", avgBargeIn));
        binding.statTotalBargeInSub.setText("总计 " + snapshot.totalBargeIns + " 次");
        binding.statAvgCost.setText(com.huixin.outbound.service.call.CallCostEstimator.formatYuan(
                snapshot.avgCostMilliYuan));
        binding.statTotalCostSub.setText("总估算 " + com.huixin.outbound.service.call.CallCostEstimator.formatYuan(
                snapshot.totalEstimatedCostMilliYuan));

        CallStatsQuery.HourBucket peak = CallStatsQuery.findPeakHour(snapshot.hourBuckets);
        if (peak == null) {
            binding.statPeakSub.setText("暂无高峰");
            binding.statPeakChip.setText("暂无峰值");
        } else {
            binding.statPeakSub.setText("峰值 " + peak.hour + "时");
            binding.statPeakChip.setText("高峰 " + peak.hour + ":00 · " + peak.total + " 通");
        }

        bindChart(snapshot.hourBuckets);
        nonEmptyHours.clear();
        for (CallStatsQuery.HourBucket bucket : snapshot.hourBuckets) {
            if (bucket != null && bucket.total > 0) {
                nonEmptyHours.add(bucket);
            }
        }
        bindHourPage();
        bindGradeDistribution(snapshot.gradeCounts);
        bindAgentPage();
    }

    // ---------------- 时段柱状图与分页明细 ----------------

    private void setupBarChart() {
        BarChart chart = binding.statBarChart;
        Context context = requireContext();
        chart.getDescription().setEnabled(false);
        chart.setDrawGridBackground(false);
        chart.setDrawBarShadow(false);
        chart.setDrawValueAboveBar(false);
        chart.setScaleEnabled(false);
        chart.setPinchZoom(false);
        chart.setDoubleTapToZoomEnabled(false);
        chart.setHighlightPerTapEnabled(false);
        chart.setNoDataText("该时段暂无外呼记录");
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

    private void bindChart(List<CallStatsQuery.HourBucket> buckets) {
        List<BarEntry> totalEntries = new ArrayList<>();
        List<BarEntry> connectedEntries = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        int sum = 0;
        for (int index = 0; index < buckets.size(); index++) {
            CallStatsQuery.HourBucket bucket = buckets.get(index);
            totalEntries.add(new BarEntry(index, bucket.total));
            connectedEntries.add(new BarEntry(index, bucket.connected));
            labels.add(bucket.label());
            sum += bucket.total;
        }
        if (sum == 0 || totalEntries.isEmpty()) {
            binding.statBarChart.clear();
            binding.statBarChart.invalidate();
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
        binding.statBarChart.getXAxis().setValueFormatter(new IndexAxisValueFormatter(labels));
        binding.statBarChart.setData(barData);
        binding.statBarChart.groupBars(0f, CHART_GROUP_SPACE, CHART_BAR_SPACE);
        binding.statBarChart.invalidate();
    }

    private void bindHourPage() {
        if (binding == null || hourAdapter == null) {
            return;
        }
        int total = nonEmptyHours.size();
        hourPage = PageSliceHelper.clampPage(hourPage, total, HOUR_PAGE_SIZE);
        hourAdapter.submit(PageSliceHelper.slice(nonEmptyHours, hourPage, HOUR_PAGE_SIZE));
        boolean empty = total == 0;
        setVisible(binding.statHourList, !empty);
        setVisible(binding.statHourEmpty, empty);
        setVisible(binding.statHourPager, !empty);
        if (empty) {
            binding.statHourEmpty.bind(R.drawable.ic_bar_chart_3, "暂无分时段明细",
                    "切换到近 7 天或累计全部查看历史波峰走势");
        } else {
            binding.statHourPager.bind(hourPage, total, HOUR_PAGE_SIZE);
        }
    }

    // ---------------- A/B/C/D 意向分布与智能体排行 ----------------

    private void bindGradeDistribution(Map<String, Integer> counts) {
        binding.statGradeRows.removeAllViews();
        int total = 0;
        for (String grade : IntentGradeChip.GRADES) {
            Integer value = counts.get(grade);
            if (value != null) {
                total += value;
            }
        }
        float density = getResources().getDisplayMetrics().density;
        for (String grade : IntentGradeChip.GRADES) {
            Integer raw = counts.get(grade);
            int count = raw == null ? 0 : raw;
            int percent = total <= 0 ? 0 : Math.round(count * 100f / total);
            WbItemGradeRowBinding row = WbItemGradeRowBinding.inflate(
                    getLayoutInflater(), binding.statGradeRows, false);
            IntentGradeChip.apply(row.gradeRowBadge, grade);
            row.gradeRowDesc.setText(IntentGradeChip.description(grade));
            row.gradeRowCount.setText(count + " 通 · " + FormatUtil.percent(count, total));
            GradientDrawable fill = new GradientDrawable();
            fill.setCornerRadius(3f * density);
            fill.setColor(IntentGradeChip.chartColor(requireContext(), grade));
            row.gradeRowFill.setBackground(fill);
            ProgressFill.apply(row.gradeRowFill, row.gradeRowRest, percent);
            row.gradeRowCard.setOnClickListener(v -> {
                MainNavigator navigator = nav();
                if (navigator != null) {
                    navigator.openIntentOverview();
                }
            });
            binding.statGradeRows.addView(row.getRoot());
        }
    }

    private void bindAgentPage() {
        if (binding == null || agentAdapter == null || latestSnapshot == null) {
            return;
        }
        List<CallStatsQuery.AgentStat> allAgents = latestSnapshot.agentStats;
        int total = allAgents.size();
        agentPage = PageSliceHelper.clampPage(agentPage, total, AGENT_PAGE_SIZE);
        agentAdapter.submit(PageSliceHelper.slice(allAgents, agentPage, AGENT_PAGE_SIZE));
        boolean empty = total == 0;
        setVisible(binding.statAgentList, !empty);
        setVisible(binding.statAgentEmpty, empty);
        setVisible(binding.statAgentPager, !empty);
        if (!empty) {
            binding.statAgentPager.bind(agentPage, total, AGENT_PAGE_SIZE);
        }
    }

    // ---------------- 列表适配器 ----------------

    private static final class HourAdapter extends RecyclerView.Adapter<HourAdapter.Holder> {
        private final List<CallStatsQuery.HourBucket> items = new ArrayList<>();

        void submit(List<CallStatsQuery.HourBucket> data) {
            items.clear();
            if (data != null) {
                items.addAll(data);
            }
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(WbItemStatHourBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            CallStatsQuery.HourBucket item = items.get(position);
            int rate = item.connectRate();
            holder.binding.statHourLabel.setText(item.hour + ":00-" + (item.hour + 1) + ":00");
            holder.binding.statHourCounts.setText("外呼 " + item.total + " 通 · 接通 " + item.connected + " 通 · 未接 " + item.missed() + " 通");
            holder.binding.statHourRate.setText("接通 " + rate + "%");
            ProgressFill.apply(holder.binding.statHourFill, holder.binding.statHourRest, rate);
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static final class Holder extends RecyclerView.ViewHolder {
            final WbItemStatHourBinding binding;

            Holder(@NonNull WbItemStatHourBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }

    private static final class AgentAdapter extends RecyclerView.Adapter<AgentAdapter.Holder> {
        private final List<CallStatsQuery.AgentStat> items = new ArrayList<>();

        void submit(List<CallStatsQuery.AgentStat> data) {
            items.clear();
            if (data != null) {
                items.addAll(data);
            }
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(WbItemStatAgentBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            CallStatsQuery.AgentStat item = items.get(position);
            AgentAvatarLoader.load(holder.binding.statAgentAvatar, item.agentAvatar);
            holder.binding.statAgentName.setText(item.agentName);
            holder.binding.statAgentMeta.setText("外呼 " + item.total + " 通 · 接通 " + item.connected
                    + " 通 · 均通 " + TimeUtil.formatDuration(item.avgDurationSec));
            holder.binding.statAgentRate.setText("接通 " + item.connectRate() + "%");
            holder.binding.statAgentHigh.setText("高意向 " + item.highIntent + " 通");
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static final class Holder extends RecyclerView.ViewHolder {
            final WbItemStatAgentBinding binding;

            Holder(@NonNull WbItemStatAgentBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
