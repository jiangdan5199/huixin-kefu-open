package com.huixin.outbound.ui.workbench;

import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.databinding.WbFragmentCallRecordsBinding;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.common.PageSliceHelper;
import com.huixin.outbound.ui.main.MainNavigator;
import com.huixin.outbound.util.FormatUtil;
import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 通话记录全量页面：汇总指标 + 检索与状态/意向筛选 + 智能分页（每页 10 条）。
 */
public class CallRecordsFragment extends BaseFragment {

    private static final String TAG = "CallRecords";
    private static final int PAGE_SIZE = 10;
    private static final int FILTER_ALL = 0;
    private static final int FILTER_CONNECTED = 1;
    private static final int FILTER_MISSED = 2;
    private static final int FILTER_HIGH = 3;

    private WbFragmentCallRecordsBinding binding;
    private RecentCallAdapter adapter;
    private final List<CallRecordEntity> allRecords = new ArrayList<>();
    private String keyword = "";
    private int currentFilter = FILTER_ALL;
    private int currentPage = 1;
    private int briefsToken;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = WbFragmentCallRecordsBinding.inflate(inflater, container, false);
        com.huixin.outbound.ui.common.WindowInsetsHelper.applyBottomInset(binding.getRoot());
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Context context = requireContext();

        adapter = new RecentCallAdapter(record -> {
            MainNavigator navigator = nav();
            if (navigator != null) {
                navigator.openCallDetail(record.id);
            }
        });
        binding.crList.setLayoutManager(new LinearLayoutManager(context));
        binding.crList.setAdapter(adapter);
        binding.crPager.setOnPageChangeListener(newPage -> {
            currentPage = newPage;
            renderPage();
        });
        binding.crSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                keyword = s == null ? "" : s.toString().trim();
                currentPage = 1;
                renderPage();
            }
        });

        buildFilterTabs();
        CallRepository.get(context).observeAllRecords().observe(getViewLifecycleOwner(), records -> {
            allRecords.clear();
            if (records != null) {
                allRecords.addAll(records);
            }
            updateSummary();
            buildFilterTabs();
            renderPage();
        });
    }

    @Override
    public void onDestroyView() {
        binding = null;
        adapter = null;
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
        return "通话记录";
    }

    @Override
    public String pageSubtitle() {
        return "共 " + allRecords.size() + " 条";
    }

    private void updateSummary() {
        if (binding == null) {
            return;
        }
        int total = allRecords.size();
        int connected = 0;
        int highIntent = 0;
        for (CallRecordEntity record : allRecords) {
            if (record == null) {
                continue;
            }
            if (record.connectedCount > 0) {
                connected++;
            }
            String grade = IntentGradeChip.normalize(record.latestIntent);
            if (IntentGradeChip.GRADE_A.equals(grade) || IntentGradeChip.GRADE_B.equals(grade)) {
                highIntent++;
            }
        }
        binding.crTotalCount.setText(String.valueOf(total));
        binding.crConnectedCount.setText(String.valueOf(connected));
        binding.crHighIntentCount.setText(String.valueOf(highIntent));
        binding.crConnectRate.setText(FormatUtil.percent(connected, total));
    }

    private void buildFilterTabs() {
        if (binding == null) {
            return;
        }
        Context context = requireContext();
        int connected = 0;
        int missed = 0;
        int high = 0;
        for (CallRecordEntity record : allRecords) {
            if (record == null) {
                continue;
            }
            if (record.connectedCount > 0) {
                connected++;
            } else {
                missed++;
            }
            String grade = IntentGradeChip.normalize(record.latestIntent);
            if (IntentGradeChip.GRADE_A.equals(grade) || IntentGradeChip.GRADE_B.equals(grade)) {
                high++;
            }
        }
        binding.crFilterChips.removeAllViews();
        TabUnderlineHelper.addTab(context, binding.crFilterChips,
                "全部 " + allRecords.size(), currentFilter == FILTER_ALL, v -> selectFilter(FILTER_ALL));
        TabUnderlineHelper.addTab(context, binding.crFilterChips,
                "已接通 " + connected, currentFilter == FILTER_CONNECTED, v -> selectFilter(FILTER_CONNECTED));
        TabUnderlineHelper.addTab(context, binding.crFilterChips,
                "未接通 " + missed, currentFilter == FILTER_MISSED, v -> selectFilter(FILTER_MISSED));
        TabUnderlineHelper.addTab(context, binding.crFilterChips,
                "A/B高意向 " + high, currentFilter == FILTER_HIGH, v -> selectFilter(FILTER_HIGH));
    }

    private void selectFilter(int filter) {
        if (currentFilter == filter) {
            return;
        }
        currentFilter = filter;
        currentPage = 1;
        buildFilterTabs();
        renderPage();
    }

    private void renderPage() {
        if (binding == null || adapter == null) {
            return;
        }
        List<CallRecordEntity> filtered = new ArrayList<>();
        String query = keyword.toLowerCase(Locale.CHINA);
        for (CallRecordEntity record : allRecords) {
            if (record == null || !matchesFilter(record) || !matchesKeyword(record, query)) {
                continue;
            }
            filtered.add(record);
        }
        int total = filtered.size();
        currentPage = PageSliceHelper.clampPage(currentPage, total, PAGE_SIZE);
        List<CallRecordEntity> pageItems = PageSliceHelper.slice(filtered, currentPage, PAGE_SIZE);
        adapter.submit(pageItems);
        loadBriefs(pageItems);

        boolean empty = pageItems.isEmpty();
        setVisible(binding.crList, !empty);
        setVisible(binding.crEmpty, empty);
        setVisible(binding.crPager, !empty);
        if (empty) {
            boolean filtering = currentFilter != FILTER_ALL || !query.isEmpty();
            binding.crEmpty.bind(R.drawable.ic_phone,
                    filtering ? "暂无匹配的通话记录" : "暂无通话记录",
                    filtering ? "调整关键词或筛选条件重试" : "完成第一通 AI 外呼后，记录与录音会展示在此");
        } else {
            binding.crPager.bind(currentPage, total, PAGE_SIZE);
        }
    }

    private boolean matchesFilter(CallRecordEntity record) {
        if (currentFilter == FILTER_CONNECTED) {
            return record.connectedCount > 0;
        }
        if (currentFilter == FILTER_MISSED) {
            return record.connectedCount == 0;
        }
        if (currentFilter == FILTER_HIGH) {
            String grade = IntentGradeChip.normalize(record.latestIntent);
            return IntentGradeChip.GRADE_A.equals(grade) || IntentGradeChip.GRADE_B.equals(grade);
        }
        return true;
    }

    private static boolean matchesKeyword(CallRecordEntity record, String query) {
        if (query.isEmpty()) {
            return true;
        }
        return containsIgnoreCase(record.customerName, query)
                || containsIgnoreCase(record.phone, query)
                || containsIgnoreCase(record.intentEvolution, query);
    }

    private static boolean containsIgnoreCase(String value, String query) {
        return value != null && value.toLowerCase(Locale.CHINA).contains(query);
    }

    private void loadBriefs(List<CallRecordEntity> records) {
        if (records.isEmpty()) {
            adapter.submitBriefs(null);
            return;
        }
        Context context = getContext();
        if (context == null) {
            return;
        }
        List<Long> ids = new ArrayList<>();
        for (CallRecordEntity record : records) {
            ids.add(record.id);
        }
        final int token = ++briefsToken;
        CallStatsQuery.recordBriefs(context, ids, new RepositoryCallback<Map<Long, CallStatsQuery.RecordBrief>>() {
            @Override
            public void onSuccess(Map<Long, CallStatsQuery.RecordBrief> result) {
                if (binding == null || adapter == null || token != briefsToken) {
                    return;
                }
                adapter.submitBriefs(result);
            }

            @Override
            public void onError(Throwable error) {
                Logger.w(TAG, "读取通话记录摘要失败", error);
            }
        });
    }
}
