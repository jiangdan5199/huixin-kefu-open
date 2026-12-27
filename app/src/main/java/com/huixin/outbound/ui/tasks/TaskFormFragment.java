package com.huixin.outbound.ui.tasks;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.huixin.outbound.R;
import com.huixin.outbound.ui.common.WindowInsetsHelper;
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.data.db.entity.TaskQueueItemEntity;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.data.repository.TaskRepository;
import com.huixin.outbound.databinding.TaskFormFragmentBinding;
import com.huixin.outbound.ui.common.ActionSheetPickerDialog;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.common.ConfirmDialog;
import com.huixin.outbound.ui.crm.CustomerBatchHelper;
import com.huixin.outbound.ui.main.NavArgs;
import com.huixin.outbound.util.FormatUtil;
import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * 外呼任务新建 / 编辑页：2 步（基础配置 → 导入客户），支持客户库多选、CSV 导入与手工录入 3 种方式。
 */
public class TaskFormFragment extends BaseFragment {

    private static final String TAG = "TaskForm";
    private static final int STEP_INFO = 0;
    private static final int STEP_IMPORT = 1;
    private static final int TAB_CRM = 0;
    private static final int TAB_CSV = 1;
    private static final int TAB_MANUAL = 2;
    private static final int CRM_PAGE_SIZE = 20;
    private static final String SOURCE_CRM = "客户库";
    private static final String SOURCE_CSV = "CSV 导入";
    private static final String SOURCE_MANUAL = "手工录入";

    private final List<AgentEntity> agents = new ArrayList<>();
    private final TaskPendingStore store = new TaskPendingStore();

