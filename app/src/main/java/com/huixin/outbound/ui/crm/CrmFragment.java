package com.huixin.outbound.ui.crm;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.data.repository.TaskRepository;
import com.huixin.outbound.databinding.CrmFragmentBinding;
import com.huixin.outbound.ui.common.ActionSheetPickerDialog;
import com.huixin.outbound.ui.dialer.OutboundDialHelper;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.common.ConfirmDialog;
import com.huixin.outbound.ui.common.MoreActionSheetDialog;
import com.huixin.outbound.ui.main.MainNavigator;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 客户管理（底部第 5 个 Tab）：搜索 + 意向/跟进筛选 + 智能分页 + 按需批量管理。
 */
public class CrmFragment extends BaseFragment {

    private static final int PAGE_SIZE = 10;
    private static final int LOAD_PAGE_SIZE = 200;
    private static final int MAX_LOAD_PAGES = 50;

    private static final String ACTION_EDIT = "edit";
    private static final String ACTION_COPY_PHONE = "copy_phone";
    private static final String ACTION_DELETE = "delete";

    private final List<CustomerEntity> allCustomers = new ArrayList<>();
    private final List<CustomerEntity> filteredCustomers = new ArrayList<>();
    private final List<CustomerEntity> pageItems = new ArrayList<>();
    private final Set<Long> selectedIds = new LinkedHashSet<>();

    private CrmFragmentBinding binding;
    private CrmCustomerAdapter adapter;
    private CustomerImportSheet importSheet;
    private String keyword = "";
    private String gradeCode = "";
    private String followStatus = "";
    private int page = 1;
    private int reloadToken;
    private boolean batchMode;

