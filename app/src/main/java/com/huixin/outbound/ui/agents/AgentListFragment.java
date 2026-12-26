package com.huixin.outbound.ui.agents;

import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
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
import com.huixin.outbound.data.db.entity.KnowledgeDocEntity;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.KnowledgeRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.databinding.AgentListFragmentBinding;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.dialer.OutboundDialHelper;
import com.huixin.outbound.ui.common.ConfirmDialog;
import com.huixin.outbound.ui.common.MoreActionSheetDialog;
import com.huixin.outbound.ui.main.MainNavigator;
import com.huixin.outbound.ui.workbench.CallStatsQuery;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 智能体列表（底部第 3 个 Tab）：搜索 + 状态筛选 + 卡片（试听 / 拨打 / 更多）。
 */
public class AgentListFragment extends BaseFragment {

    private static final int FILTER_ALL = 0;
    private static final int FILTER_ENABLED = 1;
    private static final int FILTER_DISABLED = 2;
    private static final String TAG = "AgentList";

    private static final String ACTION_EDIT = "edit";
    private static final String ACTION_COPY = "copy";
    private static final String ACTION_DELETE = "delete";

    private final List<AgentEntity> allAgents = new ArrayList<>();

    private AgentListFragmentBinding binding;
    private AgentListAdapter adapter;
    private String keyword = "";
    private int statusFilter = FILTER_ALL;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = AgentListFragmentBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Context context = requireContext();

        adapter = new AgentListAdapter(new AgentListAdapter.Listener() {
            @Override
            public void onAudition(AgentEntity agent) {
                AgentAuditionSheet.show(requireContext(), agent);
            }

            @Override
            public void onEdit(AgentEntity agent) {
                openAgentForm(agent.id);
            }

            @Override
            public void onDial(AgentEntity agent) {
                showCustomerPicker(agent);
            }

            @Override
            public void onMore(AgentEntity agent) {
                showMoreSheet(agent);
            }

            @Override
            public void onToggle(AgentEntity agent, boolean enabled) {
                toggleAgent(agent, enabled);
            }
        });
        binding.agentList.setLayoutManager(new LinearLayoutManager(context));
        binding.agentList.setAdapter(adapter);