    private final ActivityResultLauncher<String[]> csvLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    importCsv(uri);
                }
            });

    private TaskFormFragmentBinding binding;
    private TaskCustomerPickAdapter crmAdapter;
    private TaskPendingAdapter pendingAdapter;
    private OutboundTaskEntity draft;
    private long taskId;
    private String crmKeyword = "";
    private int crmPage = 1;
    private int currentStep = STEP_INFO;
    private int currentImportTab = TAB_CRM;
    private boolean saving;
    private boolean queueLoading;
    private boolean skipDirtyCheck;
    private String initialSnapshot = "";

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = TaskFormFragmentBinding.inflate(inflater, container, false);
        WindowInsetsHelper.applyBottomInset(binding.getRoot());
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Bundle args = getArguments();
        taskId = args == null ? 0L : args.getLong(NavArgs.TASK_ID, 0L);

        setupLists();
        wireStepOne();
        wireStepTwo();
        wireFooter();
        loadAgents();

        if (taskId > 0) {
            loadExistingTask();
        } else {
            initNewDraft();
        }
        if (savedInstanceState != null) {
            currentStep = savedInstanceState.getInt("task_step", STEP_INFO);
            currentImportTab = savedInstanceState.getInt("task_import_tab", TAB_CRM);
            String savedName = savedInstanceState.getString("task_name");
            if (savedName != null && binding.taskFormName.getText().length() == 0) {
                binding.taskFormName.setText(savedName);
            }
            String savedNote = savedInstanceState.getString("task_note");
            if (savedNote != null && binding.taskFormNote.getText().length() == 0) {
                binding.taskFormNote.setText(savedNote);
            }
        }
        showStep(currentStep);
        showImportTab(currentImportTab);
        loadCrmPage();
        refreshPending();
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(),
                new androidx.activity.OnBackPressedCallback(true) {
                    @Override
                    public void handleOnBackPressed() {
                        if (skipDirtyCheck || saving || !hasUnsavedChanges()) {
                            if (nav() != null) {
                                nav().pop();
                            }
                            return;
                        }
                        ConfirmDialog.show(requireContext(),
                                "放弃未保存的修改？",
                                "当前外呼任务还有未保存的内容，确定返回吗？",
                                "放弃返回",
                                true,
                                () -> {
                                    skipDirtyCheck = true;
                                    if (nav() != null) {
                                        nav().pop();
                                    }
                                });
                    }
                });
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("task_step", currentStep);
        outState.putInt("task_import_tab", currentImportTab);
        if (binding != null) {
            outState.putString("task_name", binding.taskFormName.getText() == null
                    ? "" : binding.taskFormName.getText().toString());
            outState.putString("task_note", binding.taskFormNote.getText() == null
                    ? "" : binding.taskFormNote.getText().toString());
        }
    }

    @Override
    public void onDestroyView() {
        binding = null;
        crmAdapter = null;
        pendingAdapter = null;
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
        return taskId > 0 ? "编辑外呼任务" : "新建外呼任务";
    }

    // ---------------- 初始化 ----------------

    private void setupLists() {
        Context context = requireContext();
        crmAdapter = new TaskCustomerPickAdapter(store.selected(), (customer, checked) -> {
            if (checked) {
                store.selected().put(customer.id, customer);
            } else {
                store.selected().remove(customer.id);
            }
            refreshPending();
        });
        binding.taskCrmList.setLayoutManager(new LinearLayoutManager(context));
        binding.taskCrmList.setAdapter(crmAdapter);

        pendingAdapter = new TaskPendingAdapter(this::removePreviewRow);
        binding.taskPendingList.setLayoutManager(new LinearLayoutManager(context));
        binding.taskPendingList.setAdapter(pendingAdapter);
    }

    private void initNewDraft() {
        SecurePrefsManager prefs = SecurePrefsManager.get(requireContext());
        OutboundTaskEntity task = new OutboundTaskEntity();
        task.status = OutboundTaskEntity.STATUS_PAUSED;
        task.intervalMinSec = prefs.getCooldownMinSec();
        task.intervalMaxSec = prefs.getCooldownMaxSec();
        task.scheduleWindow = firstOption(R.array.schedule_window_options);
        task.retryPolicy = defaultRetryPolicy();
        draft = task;
        bindDraftToInputs();
        captureInitialSnapshot();
    }

    private void loadAgents() {
        AgentRepository.get(requireContext()).loadAll(new RepositoryCallback<List<AgentEntity>>() {
            @Override
            public void onSuccess(List<AgentEntity> result) {
                if (binding == null) {
                    return;
                }
                agents.clear();
                if (result != null) {
                    agents.addAll(result);
                }
                if (draft == null) {
                    return;
                }
                if (draft.agentId <= 0 && !agents.isEmpty()) {
                    AgentEntity preferred = agents.get(0);
                    for (AgentEntity agent : agents) {
                        if (agent.enabled) {
                            preferred = agent;
                            break;
                        }
                    }
                    draft.agentId = preferred.id;
                    if (taskId <= 0 && !initialSnapshot.isEmpty()
                            && initialSnapshot.contains("|agent=0|")) {
                        initialSnapshot = initialSnapshot.replace("|agent=0|", "|agent=" + preferred.id + "|");
                    }
                }
                binding.taskFormAgentValue.setText(agentNameOf(draft.agentId));
            }

            @Override
            public void onError(Throwable error) {
                toastError(error);
            }
        });
    }

    private void loadExistingTask() {
        TaskRepository repository = TaskRepository.get(requireContext());
        repository.loadById(taskId, new RepositoryCallback<OutboundTaskEntity>() {
            @Override
            public void onSuccess(OutboundTaskEntity result) {
                if (result == null) {
                    toast("任务不存在");
                    if (nav() != null) {
                        nav().pop();
                    }
                    return;
                }
                draft = result;
                bindDraftToInputs();
                captureInitialSnapshot();
                loadExistingQueue(repository);
            }

            @Override
            public void onError(Throwable error) {
                toastError(error);
            }
        });
    }

    /** 编辑任务时把已在队列中的客户回填为已选，避免保存时被「至少 1 位客户」校验拦截。 */
    private void loadExistingQueue(TaskRepository repository) {
        queueLoading = true;
        final Context appContext = requireContext().getApplicationContext();
        repository.loadQueue(taskId, new RepositoryCallback<List<TaskQueueItemEntity>>() {
            @Override
            public void onSuccess(List<TaskQueueItemEntity> result) {
                List<Long> customerIds = new ArrayList<>();
                if (result != null) {
                    for (TaskQueueItemEntity item : result) {
                        customerIds.add(item.customerId);
                    }
                }
                if (customerIds.isEmpty()) {
                    queueLoading = false;
                    captureInitialSnapshot();
                    return;
                }
                CustomerRepository.get(appContext).loadByIds(customerIds,
                        new RepositoryCallback<List<CustomerEntity>>() {
                            @Override
                            public void onSuccess(List<CustomerEntity> customers) {
                                queueLoading = false;
                                if (binding == null) {
                                    return;
                                }
                                if (customers != null) {
                                    for (CustomerEntity customer : customers) {
                                        store.selected().put(customer.id, customer);
                                    }
                                }
                                if (crmAdapter != null) {
                                    crmAdapter.notifyDataSetChanged();
                                }
                                refreshPending();
                                captureInitialSnapshot();
                            }

                            @Override
                            public void onError(Throwable error) {
                                queueLoading = false;
                                toastError(error);
                            }
                        });
            }

            @Override
            public void onError(Throwable error) {
                queueLoading = false;
                toastError(error);
            }
        });
    }

    // ---------------- 步骤 1 ----------------

    private void wireStepOne() {
        binding.taskFormAgentRow.setOnClickListener(v -> {
            if (draft == null) {
                return;
            }
            if (agents.isEmpty()) {
                toast("请先创建智能体");
                return;
            }
            List<ActionSheetPickerDialog.Option> options = new ArrayList<>();
            String current = "";
            for (AgentEntity agent : agents) {
                String value = String.valueOf(agent.id);
                if (agent.id == draft.agentId) {
                    current = value;
                }
                String desc = (agent.enabled ? "" : "[已停用] ") + (agent.scenario == null ? "" : agent.scenario);
                options.add(new ActionSheetPickerDialog.Option(value, agent.name, desc, false));
            }
            ActionSheetPickerDialog.show(requireContext(), "选择执行智能体", "", options, current, option -> {
                long chosenId = Long.parseLong(option.value);
                for (AgentEntity agent : agents) {
                    if (agent.id == chosenId && !agent.enabled) {
                        toast("该智能体已停用，请先在智能体页启用");
                        return;
                    }
                }
                draft.agentId = chosenId;
                binding.taskFormAgentValue.setText(agentNameOf(draft.agentId));
            });
        });

        binding.taskFormScheduleRow.setOnClickListener(v -> {
            if (draft == null) {
                return;
            }
            String[] options = getResources().getStringArray(R.array.schedule_window_options);
            ActionSheetPickerDialog.show(requireContext(), "选择外呼时段", "避开午休与夜间，提升接通率",
                    ActionSheetPickerDialog.optionsOf(options), draft.scheduleWindow, option -> {
                        draft.scheduleWindow = option.value;
                        binding.taskFormScheduleValue.setText(option.value);
                        binding.taskFormScheduleInput.setText(option.value);
                    });
        });

        binding.taskFormScheduleInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                // 时段输入无需前置处理
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                // 时段输入在输入完成后同步
            }

            @Override
            public void afterTextChanged(Editable editable) {
                String value = editable == null ? "" : editable.toString().trim();
                if (draft != null) {
                    draft.scheduleWindow = value;
                }
                binding.taskFormScheduleValue.setText(value.isEmpty() ? "请选择" : value);
            }
        });

        binding.taskFormRetryRow.setOnClickListener(v -> {
            if (draft == null) {
                return;
            }
            String[] options = getResources().getStringArray(R.array.retry_policy_options);
            ActionSheetPickerDialog.show(requireContext(), "设置未接重呼策略", "",
                    ActionSheetPickerDialog.optionsOf(options), draft.retryPolicy, option -> {
                        draft.retryPolicy = option.value;
                        binding.taskFormRetryValue.setText(option.value);
                    });
        });
    }

    private void bindDraftToInputs() {
        if (binding == null || draft == null) {
            return;
        }
        binding.taskFormName.setText(draft.name);
        binding.taskFormNote.setText(draft.note);
        binding.taskFormAgentValue.setText(agentNameOf(draft.agentId));
        binding.taskFormScheduleValue.setText(draft.scheduleWindow.isEmpty() ? "请选择" : draft.scheduleWindow);
        binding.taskFormScheduleInput.setText(draft.scheduleWindow);
        binding.taskFormIntervalMin.setText(String.valueOf(draft.intervalMinSec));
        binding.taskFormIntervalMax.setText(String.valueOf(draft.intervalMaxSec));
        binding.taskFormRetryValue.setText(draft.retryPolicy.isEmpty() ? "请选择" : draft.retryPolicy);
    }

    // ---------------- 步骤 2 ----------------

    private void wireStepTwo() {
        binding.taskImportTabCrm.setOnClickListener(v -> showImportTab(TAB_CRM));
        binding.taskImportTabCsv.setOnClickListener(v -> showImportTab(TAB_CSV));
        binding.taskImportTabManual.setOnClickListener(v -> showImportTab(TAB_MANUAL));

        binding.taskCrmSearch.addTextChangedListener(new TextWatcher() {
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
                crmKeyword = editable == null ? "" : editable.toString();
                crmPage = 1;
                loadCrmPage();
            }
        });
        binding.taskCrmPager.setOnPageChangeListener(newPage -> {
            crmPage = newPage;
            loadCrmPage();
        });

        binding.taskCsvPick.setOnClickListener(v -> csvLauncher.launch(new String[]{"*/*"}));
        binding.taskCsvResult.setText("尚未选择文件");

        binding.taskPasteParse.setOnClickListener(v -> parsePastedText());
        binding.taskManualAdd.setOnClickListener(v -> addManualRow());
        binding.taskPendingClear.setOnClickListener(v -> clearPending());
    }

    /** 解析粘贴文本中的手机号并加入待导入名单。 */
    private void parsePastedText() {
        String raw = binding.taskPasteBox.getText() == null ? "" : binding.taskPasteBox.getText().toString();
        List<CustomerEntity> rows = CustomerBatchHelper.parseFreeText(raw, SOURCE_MANUAL);
        if (rows.isEmpty()) {
            toast("请输入包含 11 位手机号的文本");
            return;
        }
        int added = 0;
        for (CustomerEntity row : rows) {
            if (addPendingRow(row, SOURCE_MANUAL)) {
                added++;
            }
        }
        toast(added > 0 ? "已解析并加入 " + added + " 人" : "号码均已在待导入名单中");
        if (added > 0) {
            binding.taskPasteBox.setText("");
        }
        refreshPending();
    }

    /** 清空客户库勾选与待导入名单。 */
    private void clearPending() {
        store.clear();
        if (crmAdapter != null) {
            crmAdapter.notifyDataSetChanged();
        }
        refreshPending();
    }

    private void loadCrmPage() {
        if (binding == null || crmAdapter == null) {
            return;
        }
        CustomerRepository repository = CustomerRepository.get(requireContext());
        repository.loadPage(crmKeyword, "", crmPage, CRM_PAGE_SIZE,
                new RepositoryCallback<List<CustomerEntity>>() {
                    @Override
                    public void onSuccess(List<CustomerEntity> result) {
                        if (binding == null || crmAdapter == null) {
                            return;
                        }
                        List<CustomerEntity> data = result == null ? new ArrayList<>() : result;
                        crmAdapter.submit(data);
                        setVisible(binding.taskCrmEmpty, data.isEmpty());
                        setVisible(binding.taskCrmList, !data.isEmpty());
                    }

                    @Override
                    public void onError(Throwable error) {
                        toastError(error);
                    }
                });
        repository.countPage(crmKeyword, "", new RepositoryCallback<Integer>() {
            @Override
            public void onSuccess(Integer result) {
                if (binding != null) {
                    binding.taskCrmPager.bind(crmPage, result == null ? 0 : result, CRM_PAGE_SIZE);
                }
            }

            @Override
            public void onError(Throwable error) {
                if (binding != null) {
                    binding.taskCrmPager.bind(crmPage, 0, CRM_PAGE_SIZE);
                }
            }
        });
    }

    private void importCsv(Uri uri) {
        TaskFormImportHelper.importCsv(requireContext(), uri, SOURCE_CSV, importHost());
    }

    private void addManualRow() {
        TaskFormImportHelper.addManualCustomer(
                textOf(binding.taskManualName),
                textOf(binding.taskManualPhone),
                SOURCE_MANUAL,
                importHost());
    }

    private TaskFormImportHelper.Host importHost() {
        return new TaskFormImportHelper.Host() {
            @Override public boolean isUiAlive() { return binding != null; }
            @Override public boolean addPendingRow(@NonNull CustomerEntity c, @NonNull String src) {
                return TaskFormFragment.this.addPendingRow(c, src);
            }
            @Override public void onCsvMessage(@NonNull String msg) { binding.taskCsvResult.setText(msg); }
            @Override public void toast(@NonNull String msg) { TaskFormFragment.this.toast(msg); }
            @Override public void toastError(@NonNull Throwable err) { TaskFormFragment.this.toastError(err); }
            @Override public void clearManualInputs() {
                binding.taskManualName.setText("");
                binding.taskManualPhone.setText("");
            }
            @Override public void refreshPending() { TaskFormFragment.this.refreshPending(); }
        };
    }

    private boolean addPendingRow(CustomerEntity customer, String source) {
        return store.addPending(customer, source);
    }

    /** 预览行：先客户库已选，再待导入名单；移除时按来源回退。 */
    private void removePreviewRow(int index) {
        store.removeAt(index);
        if (crmAdapter != null) {
            crmAdapter.notifyDataSetChanged();
        }
        refreshPending();
    }

    private void refreshPending() {
        if (binding == null || pendingAdapter == null) {
            return;
        }
        pendingAdapter.submit(store.previewRows(SOURCE_CRM));

        int crmCount = store.selectedCount();
        int pendingCount = store.pendingCount();
        int total = store.total();
        binding.taskPendingCount.setText(total + " 位");
        binding.taskPendingSummary.setText("客户库已选 " + crmCount + " 位 · 待导入 " + pendingCount + " 位");
        setVisible(binding.taskPendingEmpty, total == 0);
        setVisible(binding.taskPendingList, total > 0);
        setVisible(binding.taskPendingClear, total > 0);
        binding.taskStepImport.setText("2. 导入客户（" + total + "）");
    }

    // ---------------- 步骤切换与底部按钮 ----------------

    private void wireFooter() {
        binding.taskFormPrev.setOnClickListener(v -> showStep(STEP_INFO));
        binding.taskFormNext.setOnClickListener(v -> showStep(STEP_IMPORT));
        binding.taskFormSave.setOnClickListener(v -> save());
        binding.taskFormDelete.setOnClickListener(v -> confirmDelete());
        setVisible(binding.taskFormDelete, taskId > 0);
    }

    /** 编辑态删除任务：确认后删除并返回列表。 */
    private void confirmDelete() {
        if (draft == null || draft.id <= 0) {
            return;
        }
        ConfirmDialog.showDanger(requireContext(), "删除外呼任务",
                "确定要删除任务「" + draft.name + "」吗？", () ->
                        TaskRepository.get(requireContext()).delete(draft.id,
                                new RepositoryCallback<Boolean>() {
                                    @Override
                                    public void onSuccess(Boolean result) {
                                        toast("已删除任务");
                                        if (nav() != null) {
                                            nav().pop();
                                        }
                                    }

                                    @Override
                                    public void onError(Throwable error) {
                                        toastError(error);
                                    }
                                }));
    }

    private void showStep(int step) {
        currentStep = step;
        if (binding == null) {
            return;
        }
        setVisible(binding.taskPageInfo, step == STEP_INFO);
        setVisible(binding.taskPageImport, step == STEP_IMPORT);
        applySegStyle(binding.taskStepInfo, step == STEP_INFO);
        applySegStyle(binding.taskStepImport, step == STEP_IMPORT);
        setVisible(binding.taskFormPrev, step == STEP_IMPORT);
        setVisible(binding.taskFormNext, step == STEP_INFO);
        setVisible(binding.taskFormSave, step == STEP_IMPORT);
        binding.taskFormScroll.scrollTo(0, 0);
    }

    private void showImportTab(int tab) {
        currentImportTab = tab;
        if (binding == null) {
            return;
        }
        setVisible(binding.taskImportCrm, tab == TAB_CRM);
        setVisible(binding.taskImportCsv, tab == TAB_CSV);
        setVisible(binding.taskImportManual, tab == TAB_MANUAL);
        applySegStyle(binding.taskImportTabCrm, tab == TAB_CRM);
        applySegStyle(binding.taskImportTabCsv, tab == TAB_CSV);
        applySegStyle(binding.taskImportTabManual, tab == TAB_MANUAL);
    }

    private void applySegStyle(TextView view, boolean active) {
        view.setBackgroundResource(active ? R.drawable.bg_segmented_active : 0);
        view.setTextColor(requireContext().getColor(active ? R.color.ink_primary : R.color.ink_secondary));
    }

    // ---------------- 保存 ----------------

    private void save() {
        if (draft == null || saving) {
            return;
        }
        if (queueLoading) {
            toast("正在加载已有客户队列，请稍候");
            return;
        }
        draft.name = textOf(binding.taskFormName);
        draft.note = textOf(binding.taskFormNote);
        draft.scheduleWindow = textOf(binding.taskFormScheduleInput);
        if (draft.name.isEmpty()) {
            toast("请填写任务名称");
            showStep(STEP_INFO);
            return;
        }
        if (draft.scheduleWindow.isEmpty()
                || !com.huixin.outbound.util.TimeUtil.hasValidWindows(draft.scheduleWindow)) {
            toast("请设置有效的拨打时段（如 09:00-18:00）");
            showStep(STEP_INFO);
            return;
        }
        int min = parseInterval(binding.taskFormIntervalMin);
        int max = parseInterval(binding.taskFormIntervalMax);
        if (min <= 0) {
            toast("请输入有效的最小间隔秒数");
            showStep(STEP_INFO);
            return;
        }
        if (max <= 0) {
            toast("请输入有效的最大间隔秒数");
            showStep(STEP_INFO);
            return;
        }
        if (max < min) {
            toast("最大间隔不能小于最小间隔");
            showStep(STEP_INFO);
            return;
        }
        draft.intervalMinSec = min;
        draft.intervalMaxSec = max;
        if (draft.retryPolicy == null || draft.retryPolicy.trim().isEmpty()) {
            draft.retryPolicy = defaultRetryPolicy();
        }
        if (draft.agentId <= 0) {
            toast("请选择执行智能体");
            showStep(STEP_INFO);
            return;
        }
        if (store.isEmpty()) {
            toast("请至少选择或导入 1 位客户");
            showStep(STEP_IMPORT);
            return;
        }

        setSaving(true);
        if (store.pendingCount() == 0) {
            saveTask(new ArrayList<>(store.selected().keySet()));
            return;
        }
        List<CustomerEntity> rows = new ArrayList<>();
        for (TaskPendingAdapter.Row row : store.pendingRows()) {
            rows.add(row.customer);
        }
        CustomerBatchHelper.importAndResolve(requireContext(), rows,
                new RepositoryCallback<CustomerBatchHelper.ImportOutcome>() {
                    @Override
                    public void onSuccess(CustomerBatchHelper.ImportOutcome outcome) {
                        toast("导入完成：成功 " + outcome.result.inserted + " 位 · 重复 "
                                + outcome.result.skippedDuplicate + " 位 · 无效 " + outcome.result.invalid + " 位");
                        List<Long> ids = new ArrayList<>(store.selected().keySet());
                        for (Long id : outcome.customerIds) {
                            if (!ids.contains(id)) {
                                ids.add(id);
                            }
                        }
                        saveTask(ids);
                    }

                    @Override
                    public void onError(Throwable error) {
                        setSaving(false);
                        toastError(error);
                    }
                });
    }

    private void saveTask(List<Long> customerIds) {
        final boolean isNew = draft.id <= 0;
        final Context appContext = requireContext().getApplicationContext();
        TaskRepository repository = TaskRepository.get(appContext);
        repository.save(draft, new RepositoryCallback<Long>() {
            @Override
            public void onSuccess(Long result) {
                long savedId = result == null ? 0L : result;
                if (savedId <= 0) {
                    finish(isNew, appContext);
                    return;
                }
                TaskQueueSync.sync(repository, savedId, customerIds, !isNew,
                        new TaskQueueSync.OnSyncedListener() {
                            @Override
                            public void onSynced() {
                                finish(isNew, appContext);
                            }

                            @Override
                            public void onFailed(Throwable error) {
                                setSaving(false);
                                toastError(error);
                            }
                        });
            }

            @Override
            public void onError(Throwable error) {
                setSaving(false);
                toastError(error);
            }
        });
    }

    private void finish(boolean isNew, Context appContext) {
        if (!isNew) {
            com.huixin.outbound.service.call.OutboundCallService.refresh(appContext);
        }
        setSaving(false);
        toast(isNew ? "任务已创建" : "任务修改已保存");
        if (nav() != null) {
            nav().pop();
        }
    }

    private void setSaving(boolean value) {
        saving = value;
        if (binding == null) {
            return;
        }
        binding.taskFormSave.setEnabled(!value);
        binding.taskFormSave.setBackgroundResource(value
                ? R.drawable.bg_btn_primary_disabled_pill : R.drawable.bg_btn_primary_pill);
        binding.taskFormSave.setText(value ? "保存中…" : "保存任务");
    }

    // ---------------- 工具 ----------------

    private String agentNameOf(long agentId) {
        for (AgentEntity agent : agents) {
            if (agent.id == agentId) {
                return FormatUtil.orDash(agent.name);
            }
        }
        return agentId > 0 ? "智能体 #" + agentId : "请选择";
    }

    private String firstOption(int arrayRes) {
        String[] options = getResources().getStringArray(arrayRes);
        return options.length == 0 ? "" : options[0];
    }

    /** 新建任务的重呼策略默认值：优先「2 小时后重呼」，否则取数组第一项。 */
    private String defaultRetryPolicy() {
        String[] options = getResources().getStringArray(R.array.retry_policy_options);
        for (String option : options) {
            if (option != null && option.contains("2 小时")) {
                return option;
            }
        }
        return options.length == 0 ? "" : options[0];
    }

    private int parseInterval(EditText input) {
        String text = textOf(input);
        if (text.isEmpty()) {
            return -1;
        }
        try {
            int value = Integer.parseInt(text);
            return value > 0 ? value : -1;
        } catch (NumberFormatException error) {
            Logger.w(TAG, "间隔秒数解析失败: " + text);
            return -1;
        }
    }

    private static String textOf(EditText input) {
        return input.getText() == null ? "" : input.getText().toString().trim();
    }

    private void captureInitialSnapshot() {
        if (binding == null || draft == null) {
            return;
        }
        initialSnapshot = currentSnapshot();
    }

    private boolean hasUnsavedChanges() {
        if (binding == null || draft == null || initialSnapshot.isEmpty()) {
            return false;
        }
        return !initialSnapshot.equals(currentSnapshot());
    }

    private String currentSnapshot() {
        List<Long> ids = new ArrayList<>(store.selected().keySet());
        java.util.Collections.sort(ids);
        return "name=" + textOf(binding.taskFormName)
                + "|note=" + textOf(binding.taskFormNote)
                + "|win=" + textOf(binding.taskFormScheduleInput)
                + "|min=" + textOf(binding.taskFormIntervalMin)
                + "|max=" + textOf(binding.taskFormIntervalMax)
                + "|agent=" + draft.agentId
                + "|retry=" + (draft.retryPolicy == null ? "" : draft.retryPolicy)
                + "|sel=" + ids
                + "|pend=" + store.pendingCount();
    }
}
