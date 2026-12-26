package com.huixin.outbound.ui.dialer;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.databinding.DialFragmentDialerBinding;
import com.huixin.outbound.databinding.DialItemRecentNumberBinding;
import com.huixin.outbound.hardware.hfp.HfpBridgeController;
import com.huixin.outbound.service.call.CallController;
import com.huixin.outbound.service.call.CallSession;
import com.huixin.outbound.service.call.DialPreflight;
import com.huixin.outbound.service.call.TranscriptLine;
import com.huixin.outbound.ui.agents.AgentAvatarLoader;
import com.huixin.outbound.ui.common.ActionSheetPickerDialog;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.common.ConfirmDialog;
import com.huixin.outbound.ui.main.MainNavigator;
import com.huixin.outbound.ui.workbench.MarkerLabels;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 外呼（Tab 2）：空闲态为拨号盘，通话态为实况通话工作台，状态由 {@link CallSession} 驱动。
 */
public class DialerFragment extends BaseFragment {

    private static final int MAX_DIGITS = 15;
    private static final int RECENT_LIMIT = 6;
    private static final long TIMER_INTERVAL_MS = 1000L;
    private static final long TRANSCRIPT_INTERVAL_MS = 500L;

    private DialFragmentDialerBinding binding;
    private LiveTranscriptAdapter transcriptAdapter;

    private long selectedCustomerId;
    private String selectedCustomerName = "";
    private String selectedCustomerPhone = "";
    private long selectedAgentId;
    private String selectedAgentName = "";
    private String selectedAgentAvatar = "";
    private final List<AgentEntity> agents = new ArrayList<>();
    private final LiveStagePills stagePills = new LiveStagePills();
    private int lastTranscriptSize;
    private boolean dialPending;
    private final LiveTagBinder tagBinder = new LiveTagBinder();

    private final Handler timerHandler = new Handler(Looper.getMainLooper());
    private final Handler transcriptHandler = new Handler(Looper.getMainLooper());

    private final Runnable timerRunnable = new Runnable() {
        @Override
        public void run() {
            updateTimer();
            timerHandler.postDelayed(this, TIMER_INTERVAL_MS);
        }
    };

    private final Runnable transcriptRunnable = new Runnable() {
        @Override
        public void run() {
            refreshTranscript();
            transcriptHandler.postDelayed(this, TRANSCRIPT_INTERVAL_MS);
        }
    };

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = DialFragmentDialerBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Context context = requireContext();

        buildDialPad();

        LinearLayoutManager transcriptManager = new LinearLayoutManager(context);
        transcriptManager.setStackFromEnd(true);
        binding.liveTranscriptList.setLayoutManager(transcriptManager);
        transcriptAdapter = new LiveTranscriptAdapter();
        binding.liveTranscriptList.setAdapter(transcriptAdapter);