        binding.agentSearch.addTextChangedListener(new TextWatcher() {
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
                applyFilter();
            }
        });

        binding.agentNew.setOnClickListener(v -> openAgentForm(0L));
        binding.agentToKb.setOnClickListener(v -> {
            if (nav() != null) {
                nav().openKnowledgeBase();
            }
        });
        binding.agentFilterAll.setOnClickListener(v -> {
            statusFilter = FILTER_ALL;
            applyFilter();
        });
        binding.agentFilterEnabled.setOnClickListener(v -> {
            statusFilter = FILTER_ENABLED;
            applyFilter();
        });
        binding.agentFilterDisabled.setOnClickListener(v -> {
            statusFilter = FILTER_DISABLED;
            applyFilter();
        });

        AgentRepository.get(context).observeAll().observe(getViewLifecycleOwner(), agents -> {
            allAgents.clear();
            if (agents != null) {
                allAgents.addAll(agents);
            }
            applyFilter();
        });

        KnowledgeRepository.get(context).observeAllDocs().observe(getViewLifecycleOwner(), docs -> {
            if (binding == null) {
                return;
            }
            int docCount = docs == null ? 0 : docs.size();
            int chunkCount = 0;
            int hitCount = 0;
            if (docs != null) {
                for (KnowledgeDocEntity doc : docs) {
                    if (doc != null) {
                        chunkCount += Math.max(0, doc.chunkCount);
                        hitCount += Math.max(0, doc.hitCount);
                    }
                }
            }
            binding.agentKbBannerTitle.setText(docCount + " 份文档 · " + chunkCount + " 个知识切片");
            binding.agentKbBannerSub.setText(docCount == 0
                    ? "暂无文档，可在知识库页上传话术资料"
                    : "累计命中 " + hitCount + " 次，支持通话中秒级引用");
        });

        loadTodayStats();
    }

    @Override
    public void onResume() {
        super.onResume();
        loadTodayStats();
    }

    @Override
    public void onPageShown() {
        loadTodayStats();
    }

    @Override
    public void onDestroyView() {
        binding = null;
        adapter = null;
        super.onDestroyView();
    }

    @Override
    public String pageTitle() {
        return "智能体";
    }

    @Override
    public String pageSubtitle() {
        return allAgents.size() + " 个配置";
    }

    private void applyFilter() {
        if (binding == null || adapter == null) {
            return;
        }
        String query = keyword.trim().toLowerCase(Locale.CHINA);
        List<AgentEntity> filtered = new ArrayList<>();
        for (AgentEntity agent : allAgents) {
            if (statusFilter == FILTER_ENABLED && !agent.enabled) {
                continue;
            }
            if (statusFilter == FILTER_DISABLED && agent.enabled) {
                continue;
            }
            if (!query.isEmpty()) {
                String name = agent.name == null ? "" : agent.name.toLowerCase(Locale.CHINA);
                String scenario = agent.scenario == null ? "" : agent.scenario.toLowerCase(Locale.CHINA);
                if (!name.contains(query) && !scenario.contains(query)) {
                    continue;
                }
            }
            filtered.add(agent);
        }
        adapter.submit(filtered);

        boolean empty = filtered.isEmpty();
        setVisible(binding.agentList, !empty);
        setVisible(binding.agentEmpty, empty);
        if (empty) {
            boolean filtering = !query.isEmpty() || statusFilter != FILTER_ALL;
            binding.agentEmpty.bind(R.drawable.ic_users,
                    filtering ? "暂无匹配的智能体" : "暂无智能体",
                    filtering ? "换个关键词或切换筛选条件" : "创建第一个 AI 外呼数字员工",
                    "新建智能体", v -> openAgentForm(0L));
        }

        updateFilterChips();
        updateBanner();
        refreshHeaderSubtitle();
    }

    private void updateFilterChips() {
        binding.agentFilterAll.setText("全部 " + allAgents.size());
        applyChipStyle(binding.agentFilterAll, statusFilter == FILTER_ALL);
        applyChipStyle(binding.agentFilterEnabled, statusFilter == FILTER_ENABLED);
        applyChipStyle(binding.agentFilterDisabled, statusFilter == FILTER_DISABLED);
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

    private void updateBanner() {
        int enabledCount = 0;
        for (AgentEntity agent : allAgents) {
            if (agent.enabled) {
                enabledCount++;
            }
        }
        int dialectCount = getResources().getStringArray(R.array.agent_dialect_options).length;
        binding.agentBannerTitle.setText(enabledCount + " 位在线服务 · 支持 " + dialectCount + " 种方言");
    }

    private void loadTodayStats() {
        Context context = getContext();
        if (context == null) {
            return;
        }
        CallStatsQuery.agentTodayStats(context, TimeUtil.startOfToday(), TimeUtil.endOfToday(),
                new RepositoryCallback<Map<Long, CallStatsQuery.AgentTodayStats>>() {
                    @Override
                    public void onSuccess(Map<Long, CallStatsQuery.AgentTodayStats> result) {
                        if (adapter != null) {
                            adapter.submitStats(result);
                        }
                    }

                    @Override
                    public void onError(Throwable error) {
                        Logger.w(TAG, "读取智能体当日统计失败", error);
                    }
                });
    }

    private void toggleAgent(AgentEntity agent, boolean enabled) {
        if (agent.enabled == enabled) {
            return;
        }
        AgentEntity copy = new AgentEntity();
        copy.id = agent.id;
        copy.name = agent.name;
        copy.shortName = agent.shortName;
        copy.avatarUri = agent.avatarUri;
        copy.scenario = agent.scenario;
        copy.enabled = enabled;
        copy.voiceId = agent.voiceId;
        copy.dialect = agent.dialect;
        copy.bgAudio = agent.bgAudio;
        copy.bgVolume = agent.bgVolume;
        copy.customerRole = agent.customerRole;
        copy.openingText = agent.openingText;
        copy.systemPrompt = agent.systemPrompt;
        copy.interruptLevel = agent.interruptLevel;
        copy.kbIdsJson = agent.kbIdsJson;
        copy.whisperPresetsJson = agent.whisperPresetsJson;
        copy.createdAt = agent.createdAt;
        AgentRepository.get(requireContext()).save(copy, new RepositoryCallback<Long>() {
            @Override
            public void onSuccess(Long result) {
                toast((agent.shortName == null || agent.shortName.isEmpty() ? agent.name : agent.shortName)
                        + (enabled ? " 已启用" : " 已停用"));
            }

            @Override
            public void onError(Throwable error) {
                applyFilter();
                toastError(error);
            }
        });
    }

    private void showCustomerPicker(AgentEntity agent) {
        if (agent == null || !agent.enabled) {
            toast("该智能体已停用，请先开启右侧开关后再发起拨号");
            return;
        }
        AgentCustomerPickerSheet.show(requireContext(), agent, customer ->
                OutboundDialHelper.dialWithAgent(requireContext(), agent.id, customer.id, customer.name,
                        customer.phone, (success, message) -> {
                            if (success) {
                                toast(message == null || message.isEmpty()
                                        ? "正在呼叫 " + customer.name : message);
                                if (nav() != null) {
                                    nav().selectTab(MainNavigator.TAB_DIALER);
                                }
                            } else {
                                toast(message);
                            }
                        }));
    }

    private void showMoreSheet(AgentEntity agent) {
        Context context = requireContext();
        List<MoreActionSheetDialog.Action> actions = new ArrayList<>();
        actions.add(new MoreActionSheetDialog.Action(ACTION_EDIT, "修改智能体配置",
                R.drawable.ic_pencil, MoreActionSheetDialog.TONE_NEUTRAL));
        actions.add(new MoreActionSheetDialog.Action(ACTION_COPY, "复制为新智能体",
                R.drawable.ic_copy, MoreActionSheetDialog.TONE_NEUTRAL));
        actions.add(new MoreActionSheetDialog.Action(ACTION_DELETE, "删除智能体",
                R.drawable.ic_trash_2, MoreActionSheetDialog.TONE_DANGER));
        MoreActionSheetDialog.show(context, agent.name, actions, action -> {
            switch (action.id) {
                case ACTION_EDIT:
                    openAgentForm(agent.id);
                    break;
                case ACTION_COPY:
                    duplicateAgent(agent);
                    break;
                case ACTION_DELETE:
                    confirmDelete(agent);
                    break;
                default:
                    break;
            }
        });
    }

    private void duplicateAgent(AgentEntity agent) {
        AgentRepository.get(requireContext()).duplicate(agent.id, new RepositoryCallback<Long>() {
            @Override
            public void onSuccess(Long result) {
                toast("已复制智能体");
            }

            @Override
            public void onError(Throwable error) {
                toastError(error);
            }
        });
    }

    private void confirmDelete(AgentEntity agent) {
        com.huixin.outbound.service.call.CallSession.Snapshot snapshot =
                com.huixin.outbound.service.call.CallSession.get().current();
        if (snapshot.isActive() && snapshot.agentId == agent.id) {
            toast("当前通话正在使用该智能体，请结束通话后再删除");
            return;
        }
        Context context = requireContext();
        ConfirmDialog.showDanger(context, "删除智能体", "确定要删除「" + agent.name + "」吗？", () ->
                AgentRepository.get(context).delete(agent.id, new RepositoryCallback<Boolean>() {
                    @Override
                    public void onSuccess(Boolean result) {
                        toast("已删除");
                    }

                    @Override
                    public void onError(Throwable error) {
                        toastError(error);
                    }
                }));
    }

    private void openAgentForm(long agentId) {
        if (nav() != null) {
            nav().openAgentForm(agentId);
        }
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
