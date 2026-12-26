package com.huixin.outbound.ui.workbench;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.github.mikephil.charting.charts.PieChart;
import com.github.mikephil.charting.components.Legend;
import com.github.mikephil.charting.data.PieData;
import com.github.mikephil.charting.data.PieDataSet;
import com.github.mikephil.charting.data.PieEntry;
import com.github.mikephil.charting.formatter.ValueFormatter;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.databinding.WbFragmentIntentOverviewBinding;
import com.huixin.outbound.databinding.WbItemGradeRowBinding;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.common.PageSliceHelper;
import com.huixin.outbound.ui.dialer.OutboundDialHelper;
import com.huixin.outbound.ui.main.MainNavigator;
import com.huixin.outbound.util.FormatUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 客户意向分类：A/B/C/D 分层看板 + 点击按类筛选 + 客户名单/通话录音切换 + 分页。
 */
public class IntentOverviewFragment extends BaseFragment {

    private static final int PAGE_SIZE = 10;
    private static final int FILL_RADIUS_DP = 3;
    private static final int MODE_CUSTOMERS = 0;
    private static final int MODE_RECORDS = 1;

    private WbFragmentIntentOverviewBinding binding;
    private HighIntentCustomerAdapter customerAdapter;
    private HighIntentRecordAdapter recordAdapter;
    private final List<CustomerEntity> allCustomers = new ArrayList<>();
    private final List<CallRecordEntity> allRecords = new ArrayList<>();
    private String selectedGrade = "";
    private int viewMode = MODE_CUSTOMERS;
    private int currentPage = 1;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = WbFragmentIntentOverviewBinding.inflate(inflater, container, false);
        com.huixin.outbound.ui.common.WindowInsetsHelper.applyScrollBottomInset(binding.getRoot());
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Context context = requireContext();

        binding.ioList.setLayoutManager(new LinearLayoutManager(context));
        customerAdapter = new HighIntentCustomerAdapter(this::openCustomerDetail);
        recordAdapter = new HighIntentRecordAdapter(record -> {
            MainNavigator navigator = nav();
            if (navigator != null) {
                navigator.openCallDetail(record.id);
            }
        });
        binding.ioList.setAdapter(customerAdapter);
        binding.ioPager.setOnPageChangeListener(newPage -> {
            currentPage = newPage;
            renderFilteredList();
        });
        binding.ioClearGrade.setOnClickListener(v -> selectGrade(""));
        binding.ioModeCustomers.setOnClickListener(v -> switchMode(MODE_CUSTOMERS));
        binding.ioModeRecords.setOnClickListener(v -> switchMode(MODE_RECORDS));