        binding.dialHfpCard.setOnClickListener(v -> {
            MainNavigator navigator = nav();
            if (navigator != null) {
                navigator.openHfpPairingDialog();
            }
        });
        binding.dialAgentCard.setOnClickListener(v -> showAgentPicker());
        binding.dialAgentSwitch.setOnClickListener(v -> showAgentPicker());
        binding.dialPickCustomer.setOnClickListener(v -> CustomerPickerSheet.show(requireContext(),
                this::applyCustomer));
        binding.dialClearBtn.setOnClickListener(v -> {
            binding.dialNumberInput.setText("");
            clearCustomer();
        });
        binding.dialBackspaceBtn.setOnClickListener(v -> backspaceDigit());
        binding.dialCallBtn.setOnClickListener(v -> startCall());
        binding.dialNumberInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                // 无需处理
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                // 无需处理
            }

            @Override
            public void afterTextChanged(Editable editable) {
                String text = editable == null ? "" : editable.toString();
                setVisible(binding.dialBackspaceBtn, !text.isEmpty());
                setVisible(binding.dialClearBtn, !text.isEmpty());
                if (selectedCustomerId > 0
                        && !PhoneUtil.normalize(text).equals(PhoneUtil.normalize(selectedCustomerPhone))) {
                    clearCustomer();
                }
                updateDialButtonState();
            }
        });

        binding.liveWhisperBtn.setOnClickListener(v -> {
            long agentId = CallSession.get().current().agentId;
            if (agentId <= 0) {
                agentId = selectedAgentId;
            }
            WhisperLauncher.show(requireContext(), agentId, text -> {
                CallController.get().sendWhisper(text);
                toast("耳语已注入下一轮 AI 回复");
            });
        });
        binding.liveWhisperSend.setOnClickListener(v -> sendInlineWhisper());
        binding.liveWhisperInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) {
                sendInlineWhisper();
                return true;
            }
            return false;
        });
        binding.liveMetricsPanel.liveMetricsToggle.setOnClickListener(v -> {
            boolean show = binding.liveMetricsPanel.liveMetricsGrid.getVisibility() != View.VISIBLE;
            binding.liveMetricsPanel.liveMetricsGrid.setVisibility(show ? View.VISIBLE : View.GONE);
            binding.liveMetricsPanel.liveMetricsChevron.setImageResource(
                    show ? R.drawable.ic_chevron_up : R.drawable.ic_chevron_down);
        });
        binding.liveTakeoverBtn.setOnClickListener(v -> toggleTakeover());
        binding.liveMuteBtn.setOnClickListener(v -> toggleMute());
        binding.liveHangupBtn.setOnClickListener(v -> confirmHangup());

        observeState();
        loadAgents();
        loadRecentNumbers();
        if (savedInstanceState != null) {
            selectedAgentId = savedInstanceState.getLong("dial_agent_id", selectedAgentId);
            long savedCid = savedInstanceState.getLong("dial_customer_id", 0L);
            String savedName = savedInstanceState.getString("dial_customer_name", "");
            String savedCPhone = savedInstanceState.getString("dial_customer_phone", "");
            String savedInputPhone = savedInstanceState.getString("dial_input_phone", "");
            String savedNote = savedInstanceState.getString("dial_note", "");
            if (!CallSession.get().current().isActive()) {
                if (savedCid > 0L) {
                    prefillCustomer(savedCid, savedName, savedCPhone);
                } else if (!savedInputPhone.isEmpty()) {
                    binding.dialNumberInput.setText(savedInputPhone);
                }
                if (!savedNote.isEmpty()) {
                    binding.dialNoteInput.setText(savedNote);
                }
            }
        }
        updateDialButtonState();
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putLong("dial_agent_id", selectedAgentId);
        outState.putLong("dial_customer_id", selectedCustomerId);
        outState.putString("dial_customer_name", selectedCustomerName);
        outState.putString("dial_customer_phone", selectedCustomerPhone);
        if (binding != null) {
            outState.putString("dial_input_phone", binding.dialNumberInput.getText() == null
                    ? "" : binding.dialNumberInput.getText().toString());
            outState.putString("dial_note", binding.dialNoteInput.getText() == null
                    ? "" : binding.dialNoteInput.getText().toString());
        }
    }

    /**
     * 预填客户与号码（供工作台「体验拨打」等入口调用）。
     * 只预填不自动起呼，避免误拨；必须先同步 selectedCustomerPhone，防止 setText 触发 afterTextChanged 把客户清零。
     */
    public void prefillCustomer(long customerId, String customerName, String phone) {
        if (binding == null) {
            return;
        }
        selectedCustomerId = customerId;
        selectedCustomerName = customerName == null ? "" : customerName;
        selectedCustomerPhone = phone == null ? "" : PhoneUtil.normalize(phone);
        binding.dialCustomerText.setText(selectedCustomerId > 0 ? "已选客户：" + selectedCustomerName : "未选择客户（可直接输入号码）");
        if (phone != null && !phone.trim().isEmpty()) {
            binding.dialNumberInput.setText(phone.trim());
            binding.dialNumberInput.setSelection(binding.dialNumberInput.getText().length());
        } else {
            binding.dialNumberInput.setText("");
        }
        updateDialButtonState();
    }

    @Override
    public void onDestroyView() {
        stopTimers();
        binding = null;
        transcriptAdapter = null;
        super.onDestroyView();
    }

    @Override
    public String pageTitle() {
        return CallSession.get().current().isActive() ? "通话实况" : "电话拨打";
    }

    @Override
    public String pageSubtitle() {
        CallSession.Snapshot snapshot = CallSession.get().current();
        if (!snapshot.isActive()) {
            return "蓝牙 HFP 与本机双模外呼";
        }
        return snapshot.humanTakeover ? "人工接管中" : "AI 自动托管";
    }

    // ---------------- 状态订阅 ----------------

    private void observeState() {
        Context context = requireContext();
        CallSession.get().observe().observe(getViewLifecycleOwner(), snapshot -> {
            if (binding == null || snapshot == null) {
                return;
            }
            boolean active = snapshot.isActive();
            setVisible(binding.dialIdleRoot, !active);
            setVisible(binding.dialLiveRoot, active);
            if (active) {
                bindLive(snapshot);
                startTimers();
            } else {
                onCallEnded();
            }
            updateDialButtonState();
        });

        HfpBridgeController.get(context).observeState().observe(getViewLifecycleOwner(), state -> {
            if (binding == null) {
                return;
            }
            bindHfp(state);
        });

        CallSession.get().observeMetrics().observe(getViewLifecycleOwner(), metrics -> {
            if (binding == null || metrics == null || metrics.length < 3) {
                return;
            }
            String asrText = metrics[0] > 0 ? metrics[0] + " ms" : "--";
            String llmText = metrics[1] > 0 ? metrics[1] + " ms" : "--";
            String ttsText = metrics[2] > 0 ? metrics[2] + " ms" : "--";
            binding.liveMetricsPanel.liveRunDetail.setText("通话运行详情：ASR " + asrText + " · LLM " + llmText + " · TTS " + ttsText);
            binding.liveMetricsPanel.liveAsrMetric.setText(asrText);
            binding.liveMetricsPanel.liveLlmMetric.setText(llmText);
            binding.liveMetricsPanel.liveTtsMetric.setText(ttsText);
        });

        CallSession.get().observeTranscript().observe(getViewLifecycleOwner(), lines -> {
            if (binding == null || lines == null) {
                return;
            }
            transcriptAdapter.submit(lines);
            setVisible(binding.liveTranscriptEmpty, lines.isEmpty());
            setVisible(binding.liveTranscriptList, !lines.isEmpty());
            if (!lines.isEmpty()) {
                binding.liveTranscriptList.scrollToPosition(lines.size() - 1);
            }
            bindExtractedTags(lines);
        });
    }

    private void bindHfp(HfpBridgeController.State state) {
        boolean connected = state != null && state.hfpConnected;
        boolean adapterReady = state != null && state.adapterReady();
        int usbState = com.huixin.outbound.hardware.hfp.UsbBtDongleManager
                .getInstance(requireContext()).getState();
        boolean usbWaitAuth = usbState == com.huixin.outbound.hardware.hfp.UsbBtDongleManager.STATE_PERMISSION_REQUIRED
                || usbState == com.huixin.outbound.hardware.hfp.UsbBtDongleManager.STATE_PERMISSION_DENIED;
        String label = connected ? "HFP 已连接"
                : (adapterReady ? "适配器就绪 · 去连接手机"
                : (usbWaitAuth ? "USB 待授权 · 去授权" : "HFP 未连接 · 去连接"));
        binding.dialHfpTitle.setText(label);
        binding.dialHfpCard.setBackgroundResource(
                connected ? R.drawable.bg_chip_green : R.drawable.bg_chip_neutral);
        binding.dialHfpIcon.setBackgroundResource(connected
                ? R.drawable.bg_circle_green : R.drawable.bg_circle_orange);
        updateDialButtonState();
    }

    // ---------------- 外呼智能体 ----------------

    private void loadAgents() {
        Context context = getContext();
        if (context == null) {
            return;
        }
        long savedId = com.huixin.outbound.data.prefs.SecurePrefsManager.get(context).getSelectedAgentId();
        if (selectedAgentId <= 0 && savedId > 0) {
            selectedAgentId = savedId;
        }
        AgentRepository.get(context).observeAll().observe(getViewLifecycleOwner(), result -> {
            agents.clear();
            if (result != null) {
                agents.addAll(result);
            }
            syncSelectedAgent(context);
            bindAgentCard();
        });
    }

    private void syncSelectedAgent(Context context) {
        AgentEntity chosen = null;
        if (selectedAgentId > 0) {
            for (AgentEntity agent : agents) {
                if (agent != null && agent.id == selectedAgentId && agent.enabled) {
                    chosen = agent;
                    break;
                }
            }
        }
        if (chosen == null) {
            for (AgentEntity agent : agents) {
                if (agent != null && agent.enabled) {
                    chosen = agent;
                    break;
                }
            }
        }
        if (chosen != null) {
            applyAgent(chosen);
            com.huixin.outbound.data.prefs.SecurePrefsManager.get(context).setSelectedAgentId(chosen.id);
        } else {
            selectedAgentId = 0L;
            selectedAgentName = "";
            selectedAgentAvatar = "";
        }
    }

    private void applyAgent(AgentEntity agent) {
        if (agent == null) {
            return;
        }
        selectedAgentId = agent.id;
        selectedAgentName = agent.name == null ? "" : agent.name;
        selectedAgentAvatar = agent.avatarUri == null ? "" : agent.avatarUri;
    }

    private void bindAgentCard() {
        if (binding == null) {
            return;
        }
        binding.dialAgentName.setText(selectedAgentName.isEmpty() ? "暂无可用智能体" : selectedAgentName);
        AgentAvatarLoader.load(binding.dialAgentAvatar, selectedAgentAvatar);
        binding.dialAgentSwitch.setEnabled(!agents.isEmpty());
        binding.dialAgentSwitch.setAlpha(agents.isEmpty() ? 0.4f : 1f);
    }

    private void showAgentPicker() {
        List<ActionSheetPickerDialog.Option> options = new ArrayList<>();
        for (AgentEntity agent : agents) {
            if (agent == null || !agent.enabled) {
                continue;
            }
            String desc = (agent.scenario == null ? "" : agent.scenario)
                    + " · " + (agent.dialect == null ? "" : agent.dialect);
            options.add(new ActionSheetPickerDialog.Option(String.valueOf(agent.id), agent.name,
                    desc, true));
        }
        if (options.isEmpty()) {
            toast("请先在智能体页启用至少一位顾问");
            return;
        }
        ActionSheetPickerDialog.show(requireContext(), "切换拨打智能体",
                "选择本次执行拨号与对话的 AI 顾问", options, String.valueOf(selectedAgentId), option -> {
                    long id;
                    try {
                        id = Long.parseLong(option.value);
                    } catch (NumberFormatException error) {
                        return;
                    }
                    for (AgentEntity agent : agents) {
                        if (agent != null && agent.id == id) {
                            applyAgent(agent);
                            com.huixin.outbound.data.prefs.SecurePrefsManager.get(requireContext())
                                    .setSelectedAgentId(agent.id);
                            bindAgentCard();
                            toast("已切换拨打智能体");
                            return;
                        }
                    }
                });
    }

    // ---------------- 拨号盘 ----------------

    private void buildDialPad() {
        DialPadBuilder.build(binding.dialPadContainer, this::appendDigit);
    }

    private void appendDigit(String digit) {
        if (binding == null) {
            return;
        }
        String current = binding.dialNumberInput.getText() == null
                ? "" : binding.dialNumberInput.getText().toString();
        if (current.length() >= MAX_DIGITS) {
            toast("号码长度已达上限");
            return;
        }
        binding.dialNumberInput.setText(current + digit);
        binding.dialNumberInput.setSelection(binding.dialNumberInput.getText().length());
    }

    /** 退格：删除最后一位（长按由系统输入法处理，这里只管点击）。 */
    private void backspaceDigit() {
        if (binding == null) {
            return;
        }
        String current = binding.dialNumberInput.getText() == null
                ? "" : binding.dialNumberInput.getText().toString();
        if (current.isEmpty()) {
            return;
        }
        String next = current.substring(0, current.length() - 1);
        binding.dialNumberInput.setText(next);
        binding.dialNumberInput.setSelection(next.length());
    }

    private void applyCustomer(CustomerEntity customer) {
        if (binding == null || customer == null) {
            return;
        }
        selectedCustomerId = customer.id;
        selectedCustomerName = customer.name == null ? "" : customer.name;
        selectedCustomerPhone = customer.phone == null ? "" : customer.phone;
        binding.dialCustomerText.setText("已选客户：" + selectedCustomerName);
        binding.dialNumberInput.setText(selectedCustomerPhone);
        binding.dialNumberInput.setSelection(binding.dialNumberInput.getText().length());
    }

    private void clearCustomer() {
        selectedCustomerId = 0L;
        selectedCustomerName = "";
        selectedCustomerPhone = "";
        if (binding != null) {
            binding.dialCustomerText.setText("输入或选择号码");
        }
    }

    /**
     * 刷新拨号按钮：按钮文案与下方提示直接反映「这一通会走哪条链路」。
     *
     * <p>HFP 已连接 → AI 模式（AI 对话 + 录音）；未连接 → 系统直拨（本机 SIM，无 AI 与录音）；
     * 号码无效 / 通话中 / HFP 已连接但 AI 未配置 → 置灰并给出原因。
     */
    private void updateDialButtonState() {
        if (binding == null) {
            return;
        }
        String raw = binding.dialNumberInput.getText() == null
                ? "" : binding.dialNumberInput.getText().toString();
        String digits = PhoneUtil.normalize(raw);
        boolean inCall = CallSession.get().current().isActive();
        DialPreflight.Result preflight = DialPreflight.manual(requireContext(), digits);

        boolean systemMode = preflight.mode == DialPreflight.Mode.SYSTEM;
        boolean enabled = !digits.isEmpty() && !inCall && !dialPending && preflight.canDial();
        binding.dialCallBtn.setEnabled(enabled);
        binding.dialCallBtn.setBackgroundResource(enabled
                ? (systemMode ? R.drawable.bg_btn_neutral_pill : R.drawable.bg_btn_primary_pill)
                : R.drawable.bg_btn_primary_disabled_pill);
        binding.dialCallBtn.setAlpha(enabled ? 1f : 0.6f);
        binding.dialCallBtn.setText(systemMode ? "系统直拨（本机号码）" : "发起 AI 智能拨打");
        int contentColor = requireContext().getColor(systemMode
                ? R.color.neutral_action_text : R.color.ink_on_brand);
        binding.dialCallBtn.setTextColor(contentColor);

        String hint;
        if (inCall) {
            hint = "当前已有通话进行中";
        } else if (digits.isEmpty()) {
            hint = "请输入号码或选择客户";
        } else if (preflight.mode == DialPreflight.Mode.BLOCKED || systemMode) {
            hint = preflight.message;
        } else {
            hint = "";
        }
        binding.dialCallHint.setText(hint);
        binding.dialCallHint.setVisibility(hint.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void startCall() {
        if (binding == null || dialPending) {
            return;
        }
        String raw = binding.dialNumberInput.getText() == null
                ? "" : binding.dialNumberInput.getText().toString();
        String phone = PhoneUtil.normalize(raw);
        if (phone.isEmpty()) {
            toast("请先输入拨打号码");
            return;
        }
        String note = binding.dialNoteInput.getText() == null
                ? "" : binding.dialNoteInput.getText().toString().trim();
        dialPending = true;
        updateDialButtonState();
        OutboundDialHelper.dialWithAgent(requireContext(), selectedAgentId, selectedCustomerId,
                selectedCustomerName, phone, note, (success, message) -> {
                    dialPending = false;
                    updateDialButtonState();
                    // 系统直拨成功时带上回执文案（无 AI 与录音）；AI 模式成功时 message 为空
                    if (success && (message == null || message.isEmpty())) {
                        return;
                    }
                    MainNavigator navigator = nav();
                    if (navigator != null) {
                        navigator.showToast(message);
                    } else {
                        toast(message);
                    }
                });
    }

    private void loadRecentNumbers() {
        Context context = getContext();
        if (context == null || binding == null) {
            return;
        }
        CallRepository.get(context).loadRecentRecords(RECENT_LIMIT,
                new RepositoryCallback<List<CallRecordEntity>>() {
                    @Override
                    public void onSuccess(List<CallRecordEntity> records) {
                        if (binding == null) {
                            return;
                        }
                        binding.dialRecentRow.removeAllViews();
                        List<CallRecordEntity> data = records == null ? new ArrayList<>() : records;
                        for (CallRecordEntity record : data) {
                            if (record == null || record.phone.isEmpty()) {
                                continue;
                            }
                            DialItemRecentNumberBinding chip = DialItemRecentNumberBinding.inflate(
                                    LayoutInflater.from(requireContext()), binding.dialRecentRow, false);
                            chip.recentNumberChip.setText(TextUtils.isEmpty(record.customerName)
                                    ? PhoneUtil.mask(record.phone) : record.customerName);
                            chip.recentNumberChip.setOnClickListener(v -> {
                                selectedCustomerId = record.customerId;
                                selectedCustomerName = record.customerName;
                                selectedCustomerPhone = PhoneUtil.normalize(record.phone);
                                binding.dialCustomerText.setText(TextUtils.isEmpty(record.customerName)
                                        ? "输入或选择号码" : "已选客户：" + record.customerName);
                                binding.dialNumberInput.setText(record.phone);
                                binding.dialNumberInput.setSelection(
                                        binding.dialNumberInput.getText().length());
                            });
                            binding.dialRecentRow.addView(chip.getRoot());
                        }
                        setVisible(binding.dialRecentContainer, !data.isEmpty());
                    }

                    @Override
                    public void onError(Throwable error) {
                        if (binding != null) {
                            setVisible(binding.dialRecentContainer, false);
                        }
                    }
                });
    }

    // ---------------- 实况通话 ----------------

    /** 按当前智能体的真实阶段数重建阶段胶囊（1~4 个），避免出现永远点不亮的「阶段 N」占位。 */
    private void bindLive(CallSession.Snapshot snapshot) {
        binding.liveCustomerName.setText(snapshot.customerName.isEmpty()
                ? PhoneUtil.mask(snapshot.phone) : snapshot.customerName);
        boolean takeover = snapshot.humanTakeover;
        binding.liveModeChip.setText(takeover ? "人工接管" : "AI 托管");
        binding.liveModeChip.setBackgroundResource(takeover
                ? R.drawable.bg_chip_amber : R.drawable.bg_chip_green);
        binding.liveModeChip.setTextColor(requireContext().getColor(takeover
                ? R.color.semantic_amber : R.color.semantic_green));

        String meta = PhoneUtil.mask(snapshot.phone);
        if (!snapshot.agentName.isEmpty()) {
            meta = meta + " · " + snapshot.agentName;
        }
        binding.livePhone.setText(meta);
        AgentAvatarLoader.load(binding.liveAgentAvatar, snapshot.agentAvatar);

        binding.liveTakeoverBtn.setText(takeover ? "交回AI" : "人工接管");
        binding.liveTakeoverBtn.setBackgroundResource(takeover
                ? R.drawable.bg_chip_brand : R.drawable.bg_chip_amber);
        binding.liveTakeoverBtn.setTextColor(requireContext().getColor(takeover
                ? R.color.brand_primary : R.color.semantic_amber));

        binding.liveMuteBtn.setText(snapshot.muted ? "已静音" : "静音");
        binding.liveMuteBtn.setBackgroundResource(snapshot.muted
                ? R.drawable.bg_pill_dark : R.drawable.bg_btn_neutral_pill);
        binding.liveMuteBtn.setTextColor(requireContext().getColor(snapshot.muted
                ? R.color.ink_on_brand : R.color.neutral_action_text));

        if (snapshot.intentBanner.isEmpty()) {
            binding.liveIntentBanner.setVisibility(View.GONE);
        } else {
            binding.liveIntentBanner.setVisibility(View.VISIBLE);
            binding.liveIntentBanner.setText(snapshot.intentBanner);
        }
        boolean recEnabled = com.huixin.outbound.data.prefs.SecurePrefsManager
                .get(requireContext()).isAutoSaveRecordingEnabled();
        binding.liveTranscriptTitle.setText(recEnabled ? "实时对话转写（自动录音中）" : "实时对话转写（未开启录音）");

        binding.liveWave.setSpeaking(snapshot.aiSpeaking || snapshot.customerSpeaking);
        binding.liveSpeakingText.setText(speakingText(snapshot));

        stagePills.ensureNames(requireContext(), snapshot.agentId, this::refreshStagePills);
        refreshStagePills();
        updateTimer();
        refreshTranscript();
    }

    private String speakingText(CallSession.Snapshot snapshot) {
        switch (snapshot.state) {
            case CallSession.STATE_DIALING:
                return "正在拨号…";
            case CallSession.STATE_RINGING:
                return "对方振铃中…";
            case CallSession.STATE_CONNECTED:
                if (snapshot.aiSpeaking) {
                    return "AI 播报中";
                }
                if (snapshot.customerSpeaking) {
                    return "客户说话中";
                }
                return snapshot.humanTakeover ? "人工通话中" : "AI 自动托管中";
            case CallSession.STATE_ENDING:
                return "正在挂断…";
            default:
                return snapshot.statusText;
        }
    }

    /** 重建并渲染阶段胶囊（阶段名称异步加载完成后也会回调这里）。 */
    private void refreshStagePills() {
        if (binding == null) {
            return;
        }
        stagePills.rebuild(requireContext(), binding.liveStageRow, Math.max(1, stagePills.nameCount()));
        stagePills.update(requireContext(), binding.liveStageRow, binding.liveStageName,
                CallSession.get().current());
    }

    private void updateTimer() {
        if (binding == null) {
            return;
        }
        CallSession.Snapshot snapshot = CallSession.get().current();
        binding.liveTimer.setText(TimeUtil.formatDuration(
                snapshot.durationSec(System.currentTimeMillis())));
    }

    private void refreshTranscript() {
        if (binding == null || transcriptAdapter == null) {
            return;
        }
        List<TranscriptLine> lines = CallSession.get().transcript();
        if (lines.size() == lastTranscriptSize) {
            return;
        }
        lastTranscriptSize = lines.size();
        transcriptAdapter.submit(lines);
        setVisible(binding.liveTranscriptEmpty, lines.isEmpty());
        setVisible(binding.liveTranscriptList, !lines.isEmpty());
        if (!lines.isEmpty()) {
            binding.liveTranscriptList.scrollToPosition(lines.size() - 1);
        }
        bindExtractedTags(lines);
    }

    /** 从转写关键节点标记派生「已识别信号」标签（询价 / 异议 / 知识库命中 / 高意向 / 敏感词）。 */
    private void bindExtractedTags(List<TranscriptLine> lines) {
        if (binding != null) {
            tagBinder.bind(requireContext(), binding.liveTagScroll, binding.liveTagRow, lines);
        }
    }

    private void startTimers() {
        timerHandler.removeCallbacks(timerRunnable);
        timerHandler.post(timerRunnable);
        transcriptHandler.removeCallbacks(transcriptRunnable);
        transcriptHandler.post(transcriptRunnable);
    }

    private void stopTimers() {
        timerHandler.removeCallbacks(timerRunnable);
        transcriptHandler.removeCallbacks(transcriptRunnable);
    }

    private void onCallEnded() {
        stopTimers();
        dialPending = false;
        lastTranscriptSize = 0;
        stagePills.reset();
        tagBinder.reset();
        if (transcriptAdapter != null) {
            transcriptAdapter.submit(new ArrayList<>());
        }
        if (binding != null) {
            binding.dialNoteInput.setText("");
            binding.liveWave.setSpeaking(false);
            binding.liveTagRow.removeAllViews();
            binding.liveStageRow.removeAllViews();
            setVisible(binding.liveTagScroll, false);
            setVisible(binding.liveTranscriptEmpty, true);
            setVisible(binding.liveTranscriptList, false);
            updateDialButtonState();
        }
        loadRecentNumbers();
    }

    // ---------------- 通话操作 ----------------

    private void sendInlineWhisper() {
        if (binding == null) {
            return;
        }
        String text = binding.liveWhisperInput.getText() == null
                ? "" : binding.liveWhisperInput.getText().toString().trim();
        if (text.isEmpty()) {
            toast("请输入耳语内容");
            return;
        }
        CallController.get().sendWhisper(text);
        binding.liveWhisperInput.setText("");
        binding.liveWhisperInput.clearFocus();
        toast("耳语已注入下一轮 AI 回复");
    }

    private void toggleTakeover() {
        CallSession.Snapshot snapshot = CallSession.get().current();
        boolean target = !snapshot.humanTakeover;
        CallController.get().setHumanTakeover(requireContext(), target);
        toast(target ? "已切换人工接管" : "已交回 AI 托管");
    }

    private void toggleMute() {
        CallSession.Snapshot snapshot = CallSession.get().current();
        boolean target = !snapshot.muted;
        CallController.get().setMuted(target);
        toast(target ? "已静音" : "已取消静音");
    }

    private void confirmHangup() {
        ConfirmDialog.show(requireContext(), "挂断通话",
                "确认挂断当前通话吗？录音与意向分析将在挂断后自动生成",
                "挂断", true, () -> CallController.get().hangup(requireContext()));
    }
}