    private final ActivityResultLauncher<String[]> csvLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null && importSheet != null) {
                    importSheet.importFrom(uri);
                }
            });

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = CrmFragmentBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Context context = requireContext();

        adapter = new CrmCustomerAdapter(new CrmCustomerAdapter.Listener() {
            @Override
            public void onDetail(CustomerEntity customer) {
                CustomerDetailSheet.show(requireContext(), customer, CrmFragment.this::dialCustomer,
                        recordId -> {
                            if (nav() != null) {
                                nav().openCallDetail(recordId);
                            }
                        },
                        edited -> reload());
            }

            @Override
            public void onDial(CustomerEntity customer) {
                dialCustomer(customer);
            }

            @Override
            public void onMore(CustomerEntity customer) {
                showMoreSheet(customer);
            }

            @Override
            public void onChecked(CustomerEntity customer, boolean checked) {
                if (checked) {
                    selectedIds.add(customer.id);
                } else {
                    selectedIds.remove(customer.id);
                }
                refreshBatchBar();
            }
        });
        binding.crmList.setLayoutManager(new LinearLayoutManager(context));
        binding.crmList.setAdapter(adapter);

        binding.crmSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                // 搜索框无需前置处理
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                // 搜索框无需逐字处理
            }

            @Override
            public void afterTextChanged(Editable editable) {
                keyword = editable == null ? "" : editable.toString();
                page = 1;
                reload();
            }
        });

        binding.crmPager.setOnPageChangeListener(newPage -> {
            page = newPage;
            applyFilters();
        });

        binding.crmCreate.setOnClickListener(v ->
                CustomerFormSheet.show(requireContext(), null, id -> reload()));
        binding.crmImport.setOnClickListener(v -> openImportSheet());
        binding.crmFollowFilter.setOnClickListener(v -> showFollowFilter());
        binding.crmBatchToggle.setOnClickListener(v -> setBatchMode(!batchMode));
        binding.crmBatchSelectPage.setOnClickListener(v -> {
            boolean allSelected = isCurrentPageAllSelected();
            for (CustomerEntity customer : pageItems) {
                if (allSelected) {
                    selectedIds.remove(customer.id);
                } else {
                    selectedIds.add(customer.id);
                }
            }
            adapter.setSelectedIds(selectedIds);
            refreshBatchBar();
        });
        binding.crmBatchDelete.setOnClickListener(v -> confirmBatchDelete());
        binding.crmBatchToTask.setOnClickListener(v -> addSelectedToTask());

        buildGradeChips();
        refreshChipStyles();

        CustomerRepository.get(context).observeAll().observe(getViewLifecycleOwner(), customers -> {
            allCustomers.clear();
            if (customers != null) {
                allCustomers.addAll(customers);
            }
            updateBanner();
            refreshHeaderSubtitle();
            reload();
        });
        reload();
    }

    @Override
    public void onDestroyView() {
        binding = null;
        adapter = null;
        importSheet = null;
        super.onDestroyView();
    }

    @Override
    public String pageTitle() {
        return "客户管理";
    }

    @Override
    public String pageSubtitle() {
        return "共 " + allCustomers.size() + " 位";
    }

    // ---------------- 数据加载 ----------------

    private void reload() {
        if (binding == null) {
            return;
        }
        reloadToken++;
        new MatchingLoader(requireContext().getApplicationContext(), keyword, gradeCode, reloadToken).start();
    }

    /** 关键词与意向等级在库内分页拉全量，跟进状态在本地过滤，保证分页与统计一致。 */
    private final class MatchingLoader {

        private final Context context;
        private final String keyword;
        private final String grade;
        private final int token;
        private final List<CustomerEntity> buffer = new ArrayList<>();
        private int loadPage = 1;

        MatchingLoader(Context context, String keyword, String grade, int token) {
            this.context = context;
            this.keyword = keyword;
            this.grade = grade;
            this.token = token;
        }

        void start() {
            request();
        }

        private boolean stale() {
            return token != reloadToken;
        }

        private void request() {
            if (stale()) {
                return;
            }
            if (loadPage > MAX_LOAD_PAGES) {
                finish();
                return;
            }
            CustomerRepository.get(context).loadPage(keyword, grade, loadPage, LOAD_PAGE_SIZE,
                    new RepositoryCallback<List<CustomerEntity>>() {
                        @Override
                        public void onSuccess(List<CustomerEntity> result) {
                            if (stale()) {
                                return;
                            }
                            List<CustomerEntity> data = result == null ? new ArrayList<>() : result;
                            buffer.addAll(data);
                            if (data.size() == LOAD_PAGE_SIZE) {
                                loadPage++;
                                request();
                            } else {
                                finish();
                            }
                        }

                        @Override
                        public void onError(Throwable error) {
                            if (stale()) {
                                return;
                            }
                            toastError(error);
                            finish();
                        }
                    });
        }

        private void finish() {
            if (binding == null || adapter == null || stale()) {
                return;
            }
            List<CustomerEntity> filtered = new ArrayList<>();
            for (CustomerEntity customer : buffer) {
                if (!followStatus.isEmpty() && !followStatus.equals(customer.followStatus)) {
                    continue;
                }
                filtered.add(customer);
            }
            filteredCustomers.clear();
            filteredCustomers.addAll(filtered);
            applyFilters();
        }
    }

    private void applyFilters() {
        if (binding == null || adapter == null) {
            return;
        }
        int total = filteredCustomers.size();
        int totalPages = Math.max(1, (int) Math.ceil(total / (double) PAGE_SIZE));
        if (page > totalPages) {
            page = totalPages;
        }
        int from = (page - 1) * PAGE_SIZE;
        int to = Math.min(from + PAGE_SIZE, total);
        pageItems.clear();
        if (from < total) {
            pageItems.addAll(filteredCustomers.subList(from, to));
        }
        adapter.submit(pageItems);
        adapter.setSelectedIds(selectedIds);
        binding.crmPager.bind(page, total, PAGE_SIZE);

        boolean empty = pageItems.isEmpty();
        setVisible(binding.crmList, !empty);
        setVisible(binding.crmEmpty, empty);
        // 空态下隐藏分页条，避免占位留白
        setVisible(binding.crmPager, !empty);
        if (empty && batchMode) {
            setBatchMode(false);
        }
        if (empty) {
            boolean filtering = !keyword.trim().isEmpty() || !gradeCode.isEmpty() || !followStatus.isEmpty();
            binding.crmEmpty.bind(R.drawable.ic_users,
                    filtering ? "暂无匹配的客户" : "暂无客户",
                    filtering ? "换个关键词或调整筛选条件" : "可导入 CSV 名单或手动新建客户",
                    "导入客户", v -> openImportSheet());
        }
        refreshBatchBar();
    }

    // ---------------- 筛选 ----------------

    private void buildGradeChips() {
        binding.crmGradeChips.removeAllViews();
        addGradeChip("全部", "");
        for (String option : CrmOptions.gradeOptions(requireContext())) {
            String code = CrmOptions.gradeCodeOf(option);
            if (!code.isEmpty()) {
                addGradeChip(CrmOptions.gradeLabel(code), code);
            }
        }
    }

    private void addGradeChip(String label, String code) {
        TextView tab = new TextView(requireContext());
        tab.setText(label);
        tab.setTag(code);
        tab.setGravity(Gravity.CENTER);
        tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tab.setPadding(dp(2), 0, dp(2), 0);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(32));
        params.rightMargin = dp(14);
        tab.setLayoutParams(params);

        tab.setOnClickListener(v -> {
            gradeCode = code;
            page = 1;
            refreshChipStyles();
            reload();
        });
        binding.crmGradeChips.addView(tab);
    }

    private void refreshChipStyles() {
        if (binding == null) {
            return;
        }
        int brand = requireContext().getColor(R.color.brand_primary);
        int muted = requireContext().getColor(R.color.ink_secondary);
        for (int index = 0; index < binding.crmGradeChips.getChildCount(); index++) {
            View child = binding.crmGradeChips.getChildAt(index);
            if (!(child instanceof TextView)) {
                continue;
            }
            TextView tab = (TextView) child;
            boolean active = gradeCode.equals(tab.getTag());
            tab.setTextColor(active ? brand : muted);
            tab.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            // 设计稿：选中项底部 2dp 品牌色指示线
            GradientDrawable line = new GradientDrawable();
            line.setColor(active ? brand : Color.TRANSPARENT);
            line.setSize(0, dp(2));
            LayerDrawable layer = new LayerDrawable(new Drawable[]{line});
            layer.setLayerInset(0, 0, dp(30), 0, 0);
            tab.setBackground(layer);
        }
    }

    private void showFollowFilter() {
        List<ActionSheetPickerDialog.Option> options = new ArrayList<>();
        options.add(new ActionSheetPickerDialog.Option("", "全部跟进状态"));
        for (String status : CrmOptions.followStatusOptions(requireContext())) {
            options.add(new ActionSheetPickerDialog.Option(status, status));
        }
        ActionSheetPickerDialog.show(requireContext(), "筛选跟进状态", "", options, followStatus, option -> {
            followStatus = option.value;
            binding.crmFollowFilter.setContentDescription(followStatus.isEmpty()
                    ? "筛选跟进状态" : "跟进：" + followStatus);
            binding.crmFollowFilter.setBackgroundResource(followStatus.isEmpty()
                    ? R.drawable.bg_action_neutral : R.drawable.bg_action_blue);
            binding.crmFollowFilter.setImageTintList(android.content.res.ColorStateList.valueOf(
                    requireContext().getColor(followStatus.isEmpty()
                            ? R.color.ink_secondary : R.color.brand_primary)));
            updateBanner();
            page = 1;
            reload();
        });
    }

    // ---------------- 批量管理 ----------------

    private void setBatchMode(boolean enabled) {
        batchMode = enabled;
        if (!enabled) {
            selectedIds.clear();
        }
        adapter.setBatchMode(enabled);
        adapter.setSelectedIds(selectedIds);
        binding.crmBatchToggle.setText(enabled ? "完成" : "批量管理");
        binding.crmBatchToggle.setBackgroundResource(enabled
                ? R.drawable.bg_action_blue : R.drawable.bg_action_neutral);
        binding.crmBatchToggle.setTextColor(requireContext().getColor(enabled
                ? R.color.brand_primary : R.color.neutral_action_text));
        setVisible(binding.crmBatchBar, enabled);
        refreshBatchBar();
    }

    private void refreshBatchBar() {
        if (binding == null) {
            return;
        }
        binding.crmBatchCount.setText("已选 " + selectedIds.size() + " 位");
        boolean hasSelection = !selectedIds.isEmpty();
        binding.crmBatchDelete.setEnabled(hasSelection);
        binding.crmBatchToTask.setEnabled(hasSelection);
        binding.crmBatchDelete.setAlpha(hasSelection ? 1f : 0.4f);
        binding.crmBatchToTask.setAlpha(hasSelection ? 1f : 0.4f);
        boolean pageAllSelected = isCurrentPageAllSelected();
        binding.crmBatchSelectPage.setText(pageAllSelected ? "取消全选" : "全选本页");
    }

    private boolean isCurrentPageAllSelected() {
        if (pageItems.isEmpty()) {
            return false;
        }
        for (CustomerEntity customer : pageItems) {
            if (!selectedIds.contains(customer.id)) {
                return false;
            }
        }
        return true;
    }

    private void confirmBatchDelete() {
        if (selectedIds.isEmpty()) {
            toast("请先选择客户");
            return;
        }
        Context context = requireContext();
        int count = selectedIds.size();
        ConfirmDialog.showDanger(context, "批量删除客户", "确定要删除选中的 " + count + " 位客户吗？", () ->
                CustomerRepository.get(context).delete(new ArrayList<>(selectedIds),
                        new RepositoryCallback<Boolean>() {
                            @Override
                            public void onSuccess(Boolean result) {
                                selectedIds.clear();
                                adapter.setSelectedIds(selectedIds);
                                setBatchMode(false);
                                toast("已批量删除 " + count + " 位客户");
                                reload();
                            }

                            @Override
                            public void onError(Throwable error) {
                                toastError(error);
                            }
                        }));
    }

    private void addSelectedToTask() {
        if (selectedIds.isEmpty()) {
            toast("请先选择客户");
            return;
        }
        Context context = requireContext();
        TaskRepository.get(context).loadAll(new RepositoryCallback<List<OutboundTaskEntity>>() {
            @Override
            public void onSuccess(List<OutboundTaskEntity> result) {
                if (!isAdded() || binding == null) {
                    return;
                }
                List<OutboundTaskEntity> tasks = result == null ? new ArrayList<>() : result;
                if (tasks.isEmpty()) {
                    toast("暂无外呼任务，请先新建任务");
                    return;
                }
                List<ActionSheetPickerDialog.Option> options = new ArrayList<>();
                for (OutboundTaskEntity task : tasks) {
                    options.add(new ActionSheetPickerDialog.Option(String.valueOf(task.id), task.name,
                            "队列 " + task.totalCount + " 位", false));
                }
                ActionSheetPickerDialog.show(context, "选择目标任务", "选中的客户将追加到该任务队列",
                        options, "", option -> enqueueToTask(Long.parseLong(option.value), option.title));
            }

            @Override
            public void onError(Throwable error) {
                toastError(error);
            }
        });
    }

    private void enqueueToTask(long taskId, String taskName) {
        Context context = requireContext();
        java.util.Map<Long, CustomerEntity> byId = new java.util.HashMap<>();
        for (CustomerEntity c : allCustomers) {
            byId.put(c.id, c);
        }
        List<Long> allowedIds = new ArrayList<>();
        int skippedDnc = 0;
        for (Long id : selectedIds) {
            CustomerEntity customer = byId.get(id);
            if (customer != null && com.huixin.outbound.service.call.CustomerDncPolicy.isBlocked(customer)) {
                skippedDnc++;
            } else {
                allowedIds.add(id);
            }
        }
        if (allowedIds.isEmpty()) {
            toast("所选客户均为禁止外呼状态，已拦截入队");
            setBatchMode(false);
            return;
        }
        final int skippedCount = skippedDnc;
        TaskRepository.get(context).enqueueCustomers(taskId, allowedIds, new RepositoryCallback<Integer>() {
            @Override
            public void onSuccess(Integer added) {
                int count = added == null ? 0 : added;
                String msg = "已加入任务「" + taskName + "」" + count + " 位客户";
                if (skippedCount > 0) {
                    msg += "（自动跳过 " + skippedCount + " 位禁呼）";
                }
                toast(msg);
                setBatchMode(false);
            }

            @Override
            public void onError(Throwable error) {
                toastError(error);
            }
        });
    }

    // ---------------- 单个客户操作 ----------------

    private void dialCustomer(CustomerEntity customer) {
        OutboundDialHelper.dial(requireContext(), customer.id, customer.name, customer.phone,
                (success, message) -> {
                    if (success) {
                        toast(message == null || message.isEmpty() ? "正在呼叫 " + customer.name : message);
                        if (nav() != null) {
                            nav().selectTab(MainNavigator.TAB_DIALER);
                        }
                    } else {
                        toast(message);
                    }
                });
    }

    private void showMoreSheet(CustomerEntity customer) {
        Context context = requireContext();
        List<MoreActionSheetDialog.Action> actions = new ArrayList<>();
        actions.add(new MoreActionSheetDialog.Action(ACTION_EDIT, "修改客户资料",
                R.drawable.ic_pencil, MoreActionSheetDialog.TONE_NEUTRAL));
        actions.add(new MoreActionSheetDialog.Action(ACTION_COPY_PHONE, "复制手机号码",
                R.drawable.ic_copy, MoreActionSheetDialog.TONE_NEUTRAL));
        actions.add(new MoreActionSheetDialog.Action(ACTION_DELETE, "删除该客户",
                R.drawable.ic_trash_2, MoreActionSheetDialog.TONE_DANGER));
        MoreActionSheetDialog.show(context, customer.name, actions, action -> {
            switch (action.id) {
                case ACTION_EDIT:
                    CustomerFormSheet.show(context, customer, id -> reload());
                    break;
                case ACTION_COPY_PHONE:
                    copyPhone(context, customer);
                    break;
                case ACTION_DELETE:
                    confirmDelete(context, customer);
                    break;
                default:
                    break;
            }
        });
    }

    private void copyPhone(Context context, CustomerEntity customer) {
        ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) {
            toast("当前设备不支持剪贴板");
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("客户手机号", customer.phone));
        toast("已复制号码");
    }

    private void confirmDelete(Context context, CustomerEntity customer) {
        ConfirmDialog.showDanger(context, "删除客户", "确定要删除客户「" + customer.name + "」吗？", () -> {
            List<Long> ids = new ArrayList<>();
            ids.add(customer.id);
            CustomerRepository.get(context).delete(ids, new RepositoryCallback<Boolean>() {
                @Override
                public void onSuccess(Boolean result) {
                    selectedIds.remove(customer.id);
                    toast("已删除");
                    reload();
                }

                @Override
                public void onError(Throwable error) {
                    toastError(error);
                }
            });
        });
    }

    private void openImportSheet() {
        importSheet = CustomerImportSheet.show(requireContext(),
                () -> csvLauncher.launch(new String[]{"*/*"}),
                result -> {
                    toast("导入完成：成功 " + result.inserted + " 位 · 重复 "
                            + result.skippedDuplicate + " 位 · 无效 " + result.invalid + " 位");
                    page = 1;
                    reload();
                });
    }

    // ---------------- 展示辅助 ----------------

    private void updateBanner() {
        if (binding == null) {
            return;
        }
        int highIntent = 0;
        for (CustomerEntity customer : allCustomers) {
            if (CrmOptions.GRADE_A.equals(customer.intentGrade) || CrmOptions.GRADE_B.equals(customer.intentGrade)) {
                highIntent++;
            }
        }
        String suffix = followStatus.isEmpty() ? "" : " · 跟进：" + followStatus;
        binding.crmBannerTitle.setText("共 " + allCustomers.size() + " 位客户 · 高意向 " + highIntent + " 位" + suffix);
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics());
    }

    /** 数据变化后同步顶栏副标题（MainActivity 仅在导航切换时刷新顶栏）。 */
    private void refreshHeaderSubtitle() {
        FragmentActivity activity = getActivity();
        if (activity == null || !isAdded()) {
            return;
        }
        Fragment current = activity.getSupportFragmentManager().findFragmentById(R.id.contentContainer);
        if (current != this) {
            return;
        }
        TextView subtitle = activity.findViewById(R.id.headerSubtitle);
        if (subtitle == null) {
            return;
        }
        String text = pageSubtitle();
        subtitle.setText(text);
        subtitle.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }
}
