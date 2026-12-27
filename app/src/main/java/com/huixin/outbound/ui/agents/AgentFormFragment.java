package com.huixin.outbound.ui.agents;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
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
import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.data.db.entity.KnowledgeDocEntity;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.KnowledgeRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.databinding.AgentFormFragmentBinding;
import com.huixin.outbound.ui.common.ActionSheetPickerDialog;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.common.ConfirmDialog;
import com.huixin.outbound.ui.main.NavArgs;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 智能体新建 / 编辑页：3 个页签（头像与基础 / 语音与打断 / 阶段与意图）。
 */
public class AgentFormFragment extends BaseFragment {

    private static final String TAG = "AgentForm";
    private static final int TAB_BASIC = 0;
    private static final int TAB_VOICE = 1;
    private static final int TAB_FLOW = 2;

    private static final String[][] BUILTIN_AVATARS = {
            {"avatar_huixin_logo", "慧欣"},
            {"avatar_default_blue", "晴空蓝"},
            {"avatar_default_green", "青禾绿"},
            {"avatar_default_orange", "暖阳橙"},
            {"avatar_lin_yue", "林悦"},
            {"avatar_chen_an", "陈安"},
            {"avatar_zhou_qing", "周晴"},
            {"avatar_xiao_xin", "小欣"}
    };

    private final AgentFlowDraft flow = new AgentFlowDraft();
    private final Set<Long> kbIds = new LinkedHashSet<>();
    private final List<KnowledgeDocEntity> kbDocs = new ArrayList<>();
    private final List<String> uploadedAvatarUrisThisSession = new ArrayList<>();