        setupPieChart();
        loadTodayConnected();
        CustomerRepository.get(context).observeAll().observe(getViewLifecycleOwner(), list -> {
            allCustomers.clear();
            if (list != null) {
                allCustomers.addAll(list);
            }
            refreshAll();
        });
        CallRepository.get(context).observeAllRecords().observe(getViewLifecycleOwner(), records -> {
            allRecords.clear();
            if (records != null) {
                allRecords.addAll(records);
            }
            loadTodayConnected();
            refreshAll();
        });
    }

    @Override
    public void onDestroyView() {
        binding = null;
        customerAdapter = null;
        recordAdapter = null;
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
        return "客户意向分类";
    }

    @Override
    public void onPageShown() {
        loadTodayConnected();
        refreshAll();
    }

    // ---------------- 数据汇总与视图渲染 ----------------

    private void loadTodayConnected() {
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
                binding.ioConnectedToday.setText(String.valueOf(Math.max(0, stats.connectedCalls)));
            }

            @Override
            public void onError(Throwable error) {
                toastError(error);
            }
        });
    }

    private void switchMode(int mode) {
        if (viewMode == mode || binding == null) {
            return;
        }
        viewMode = mode;
        currentPage = 1;
        binding.ioList.setAdapter(mode == MODE_CUSTOMERS ? customerAdapter : recordAdapter);
        refreshAll();
    }

    private void selectGrade(String grade) {
        selectedGrade = grade == null ? "" : grade;
        currentPage = 1;
        refreshAll();
    }

    private void refreshAll() {
        if (binding == null) {
            return;
        }
        Map<String, Integer> customerCounts = countByGradeCustomers();
        binding.ioTotalCustomers.setText(String.valueOf(allCustomers.size()));
        binding.ioGradeACount.setText(String.valueOf(countFor(customerCounts, IntentGradeChip.GRADE_A)));
        binding.ioGradeBCount.setText(String.valueOf(countFor(customerCounts, IntentGradeChip.GRADE_B)));

        applyModeToggleStyle();
        binding.ioDetailTitle.setText(viewMode == MODE_CUSTOMERS ? "分类客户明细" : "分类通话录音");
        setVisible(binding.ioClearGrade, !selectedGrade.isEmpty());

        Map<String, Integer> activeCounts = viewMode == MODE_CUSTOMERS
                ? customerCounts : countByGradeRecords();
        int totalRated = totalInMap(activeCounts);
        bindDistribution(activeCounts, totalRated);
        buildFilterTabs(activeCounts);
        renderFilteredList();
    }

    private void applyModeToggleStyle() {
        Context context = requireContext();
        boolean custMode = viewMode == MODE_CUSTOMERS;
        binding.ioModeCustomers.setBackgroundResource(custMode ? R.drawable.bg_pill_white : 0);
        binding.ioModeCustomers.setTextColor(context.getColor(
                custMode ? R.color.brand_primary : R.color.ink_secondary));
        binding.ioModeRecords.setBackgroundResource(custMode ? 0 : R.drawable.bg_pill_white);
        binding.ioModeRecords.setTextColor(context.getColor(
                custMode ? R.color.ink_secondary : R.color.brand_primary));
    }

    // ---------------- 图表与 A/B/C/D 分层卡片 ----------------

    private void setupPieChart() {
        PieChart chart = binding.ioPieChart;
        chart.getDescription().setEnabled(false);
        chart.setRotationEnabled(false);
        chart.setHighlightPerTapEnabled(false);
        chart.setDrawEntryLabels(false);
        chart.setUsePercentValues(false);
        chart.setHoleRadius(60f);
        chart.setTransparentCircleRadius(64f);
        chart.setDrawCenterText(true);
        chart.setCenterTextColor(requireContext().getColor(R.color.ink_primary));
        chart.setCenterTextSize(12f);
        chart.setCenterText("共 0 位");
        chart.setNoDataText("暂无已评级数据");
        chart.setNoDataTextColor(requireContext().getColor(R.color.ink_muted));

        Legend legend = chart.getLegend();
        legend.setEnabled(true);
        legend.setOrientation(Legend.LegendOrientation.HORIZONTAL);
        legend.setHorizontalAlignment(Legend.LegendHorizontalAlignment.CENTER);
        legend.setVerticalAlignment(Legend.LegendVerticalAlignment.BOTTOM);
        legend.setWordWrapEnabled(true);
        legend.setTextSize(11f);
        legend.setTextColor(requireContext().getColor(R.color.ink_secondary));
        legend.setFormSize(9f);
    }

    private void bindDistribution(Map<String, Integer> counts, int total) {
        List<PieEntry> entries = new ArrayList<>();
        List<Integer> colors = new ArrayList<>();
        binding.ioGradeRows.removeAllViews();
        String unit = viewMode == MODE_CUSTOMERS ? "位" : "通";

        for (String grade : IntentGradeChip.GRADES) {
            int count = countFor(counts, grade);
            if (count > 0) {
                entries.add(new PieEntry(count, IntentGradeChip.shortLabel(grade)));
                colors.add(IntentGradeChip.chartColor(requireContext(), grade));
            }
            int percent = total <= 0 ? 0 : Math.round(count * 100f / total);
            WbItemGradeRowBinding row = WbItemGradeRowBinding.inflate(
                    getLayoutInflater(), binding.ioGradeRows, false);
            IntentGradeChip.apply(row.gradeRowBadge, grade);
            row.gradeRowDesc.setText(IntentGradeChip.description(grade));
            row.gradeRowCount.setText(count + " " + unit + " · " + FormatUtil.percent(count, total));
            row.gradeRowFill.setBackground(fillDrawable(grade));
            ProgressFill.apply(row.gradeRowFill, row.gradeRowRest, percent);
            row.gradeRowCard.setBackgroundResource(grade.equals(selectedGrade)
                    ? R.drawable.bg_grade_card_selected : R.drawable.bg_input);
            row.gradeRowCard.setOnClickListener(v ->
                    selectGrade(grade.equals(selectedGrade) ? "" : grade));
            binding.ioGradeRows.addView(row.getRoot());
        }

        binding.ioPieChart.setCenterText("已评级 " + total + " " + unit);
        if (entries.isEmpty()) {
            binding.ioPieChart.clear();
            binding.ioPieChart.invalidate();
            return;
        }
        PieDataSet dataSet = new PieDataSet(entries, "");
        dataSet.setColors(colors);
        dataSet.setSliceSpace(2f);
        dataSet.setValueTextColor(Color.WHITE);
        dataSet.setValueTextSize(11f);
        dataSet.setDrawValues(true);
        dataSet.setValueFormatter(new ValueFormatter() {
            @Override
            public String getFormattedValue(float value) {
                return String.valueOf(Math.round(value));
            }
        });
        binding.ioPieChart.setData(new PieData(dataSet));
        binding.ioPieChart.invalidate();
    }

    private GradientDrawable fillDrawable(String grade) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setCornerRadius(FILL_RADIUS_DP * getResources().getDisplayMetrics().density);
        drawable.setColor(IntentGradeChip.chartColor(requireContext(), grade));
        return drawable;
    }

    // ---------------- 筛选条与分页明细 ----------------

    private void buildFilterTabs(Map<String, Integer> counts) {
        binding.ioFilterChips.removeAllViews();
        Context context = requireContext();
        int allTotal = viewMode == MODE_CUSTOMERS ? allCustomers.size() : allRecords.size();
        TabUnderlineHelper.addTab(context, binding.ioFilterChips,
                "全部 " + allTotal, "".equals(selectedGrade), v -> selectGrade(""));
        for (String grade : IntentGradeChip.GRADES) {
            TabUnderlineHelper.addTab(context, binding.ioFilterChips,
                    grade + "类 " + countFor(counts, grade),
                    grade.equals(selectedGrade), v -> selectGrade(grade));
        }
    }

    private void renderFilteredList() {
        if (binding == null) {
            return;
        }
        if (viewMode == MODE_CUSTOMERS) {
            List<CustomerEntity> filtered = new ArrayList<>();
            for (CustomerEntity customer : allCustomers) {
                if (customer == null) {
                    continue;
                }
                String normalized = IntentGradeChip.normalize(customer.intentGrade);
                if (selectedGrade.isEmpty() || selectedGrade.equals(normalized)) {
                    filtered.add(customer);
                }
            }
            Collections.sort(filtered, (left, right) -> {
                int rankCompare = Integer.compare(
                        gradeRank(IntentGradeChip.normalize(left.intentGrade)),
                        gradeRank(IntentGradeChip.normalize(right.intentGrade)));
                if (rankCompare != 0) {
                    return rankCompare;
                }
                return Long.compare(right.lastCallAt, left.lastCallAt);
            });
            bindPagedResult(filtered.size(),
                    PageSliceHelper.slice(filtered, currentPage, PAGE_SIZE), null);
            return;
        }

        List<CallRecordEntity> filtered = new ArrayList<>();
        for (CallRecordEntity record : allRecords) {
            if (record == null) {
                continue;
            }
            String normalized = IntentGradeChip.normalize(record.latestIntent);
            if (selectedGrade.isEmpty() || selectedGrade.equals(normalized)) {
                filtered.add(record);
            }
        }
        bindPagedResult(filtered.size(), null,
                PageSliceHelper.slice(filtered, currentPage, PAGE_SIZE));
    }

    private void bindPagedResult(int total, @Nullable List<CustomerEntity> customerPage,
                                 @Nullable List<CallRecordEntity> recordPage) {
        currentPage = PageSliceHelper.clampPage(currentPage, total, PAGE_SIZE);
        if (customerPage != null && customerAdapter != null) {
            customerAdapter.submit(customerPage);
        }
        if (recordPage != null && recordAdapter != null) {
            recordAdapter.submit(recordPage);
        }
        boolean empty = total == 0;
        setVisible(binding.ioList, !empty);
        setVisible(binding.ioEmpty, empty);
        setVisible(binding.ioPager, !empty);
        if (empty) {
            String title = viewMode == MODE_CUSTOMERS ? "该分类下暂无客户" : "该分类下暂无通话录音";
            String desc = selectedGrade.isEmpty()
                    ? "完成外呼并完成意向评估后，记录会按 A/B/C/D 分类汇总于此"
                    : "切换上方 A/B/C/D 分类查看其他意向层级";
            binding.ioEmpty.bind(R.drawable.ic_users, title, desc);
        } else {
            binding.ioPager.bind(currentPage, total, PAGE_SIZE);
        }
    }

    private Map<String, Integer> countByGradeCustomers() {
        Map<String, Integer> counts = new HashMap<>();
        for (CustomerEntity customer : allCustomers) {
            if (customer == null) {
                continue;
            }
            String grade = IntentGradeChip.normalize(customer.intentGrade);
            if (!grade.isEmpty()) {
                counts.put(grade, countFor(counts, grade) + 1);
            }
        }
        return counts;
    }

    private Map<String, Integer> countByGradeRecords() {
        Map<String, Integer> counts = new HashMap<>();
        for (CallRecordEntity record : allRecords) {
            if (record == null) {
                continue;
            }
            String grade = IntentGradeChip.normalize(record.latestIntent);
            if (!grade.isEmpty()) {
                counts.put(grade, countFor(counts, grade) + 1);
            }
        }
        return counts;
    }

    private static int countFor(Map<String, Integer> map, String grade) {
        Integer value = map.get(grade);
        return value == null ? 0 : value;
    }

    private static int totalInMap(Map<String, Integer> map) {
        int total = 0;
        for (String grade : IntentGradeChip.GRADES) {
            total += countFor(map, grade);
        }
        return total;
    }

    private static int gradeRank(String grade) {
        switch (grade) {
            case IntentGradeChip.GRADE_A:
                return 0;
            case IntentGradeChip.GRADE_B:
                return 1;
            case IntentGradeChip.GRADE_C:
                return 2;
            case IntentGradeChip.GRADE_D:
                return 3;
            default:
                return 4;
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void openCustomerDetail(CustomerEntity customer) {
        Context context = getContext();
        if (context == null) {
            return;
        }
        CustomerDetailSheet.show(context, customer, this::dialCustomer);
    }

    private void dialCustomer(CustomerEntity customer) {
        Context context = getContext();
        if (context == null || customer == null) {
            return;
        }
        OutboundDialHelper.dial(context, customer.id, customer.name, customer.phone,
                (success, message) -> {
                    MainNavigator navigator = nav();
                    if (!success) {
                        if (navigator != null) {
                            navigator.showToast(message);
                        } else {
                            toast(message);
                        }
                        return;
                    }
                    if (navigator != null) {
                        navigator.showToast("已发起拨打：" + customer.name);
                        navigator.selectTab(MainNavigator.TAB_DIALER);
                    }
                });
    }
}
