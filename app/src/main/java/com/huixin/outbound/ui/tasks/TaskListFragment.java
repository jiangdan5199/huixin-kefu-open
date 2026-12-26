package com.huixin.outbound.ui.tasks;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.data.db.entity.TaskQueueItemEntity;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.data.repository.TaskRepository;
import com.huixin.outbound.service.call.DialPreflight;
import com.huixin.outbound.databinding.TaskListFragmentBinding;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.common.ConfirmDialog;
import com.huixin.outbound.ui.common.MoreActionSheetDialog;
import com.huixin.outbound.ui.common.PageSliceHelper;
import com.huixin.outbound.ui.dialer.OutboundDialHelper;
import com.huixin.outbound.ui.main.MainNavigator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 外呼任务列表（底部第 2 个 Tab）：状态筛选 + 卡片（查看队列 / 启动暂停 / 更多）。
 */
public class TaskListFragment extends BaseFragment {

    private static final int FILTER_ALL = 0;
    private static final int FILTER_RUNNING = 1;
    private static final int FILTER_PAUSED = 2;
    private static final int FILTER_DONE = 3;
    private static final int PAGE_SIZE = 10;

    private static final String ACTION_EDIT = "edit";
    private static final String ACTION_COPY = "copy";
    private static final String ACTION_DELETE = "delete";

    private final List<OutboundTaskEntity> allTasks = new ArrayList<>();
    private final Map<Long, AgentEntity> agentMap = new HashMap<>();

    private TaskListFragmentBinding binding;
    private TaskListAdapter adapter;
    private int statusFilter = FILTER_ALL;
    private int currentPage = 1;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = TaskListFragmentBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Context context = requireContext();

        adapter = new TaskListAdapter(new TaskListAdapter.Listener() {
            @Override
            public void onDetail(OutboundTaskEntity task) {
                showDetail(task);
            }

            @Override
            public void onQueue(OutboundTaskEntity task) {
                TaskQueueSheet.show(requireContext(), task, null);
            }

            @Override
            public void onToggle(OutboundTaskEntity task) {
                toggleTask(task);
            }

            @Override
            public void onMore(OutboundTaskEntity task) {
                showMoreSheet(task);
            }
        });
        binding.taskList.setLayoutManager(new LinearLayoutManager(context));
        binding.taskList.setAdapter(adapter);
        binding.taskPager.setOnPageChangeListener(newPage -> {
            currentPage = newPage;
            applyFilter();
        });

        binding.taskFilterAllLabel.setOnClickListener(v -> setFilter(FILTER_ALL));
        binding.taskFilterRunningLabel.setOnClickListener(v -> setFilter(FILTER_RUNNING));
        binding.taskFilterPausedLabel.setOnClickListener(v -> setFilter(FILTER_PAUSED));
        binding.taskFilterDoneLabel.setOnClickListener(v -> setFilter(FILTER_DONE));
        binding.taskCreate.setOnClickListener(v -> {
            if (nav() != null) {
                nav().openTaskForm(0L);
            }
        });