    private final ActivityResultLauncher<String[]> avatarLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onAvatarPicked);

    private AgentFormFragmentBinding binding;
    private AgentStageAdapter stageAdapter;
    private AgentIntentAdapter intentAdapter;
    private AgentKbAdapter kbAdapter;
    private AgentAvatarOptionAdapter avatarAdapter;
    private AgentEntity draft;
    private long agentId;
    private int currentTab = TAB_BASIC;
    private String initialAvatarUri = "";
    private boolean savedSuccessfully;
    private boolean saving;
    private boolean skipDirtyCheck;
    private boolean flowDirtyByUser;
    private int pendingExistingLoads;
    private String initialSnapshot = "";

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = AgentFormFragmentBinding.inflate(inflater, container, false);
        WindowInsetsHelper.applyBottomInset(binding.getRoot());
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Bundle args = getArguments();
        agentId = args == null ? 0L : args.getLong(NavArgs.AGENT_ID, 0L);

        setupLists();
        wireTabs();
        wireBasicTab();
        wireVoiceTab();
        wireFlowTab();
        wireFooter();
        observeKnowledgeDocs();

        if (savedInstanceState != null) {
            currentTab = savedInstanceState.getInt("agent_tab", TAB_BASIC);
        }
        if (agentId > 0) {
            loadExisting(savedInstanceState);
        } else {
            initNewDraft(savedInstanceState);
        }
        showTab(currentTab);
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
                                "当前智能体还有未保存的配置，确定返回吗？",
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
        outState.putInt("agent_tab", currentTab);
        if (binding != null && draft != null) {
            syncDraftFromInputs();
            outState.putString("agent_name", draft.name);
            outState.putString("agent_short_name", draft.shortName);
            outState.putString("agent_scenario", draft.scenario);
            outState.putString("agent_opening", draft.openingText);
            outState.putString("agent_prompt", draft.systemPrompt);
            outState.putString("agent_avatar", draft.avatarUri);
        }
    }

    @Override
    public void onDestroyView() {
        if (!savedSuccessfully && !uploadedAvatarUrisThisSession.isEmpty() && getContext() != null) {
            final Context app = requireContext().getApplicationContext();
            final List<String> toDelete = new ArrayList<>(uploadedAvatarUrisThisSession);
            uploadedAvatarUrisThisSession.clear();
            com.huixin.outbound.util.AppExecutors.io().execute(() -> {
                List<AgentEntity> all = com.huixin.outbound.data.db.AppDatabase.get(app).agentDao().loadAll();
                for (String uri : toDelete) {
                    AgentFileHelper.deleteAvatarIfOwnedAndUnused(app, uri, all, 0L);
                }
            });
        }
        binding = null;
        stageAdapter = null;
        intentAdapter = null;
        kbAdapter = null;
        avatarAdapter = null;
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
        return agentId > 0 ? "编辑智能体" : "新建智能体";
    }

    // ---------------- 初始化 ----------------

    private void setupLists() {
        Context context = requireContext();
        avatarAdapter = new AgentAvatarOptionAdapter(BUILTIN_AVATARS, resourceName -> {
            if (draft == null) {
                return;
            }
            draft.avatarUri = resourceName;
            refreshAvatar();
            toast("已切换默认头像");
        });
        binding.tabBasic.agentAvatarList.setLayoutManager(
                new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false));
        binding.tabBasic.agentAvatarList.setAdapter(avatarAdapter);

        kbAdapter = new AgentKbAdapter(kbIds, (docId, checked) -> {
            if (checked) {
                kbIds.add(docId);
            } else {
                kbIds.remove(docId);
            }
            refreshKbCount();
            kbAdapter.notifyDataSetChanged();
        });
        binding.tabVoice.agentKbList.setLayoutManager(new LinearLayoutManager(context));
        binding.tabVoice.agentKbList.setAdapter(kbAdapter);

        stageAdapter = new AgentStageAdapter(new AgentStageAdapter.Listener() {
            @Override
            public void onMove(int index, int delta) {
                moveStage(index, delta);
            }

            @Override
            public void onEdit(int index) {
                openStageSheet(false, index);
            }

            @Override
            public void onDelete(int index) {
                deleteStage(index);
            }
        });
        binding.tabStage.agentStageList.setLayoutManager(new LinearLayoutManager(context));
        binding.tabStage.agentStageList.setAdapter(stageAdapter);

        intentAdapter = new AgentIntentAdapter(new AgentIntentAdapter.Listener() {
            @Override
            public void onToggle(int index, boolean enabled) {
                toast(enabled ? "意图已启用" : "意图已停用");
            }

            @Override
            public void onEdit(int index) {
                openIntentSheet(false, index);
            }

            @Override
            public void onDelete(int index) {
                deleteIntent(index);
            }
        });
        binding.tabStage.agentIntentList.setLayoutManager(new LinearLayoutManager(context));
        binding.tabStage.agentIntentList.setAdapter(intentAdapter);
    }

    private void wireTabs() {
        binding.agentTabBasic.setOnClickListener(v -> showTab(TAB_BASIC));
        binding.agentTabVoice.setOnClickListener(v -> showTab(TAB_VOICE));
        binding.agentTabFlow.setOnClickListener(v -> showTab(TAB_FLOW));
    }

    private void wireBasicTab() {
        binding.tabBasic.agentAvatarUpload.setOnClickListener(v -> avatarLauncher.launch(new String[]{"image/*"}));
        binding.tabBasic.agentAvatarReset.setOnClickListener(v -> {
            if (draft == null) {
                return;
            }
            draft.avatarUri = BUILTIN_AVATARS[0][0];
            refreshAvatar();
            toast("已恢复默认头像");
        });
        binding.tabBasic.agentRoleRow.setOnClickListener(v -> {
            if (draft == null) {
                return;
            }
            String[] options = getResources().getStringArray(R.array.agent_customer_role_options);
            ActionSheetPickerDialog.show(requireContext(), "选择客户角色", "决定 AI 的沟通对象假设",
                    ActionSheetPickerDialog.optionsOf(options), draft.customerRole, option -> {
                        draft.customerRole = option.value;
                        binding.tabBasic.agentRoleValue.setText(option.value);
                    });
        });
    }

    private void wireVoiceTab() {
        binding.tabVoice.agentVoiceRow.setOnClickListener(v -> {
            if (draft == null) {
                return;
            }
            com.huixin.outbound.ui.common.TtsVoicePicker.show(requireContext(), false,
                    draft.voiceId, value -> {
                        draft.voiceId = value;
                        updateVoiceBadge(value);
                    });
        });
        binding.tabVoice.agentDialectRow.setOnClickListener(v -> {
            if (draft == null) {
                return;
            }
            AgentOptionHelper.show(requireContext(), R.array.agent_dialect_options,
                    "选择语种 / 方言", "", draft.dialect, value -> {
                        draft.dialect = value;
                        binding.tabVoice.agentDialectValue.setText(value);
                    });
        });
        binding.tabVoice.agentBgAudioRow.setOnClickListener(v -> {
            if (draft == null) {
                return;
            }
            AgentOptionHelper.show(requireContext(), R.array.agent_bg_audio_options,
                    "选择背景环境音", "", draft.bgAudio, value -> {
                        draft.bgAudio = value;
                        binding.tabVoice.agentBgAudioValue.setText(value);
                    });
        });
        binding.tabVoice.agentInterruptRow.setOnClickListener(v -> {
            if (draft == null) {
                return;
            }
            AgentOptionHelper.show(requireContext(), R.array.agent_interrupt_options,
                    "设置打断灵敏度", "灵敏度过高可能打断客户正常表达", draft.interruptLevel, value -> {
                        draft.interruptLevel = value;
                        binding.tabVoice.agentInterruptValue.setText(value);
                    });
        });

        binding.tabVoice.agentBgVolumeSlider.setValueFrom(0f);
        binding.tabVoice.agentBgVolumeSlider.setValueTo(100f);
        binding.tabVoice.agentBgVolumeSlider.setStepSize(1f);
        binding.tabVoice.agentBgVolumeSlider.setValue(0f);
        binding.tabVoice.agentBgVolumeSlider.addOnChangeListener((slider, value, fromUser) -> {
            if (draft != null) {
                draft.bgVolume = (int) value;
            }
            binding.tabVoice.agentBgVolumeValue.setText((int) value + "%");
        });

        binding.tabVoice.agentOpening.addTextChangedListener(new CountWatcher(binding.tabVoice.agentOpeningCount));
        binding.tabVoice.agentPrompt.addTextChangedListener(new CountWatcher(binding.tabVoice.agentPromptCount));
    }

    private void wireFlowTab() {
        binding.tabStage.agentAddStage.setOnClickListener(v -> openStageSheet(true, -1));
        binding.tabStage.agentAddIntent.setOnClickListener(v -> openIntentSheet(true, -1));
    }

    private void wireFooter() {
        binding.agentSave.setOnClickListener(v -> save());
        binding.agentDelete.setOnClickListener(v -> confirmDelete());
    }

    private void observeKnowledgeDocs() {
        KnowledgeRepository.get(requireContext()).observeAllDocs().observe(getViewLifecycleOwner(), docs -> {
            kbDocs.clear();
            if (docs != null) {
                kbDocs.addAll(docs);
            }
            if (binding == null || kbAdapter == null) {
                return;
            }
            kbAdapter.submit(kbDocs);
            setVisible(binding.tabVoice.agentKbList, !kbDocs.isEmpty());
            setVisible(binding.tabVoice.agentKbEmpty, kbDocs.isEmpty());
            refreshKbCount();
        });
    }

    private void initNewDraft(@Nullable Bundle savedInstanceState) {
        AgentEntity agent = new AgentEntity();
        agent.enabled = true;
        agent.avatarUri = BUILTIN_AVATARS[0][0];
        agent.voiceId = defaultOption(R.array.agent_voice_options, "");
        agent.dialect = defaultOption(R.array.agent_dialect_options, "普通话");
        agent.bgAudio = defaultOption(R.array.agent_bg_audio_options, "无背景音");
        agent.bgVolume = 20;
        agent.interruptLevel = defaultInterruptLevel();
        agent.customerRole = defaultOption(R.array.agent_customer_role_options, "");
        draft = agent;
        restoreDraftTextOverrides(savedInstanceState);
        kbIds.clear();
        flow.clear();
        setVisible(binding.agentDelete, false);
        bindDraftToInputs();
        prefillSystemPrompt();
        AgentFlowTemplate.apply(requireContext(), flow, this::submitFlow);
    }

    private void loadExisting(@Nullable Bundle savedInstanceState) {
        Context context = requireContext();
        setVisible(binding.agentDelete, true);
        AgentRepository.get(context).loadById(agentId, new RepositoryCallback<AgentEntity>() {
            @Override
            public void onSuccess(AgentEntity result) {
                if (result == null) {
                    toast("智能体不存在");
                    if (nav() != null) {
                        nav().pop();
                    }
                    return;
                }
                draft = result;
                initialAvatarUri = result.avatarUri == null ? "" : result.avatarUri;
                restoreDraftTextOverrides(savedInstanceState);
                parseKbIds();
                bindDraftToInputs();
                pendingExistingLoads = 2;
                loadStages();
                loadIntents();
            }

            @Override
            public void onError(Throwable error) {
                toastError(error);
            }
        });
    }

    private void restoreDraftTextOverrides(@Nullable Bundle savedInstanceState) {
        if (savedInstanceState == null || draft == null) {
            return;
        }
        String name = savedInstanceState.getString("agent_name");
        if (name != null) draft.name = name;
        String shortName = savedInstanceState.getString("agent_short_name");
        if (shortName != null) draft.shortName = shortName;
        String scenario = savedInstanceState.getString("agent_scenario");
        if (scenario != null) draft.scenario = scenario;
        String opening = savedInstanceState.getString("agent_opening");
        if (opening != null) draft.openingText = opening;
        String prompt = savedInstanceState.getString("agent_prompt");
        if (prompt != null) draft.systemPrompt = prompt;
        String avatar = savedInstanceState.getString("agent_avatar");
        if (avatar != null && !avatar.isEmpty()) draft.avatarUri = avatar;
    }

    private void loadStages() {
        AgentRepository.get(requireContext()).loadStages(agentId, new RepositoryCallback<List<AgentStageEntity>>() {
            @Override
            public void onSuccess(List<AgentStageEntity> result) {
                flow.stages.clear();
                if (result != null) {
                    flow.stages.addAll(result);
                }
                flow.rebuildJumpTargets();
                submitFlow();
                markExistingLoadDone();
            }

            @Override
            public void onError(Throwable error) {
                toastError(error);
                markExistingLoadDone();
            }
        });
    }

    private void loadIntents() {
        AgentRepository.get(requireContext()).loadIntents(agentId,
                new RepositoryCallback<List<AgentGlobalIntentEntity>>() {
                    @Override
                    public void onSuccess(List<AgentGlobalIntentEntity> result) {
                        flow.intents.clear();
                        if (result != null) {
                            flow.intents.addAll(result);
                        }
                        flow.rebuildJumpTargets();
                        submitFlow();
                        markExistingLoadDone();
                    }

                    @Override
                    public void onError(Throwable error) {
                        toastError(error);
                        markExistingLoadDone();
                    }
                });
    }

    // ---------------- 表单绑定 ----------------

    private void bindDraftToInputs() {
        if (binding == null || draft == null) {
            return;
        }
        binding.tabBasic.agentName.setText(draft.name);
        binding.tabBasic.agentShortName.setText(draft.shortName);
        binding.tabBasic.agentScenario.setText(draft.scenario);
        binding.tabBasic.agentRoleValue.setText(draft.customerRole);
        binding.tabBasic.agentEnabledSwitch.setChecked(draft.enabled);
        updateVoiceBadge(draft.voiceId);
        binding.tabVoice.agentDialectValue.setText(draft.dialect);
        binding.tabVoice.agentBgAudioValue.setText(draft.bgAudio);
        binding.tabVoice.agentInterruptValue.setText(draft.interruptLevel);
        binding.tabVoice.agentBgVolumeSlider.setValue(clampVolume(draft.bgVolume));
        binding.tabVoice.agentBgVolumeValue.setText(clampVolume(draft.bgVolume) + "%");
        binding.tabVoice.agentOpening.setText(draft.openingText);
        binding.tabVoice.agentPrompt.setText(draft.systemPrompt);
        binding.tabVoice.agentWhisperPresets.setText(renderPresetLines(draft.whisperPresetsJson));
        updateTextCounts();
        refreshAvatar();
        if (kbAdapter != null) {
            kbAdapter.notifyDataSetChanged();
        }
        refreshKbCount();
    }

    private void updateVoiceBadge(String voiceId) {
        if (binding == null) {
            return;
        }
        binding.tabVoice.agentVoiceValue.setText(voiceId);
        String ttsModel = com.huixin.outbound.data.prefs.SecurePrefsManager.get(requireContext()).getTtsModel();
        binding.tabVoice.agentVoiceMeta.setText(
                com.huixin.outbound.service.ai.TtsVoiceCatalog.resolveVoiceProfile(voiceId, ttsModel).uiBadge());
    }

    private void refreshAvatar() {
        if (binding == null || draft == null) {
            return;
        }
        AgentAvatarLoader.load(binding.tabBasic.agentAvatarPreview, draft.avatarUri);
        if (avatarAdapter != null) {
            avatarAdapter.setSelected(draft.avatarUri);
        }
    }

    private void refreshKbCount() {
        if (binding != null) {
            binding.tabVoice.agentKbCount.setText("已选 " + kbIds.size() + " 份");
            boolean empty = kbIds.isEmpty();
            binding.tabVoice.agentKbHint.setVisibility(empty ? View.VISIBLE : View.GONE);
            binding.tabVoice.agentKbHint.setText("未挂载任何文档：通话中不会注入知识库内容，"
                    + "AI 遇到费用与政策问题将一律回复由区域经理确认");
        }
    }

    private void submitFlow() {
        if (binding == null || stageAdapter == null || intentAdapter == null) {
            return;
        }
        stageAdapter.submit(flow.stages);
        intentAdapter.submit(flow.intents);
        binding.tabStage.agentStageCount.setText("通话主线阶段（" + flow.stages.size() + "）");
        binding.tabStage.agentIntentCount.setText("全局意图分类路由（" + flow.intents.size() + "）");
    }

    private void showTab(int tab) {
        currentTab = tab;
        if (binding == null) {
            return;
        }
        setVisible(binding.tabBasic.getRoot(), tab == TAB_BASIC);
        setVisible(binding.tabVoice.getRoot(), tab == TAB_VOICE);
        setVisible(binding.tabStage.getRoot(), tab == TAB_FLOW);
        applyTabStyle(binding.agentTabBasic, tab == TAB_BASIC);
        applyTabStyle(binding.agentTabVoice, tab == TAB_VOICE);
        applyTabStyle(binding.agentTabFlow, tab == TAB_FLOW);
        hideKeyboard();
        binding.agentScroll.scrollTo(0, 0);
    }

    private void hideKeyboard() {
        if (binding == null) {
            return;
        }
        android.view.View focused = requireActivity().getCurrentFocus();
        if (focused != null) {
            focused.clearFocus();
        }
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) requireContext()
                        .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(binding.getRoot().getWindowToken(), 0);
        }
    }

    private void applyTabStyle(TextView view, boolean active) {
        view.setBackgroundResource(active ? R.drawable.bg_segmented_active : 0);
        view.setTextColor(requireContext().getColor(active ? R.color.ink_primary : R.color.ink_secondary));
        view.setTypeface(null, active ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
    }

    // ---------------- 头像 ----------------

    private void onAvatarPicked(Uri uri) {
        if (uri == null) {
            return;
        }
        AgentFileHelper.importAvatar(requireContext().getApplicationContext(), uri,
                new AgentFileHelper.OnAvatarImportedListener() {
                    @Override
                    public void onImported(String avatarUri) {
                        if (draft == null || binding == null) {
                            return;
                        }
                        uploadedAvatarUrisThisSession.add(avatarUri);
                        draft.avatarUri = avatarUri;
                        refreshAvatar();
                        toast("自定义头像已上传");
                    }

                    @Override
                    public void onFailed() {
                        toast("头像导入失败，请重试");
                    }
                });
    }

    private void prefillSystemPrompt() {
        AgentFileHelper.loadPromptTemplate(requireContext().getApplicationContext(), prompt -> {
            if (draft == null || binding == null || prompt.isEmpty() || !draft.systemPrompt.isEmpty()) {
                return;
            }
            draft.systemPrompt = prompt;
            binding.tabVoice.agentPrompt.setText(prompt);
            updateTextCounts();
        });
    }

    // ---------------- 阶段与意图 ----------------

    private void openStageSheet(boolean isNew, int index) {
        AgentStageEntity stage = isNew || index < 0 || index >= flow.stages.size()
                ? null : flow.stages.get(index);
        AgentStageSheet.show(requireContext(), isNew, stage, saved -> {
            if (isNew) {
                flow.stages.add(saved);
            }
            flow.renumber();
            flowDirtyByUser = true;
            submitFlow();
            toast("通话阶段已保存");
        });
    }

    private void moveStage(int index, int delta) {
        flow.moveStage(index, delta);
        flowDirtyByUser = true;
        submitFlow();
    }

    private void deleteStage(int index) {
        if (flow.hasIntentReferencing(index)) {
            toast("已有全局意图跳转到该阶段，请先修改对应意图路由");
            return;
        }
        if (!flow.deleteStage(index)) {
            if (index >= 0 && index < flow.stages.size()) {
                toast("至少保留 1 个通话阶段");
            }
            return;
        }
        flowDirtyByUser = true;
        submitFlow();
        toast("已移除阶段");
    }

    private void openIntentSheet(boolean isNew, int index) {
        AgentGlobalIntentEntity intent = isNew || index < 0 || index >= flow.intents.size()
                ? null : flow.intents.get(index);
        AgentStageEntity currentTarget = intent == null ? null : flow.jumpTargets.get(intent);
        AgentIntentSheet.show(requireContext(), isNew, intent, flow.stages, currentTarget,
                (saved, targetStage) -> {
                    if (isNew) {
                        flow.intents.add(saved);
                    }
                    if (targetStage == null) {
                        flow.jumpTargets.remove(saved);
                        saved.targetStageId = 0L;
                    } else {
                        flow.jumpTargets.put(saved, targetStage);
                    }
                    flowDirtyByUser = true;
                    submitFlow();
                    toast("意图路由已保存");
                });
    }

    private void deleteIntent(int index) {
        flow.deleteIntent(index);
        flowDirtyByUser = true;
        submitFlow();
        toast("已删除意图");
    }

    // ---------------- 保存与删除 ----------------

    private void syncDraftFromInputs() {
        if (binding == null || draft == null) {
            return;
        }
        draft.name = textOf(binding.tabBasic.agentName);
        draft.shortName = textOf(binding.tabBasic.agentShortName);
        draft.scenario = textOf(binding.tabBasic.agentScenario);
        draft.customerRole = binding.tabBasic.agentRoleValue.getText().toString().trim();
        draft.enabled = binding.tabBasic.agentEnabledSwitch.isChecked();
        draft.openingText = textOf(binding.tabVoice.agentOpening);
        draft.systemPrompt = textOf(binding.tabVoice.agentPrompt);
        draft.bgVolume = (int) binding.tabVoice.agentBgVolumeSlider.getValue();
        draft.whisperPresetsJson = com.huixin.outbound.util.JsonUtil.toJson(
                parsePresetLines(textOf(binding.tabVoice.agentWhisperPresets)));
    }

    /** 把「每行一条」的文本解析为预设数组（去空行、去重）。 */
    private static List<String> parsePresetLines(String text) {
        List<String> result = new ArrayList<>();
        if (text == null) {
            return result;
        }
        for (String line : text.split("\\r?\\n")) {
            String value = line.trim();
            if (!value.isEmpty() && !result.contains(value)) {
                result.add(value);
            }
        }
        return result;
    }

    /** 把预设数组渲染为「每行一条」的文本。 */
    private static String renderPresetLines(String json) {
        List<String> values = com.huixin.outbound.util.JsonUtil.toStringList(json);
        StringBuilder builder = new StringBuilder();
        for (String value : values) {
            if (value == null || value.trim().isEmpty()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(value.trim());
        }
        return builder.toString();
    }

    private void save() {
        if (draft == null || saving) {
            return;
        }
        syncDraftFromInputs();
        if (draft.name.isEmpty()) {
            toast("请输入智能体名称");
            showTab(TAB_BASIC);
            return;
        }
        if (draft.shortName.isEmpty()) {
            toast("请输入智能体简称");
            showTab(TAB_BASIC);
            return;
        }
        if (flow.stages.isEmpty()) {
            toast("请至少保留 1 个通话主线阶段");
            showTab(TAB_FLOW);
            return;
        }
        for (AgentGlobalIntentEntity intent : flow.intents) {
            if (AgentGlobalIntentEntity.ACTION_JUMP_STAGE.equals(intent.actionType)
                    && flow.indexOfStage(flow.jumpTargets.get(intent)) < 0) {
                toast("意图「" + intent.intentName + "」的跳转目标阶段无效，请重新选择");
                showTab(TAB_FLOW);
                return;
            }
        }
        List<String> kbIdStrings = new ArrayList<>();
        for (Long id : kbIds) {
            kbIdStrings.add(String.valueOf(id));
        }
        draft.kbIdsJson = JsonUtil.fromStringList(kbIdStrings);

        setSaving(true);
        Context context = requireContext();
        AgentRepository.get(context).saveWithFlow(draft, flow.stages, flow.intents, flow.jumpTargets,
                new RepositoryCallback<Long>() {
                    @Override
                    public void onSuccess(Long result) {
                        savedSuccessfully = true;
                        final long savedAgentId = result != null ? result : agentId;
                        final String currentAvatar = draft.avatarUri == null ? "" : draft.avatarUri;
                        final String prevAvatar = initialAvatarUri;
                        final List<String> unusedUploads = new ArrayList<>();
                        for (String u : uploadedAvatarUrisThisSession) {
                            if (!currentAvatar.equals(u)) {
                                unusedUploads.add(u);
                            }
                        }
                        if (!prevAvatar.isEmpty() && !prevAvatar.equals(currentAvatar)) {
                            unusedUploads.add(prevAvatar);
                        }
                        if (!unusedUploads.isEmpty() && getContext() != null) {
                            final Context app = requireContext().getApplicationContext();
                            com.huixin.outbound.util.AppExecutors.io().execute(() -> {
                                List<AgentEntity> all = com.huixin.outbound.data.db.AppDatabase.get(app).agentDao().loadAll();
                                for (String u : unusedUploads) {
                                    AgentFileHelper.deleteAvatarIfOwnedAndUnused(app, u, all, savedAgentId);
                                }
                            });
                        }
                        if (result != null) {
                            agentId = result;
                            draft.id = result;
                        }
                        setSaving(false);
                        toast("智能体已保存");
                        if (nav() != null) {
                            nav().pop();
                        }
                    }

                    @Override
                    public void onError(Throwable error) {
                        setSaving(false);
                        toastError(error);
                    }
                });
    }

    private void confirmDelete() {
        if (draft == null || agentId <= 0) {
            return;
        }
        com.huixin.outbound.service.call.CallSession.Snapshot snapshot =
                com.huixin.outbound.service.call.CallSession.get().current();
        if (snapshot.isActive() && snapshot.agentId == agentId) {
            toast("当前通话正在使用该智能体，请结束通话后再删除");
            return;
        }
        Context context = requireContext();
        ConfirmDialog.showDanger(context, "删除智能体", "确定要删除「" + draft.name + "」吗？", () -> {
                final String oldAvatar = draft.avatarUri;
                AgentRepository.get(context).delete(agentId, new RepositoryCallback<Boolean>() {
                    @Override
                    public void onSuccess(Boolean result) {
                        savedSuccessfully = true;
                        if (oldAvatar != null && oldAvatar.startsWith("file://")) {
                            final Context app = context.getApplicationContext();
                            com.huixin.outbound.util.AppExecutors.io().execute(() -> {
                                List<AgentEntity> all = com.huixin.outbound.data.db.AppDatabase.get(app).agentDao().loadAll();
                                AgentFileHelper.deleteAvatarIfOwnedAndUnused(app, oldAvatar, all, agentId);
                            });
                        }
                        toast("已删除");
                        if (nav() != null) {
                            nav().pop();
                        }
                    }

                    @Override
                    public void onError(Throwable error) {
                        toastError(error);
                    }
                });
        });
    }

    private void setSaving(boolean value) {
        saving = value;
        if (binding == null) {
            return;
        }
        binding.agentSave.setEnabled(!value);
        binding.agentSave.setBackgroundResource(value
                ? R.drawable.bg_btn_primary_disabled_pill : R.drawable.bg_btn_primary_pill);
        binding.agentSave.setText(value ? "保存中…" : "保存智能体");
    }

    // ---------------- 工具 ----------------

    private void parseKbIds() {
        kbIds.clear();
        for (String raw : JsonUtil.toStringList(draft.kbIdsJson)) {
            try {
                long id = Long.parseLong(raw.trim());
                if (id > 0) {
                    kbIds.add(id);
                }
            } catch (NumberFormatException error) {
                Logger.w(TAG, "知识库 id 解析失败: " + raw);
            }
        }
    }

    private String defaultOption(int arrayRes, String preferred) {
        return AgentOptionHelper.defaultOption(getResources(), arrayRes, preferred);
    }

    private String defaultInterruptLevel() {
        return AgentOptionHelper.defaultInterruptLevel(getResources());
    }

    private static float clampVolume(int volume) {
        return Math.max(0, Math.min(100, volume));
    }

    private static String textOf(EditText input) {
        return input.getText() == null ? "" : input.getText().toString().trim();
    }

    private void updateTextCounts() {
        if (binding == null) {
            return;
        }
        binding.tabVoice.agentOpeningCount.setText(binding.tabVoice.agentOpening.length() + " 字");
        binding.tabVoice.agentPromptCount.setText(binding.tabVoice.agentPrompt.length() + " 字");
    }

    private void markExistingLoadDone() {
        if (pendingExistingLoads > 0) {
            pendingExistingLoads--;
            if (pendingExistingLoads == 0 && binding != null && draft != null) {
                initialSnapshot = currentSnapshot();
            }
        }
    }

    private boolean hasUnsavedChanges() {
        if (binding == null || draft == null) {
            return false;
        }
        if (flowDirtyByUser) {
            return true;
        }
        if (agentId <= 0) {
            return !textOf(binding.tabBasic.agentName).isEmpty()
                    || !textOf(binding.tabBasic.agentShortName).isEmpty()
                    || !textOf(binding.tabBasic.agentScenario).isEmpty()
                    || !textOf(binding.tabVoice.agentOpening).isEmpty()
                    || !textOf(binding.tabVoice.agentWhisperPresets).isEmpty()
                    || !kbIds.isEmpty()
                    || !BUILTIN_AVATARS[0][0].equals(draft.avatarUri == null ? "" : draft.avatarUri);
        }
        return !initialSnapshot.isEmpty() && !initialSnapshot.equals(currentSnapshot());
    }

    private String currentSnapshot() {
        List<Long> sortedKb = new ArrayList<>(kbIds);
        java.util.Collections.sort(sortedKb);
        return "n=" + textOf(binding.tabBasic.agentName)
                + "|sn=" + textOf(binding.tabBasic.agentShortName)
                + "|sc=" + textOf(binding.tabBasic.agentScenario)
                + "|role=" + binding.tabBasic.agentRoleValue.getText()
                + "|en=" + binding.tabBasic.agentEnabledSwitch.isChecked()
                + "|av=" + (draft.avatarUri == null ? "" : draft.avatarUri)
                + "|v=" + (draft.voiceId == null ? "" : draft.voiceId)
                + "|d=" + (draft.dialect == null ? "" : draft.dialect)
                + "|bg=" + (draft.bgAudio == null ? "" : draft.bgAudio)
                + "|vol=" + (int) binding.tabVoice.agentBgVolumeSlider.getValue()
                + "|il=" + (draft.interruptLevel == null ? "" : draft.interruptLevel)
                + "|op=" + textOf(binding.tabVoice.agentOpening)
                + "|pr=" + textOf(binding.tabVoice.agentPrompt)
                + "|wp=" + textOf(binding.tabVoice.agentWhisperPresets)
                + "|kb=" + sortedKb;
    }
}