        AgentRepository.get(context).observeAll().observe(getViewLifecycleOwner(), agents -> {
            agentMap.clear();
            if (agents != null) {
                for (AgentEntity agent : agents) {
                    agentMap.put(agent.id, agent);
                }
            }
            if (adapter != null) {
                adapter.setAgents(agentMap);
            }
        });
        TaskRepository.get(context).observeAll().observe(getViewLifecycleOwner(), tasks -> {
            allTasks.clear();
            if (tasks != null) {
                allTasks.addAll(tasks);
            }
            applyFilter();
        });
    }

    @Override
    public void onDestroyView() {
        binding = null;
        adapter = null;
        super.onDestroyView();
    }

    @Override
    public String pageTitle() {
        return "外呼任务";
    }

    @Override
    public String pageSubtitle() {
        return runningCount() + " 个进行中";
    }

    private int runningCount() {
        int count = 0;
        for (OutboundTaskEntity task : allTasks) {
            if (OutboundTaskEntity.STATUS_RUNNING.equals(task.status)) {
                count++;
            }
        }
        return count;
    }

    private void setFilter(int filter) {
        statusFilter = filter;
        currentPage = 1;
        applyFilter();
    }

    private void applyFilter() {
        if (binding == null || adapter == null) {
            return;
        }
        List<OutboundTaskEntity> filtered = new ArrayList<>();
        for (OutboundTaskEntity task : allTasks) {
            if (statusFilter == FILTER_RUNNING && !OutboundTaskEntity.STATUS_RUNNING.equals(task.status)) {
                continue;
            }
            if (statusFilter == FILTER_PAUSED && !OutboundTaskEntity.STATUS_PAUSED.equals(task.status)) {
                continue;
            }
            if (statusFilter == FILTER_DONE && !OutboundTaskEntity.STATUS_DONE.equals(task.status)) {
                continue;
            }
            filtered.add(task);
        }
        int total = filtered.size();
        currentPage = PageSliceHelper.clampPage(currentPage, total, PAGE_SIZE);
        adapter.submit(PageSliceHelper.slice(filtered, currentPage, PAGE_SIZE));

        boolean empty = filtered.isEmpty();
        setVisible(binding.taskList, !empty);
        setVisible(binding.taskEmpty, empty);
        setVisible(binding.taskPager, !empty);
        if (!empty) {
            binding.taskPager.bind(currentPage, total, PAGE_SIZE);
        }
        if (empty) {
            boolean filtering = statusFilter != FILTER_ALL;
            binding.taskEmpty.bind(R.drawable.ic_clipboard_list,
                    filtering ? "暂无该状态的任务" : "暂无外呼任务",
                    filtering ? "切换筛选条件查看其他任务" : "创建任务并导入客户名单即可开始批量外呼",
                    "新建任务", v -> {
                        if (nav() != null) {
                            nav().openTaskForm(0L);
                        }
                    });
        }

        applyChipStyle(binding.taskFilterAllLabel, statusFilter == FILTER_ALL);
        applyChipStyle(binding.taskFilterRunningLabel, statusFilter == FILTER_RUNNING);
        applyChipStyle(binding.taskFilterPausedLabel, statusFilter == FILTER_PAUSED);
        applyChipStyle(binding.taskFilterDoneLabel, statusFilter == FILTER_DONE);

        binding.taskBannerTitle.setText(runningCount() + " 个任务执行中 · 共 " + allTasks.size() + " 个");
        refreshHeaderSubtitle();
    }

    private void applyChipStyle(TextView view, boolean active) {
        int brand = requireContext().getColor(R.color.brand_primary);
        int muted = requireContext().getColor(R.color.ink_secondary);
        view.setTextColor(active ? brand : muted);
        view.setTypeface(null, active ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        // 设计稿：选中项底部 2dp 品牌色指示线
        android.graphics.drawable.GradientDrawable line = new android.graphics.drawable.GradientDrawable();
        line.setColor(active ? brand : android.graphics.Color.TRANSPARENT);
        line.setSize(0, dp(2));
        android.graphics.drawable.LayerDrawable layer =
                new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{line});
        layer.setLayerInset(0, 0, dp(30), 0, 0);
        view.setBackground(layer);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void showDetail(OutboundTaskEntity task) {
        AgentEntity agent = agentMap.get(task.agentId);
        TaskDetailSheet.show(requireContext(), task, agent == null ? "" : agent.shortName,
                target -> TaskQueueSheet.show(requireContext(), target, null),
                this::dialCustomer,
                recordId -> {
                    if (nav() != null) {
                        nav().openCallDetail(recordId);
                    }
                });
    }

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
                    com.huixin.outbound.service.call.OutboundCallService.refresh(appContext);
                }
            }

            @Override
            public void onError(Throwable error) {
                toastError(error);
            }
        });
    }

    private void showMoreSheet(OutboundTaskEntity task) {
        Context context = requireContext();
        List<MoreActionSheetDialog.Action> actions = new ArrayList<>();
        actions.add(new MoreActionSheetDialog.Action(ACTION_EDIT, "修改任务配置与名单",
                R.drawable.ic_pencil, MoreActionSheetDialog.TONE_NEUTRAL));
        actions.add(new MoreActionSheetDialog.Action(ACTION_COPY, "复制为新任务",
                R.drawable.ic_copy, MoreActionSheetDialog.TONE_NEUTRAL));
        actions.add(new MoreActionSheetDialog.Action(ACTION_DELETE, "删除外呼任务",
                R.drawable.ic_trash_2, MoreActionSheetDialog.TONE_DANGER));
        MoreActionSheetDialog.show(context, task.name, actions, action -> {
            switch (action.id) {
                case ACTION_EDIT:
                    if (nav() != null) {
                        nav().openTaskForm(task.id);
                    }
                    break;
                case ACTION_COPY:
                    duplicateTask(task);
                    break;
                case ACTION_DELETE:
                    confirmDelete(task);
                    break;
                default:
                    break;
            }
        });
    }

    /** 复制任务配置，并把原队列客户同步到新任务。 */
    private void duplicateTask(OutboundTaskEntity task) {
        TaskRepository repository = TaskRepository.get(requireContext());
        repository.loadById(task.id, new RepositoryCallback<OutboundTaskEntity>() {
            @Override
            public void onSuccess(OutboundTaskEntity source) {
                if (source == null) {
                    toast("任务不存在");
                    return;
                }
                OutboundTaskEntity copy = new OutboundTaskEntity();
                copy.name = source.name + "（副本）";
                copy.agentId = source.agentId;
                copy.status = OutboundTaskEntity.STATUS_PAUSED;
                copy.scheduleWindow = source.scheduleWindow;
                copy.intervalMinSec = source.intervalMinSec;
                copy.intervalMaxSec = source.intervalMaxSec;
                copy.retryPolicy = source.retryPolicy;
                copy.note = source.note;
                repository.save(copy, new RepositoryCallback<Long>() {
                    @Override
                    public void onSuccess(Long newId) {
                        copyQueue(repository, source.id, newId == null ? 0L : newId);
                    }

                    @Override
                    public void onError(Throwable error) {
                        toastError(error);
                    }
                });
            }

            @Override
            public void onError(Throwable error) {
                toastError(error);
            }
        });
    }

    private void copyQueue(TaskRepository repository, long sourceTaskId, long newTaskId) {
        if (newTaskId <= 0) {
            toast("任务复制失败");
            return;
        }
        repository.loadQueue(sourceTaskId, new RepositoryCallback<List<TaskQueueItemEntity>>() {
            @Override
            public void onSuccess(List<TaskQueueItemEntity> result) {
                List<Long> customerIds = new ArrayList<>();
                if (result != null) {
                    for (TaskQueueItemEntity item : result) {
                        customerIds.add(item.customerId);
                    }
                }
                if (customerIds.isEmpty()) {
                    toast("已复制任务配置");
                    return;
                }
                repository.enqueueCustomers(newTaskId, customerIds, new RepositoryCallback<Integer>() {
                    @Override
                    public void onSuccess(Integer added) {
                        int count = added == null ? 0 : added;
                        int filtered = customerIds.size() - count;
                        String msg = "已复制任务并同步 " + count + " 位客户"
                                + (filtered > 0 ? "（已自动跳过 " + filtered + " 位禁呼/重复客户）" : "");
                        toast(msg);
                    }

                    @Override
                    public void onError(Throwable error) {
                        toastError(error);
                    }
                });
            }

            @Override
            public void onError(Throwable error) {
                toastError(error);
            }
        });
    }

    private void confirmDelete(OutboundTaskEntity task) {
        Context context = requireContext();
        final Context appContext = context.getApplicationContext();
        ConfirmDialog.showDanger(context, "删除外呼任务", "确定要删除任务「" + task.name + "」吗？", () ->
                TaskRepository.get(appContext).delete(task.id, new RepositoryCallback<Boolean>() {
                    @Override
                    public void onSuccess(Boolean result) {
                        toast("已删除任务");
                        com.huixin.outbound.service.call.OutboundCallService.refresh(appContext);
                    }

                    @Override
                    public void onError(Throwable error) {
                        toastError(error);
                    }
                }));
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
