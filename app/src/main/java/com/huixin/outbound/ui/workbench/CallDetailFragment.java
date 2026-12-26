package com.huixin.outbound.ui.workbench;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.LinearLayout;
import android.widget.SeekBar;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.databinding.WbFragmentCallDetailBinding;
import com.huixin.outbound.databinding.WbItemIntentDimBinding;
import com.huixin.outbound.databinding.WbItemMarkerChipBinding;
import com.huixin.outbound.databinding.WbItemNoteBinding;
import com.huixin.outbound.databinding.WbItemSlotBinding;
import com.huixin.outbound.service.call.TranscriptLine;
import com.huixin.outbound.ui.agents.AgentAvatarLoader;
import com.huixin.outbound.ui.common.ActionSheetPickerDialog;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.common.ConfirmDialog;
import com.huixin.outbound.ui.dialer.OutboundDialHelper;
import com.huixin.outbound.ui.main.MainNavigator;
import com.huixin.outbound.ui.main.NavArgs;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 外呼录音与意向详情：客户与意向演变、多次呼叫时间轴、录音回放、意向分析与对话转写。
 */
public class CallDetailFragment extends BaseFragment implements RecordingPlayerController.Listener {

    private static final String TAG = "CallDetail";
    private static final int SEEK_MAX = 1000;
    private static final float[] SPEEDS = {1.0f, 1.25f, 1.5f, 2.0f};
    private static final int COPY_BUFFER = 8192;
    private static final int GRID_COLUMNS = 2;
    private static final String DEFAULT_MISS_REASON = "对方未接听，无通话录音与转写";

    private WbFragmentCallDetailBinding binding;
    private AttemptPillAdapter attemptAdapter;
    private TranscriptAdapter transcriptAdapter;
    private RecordingPlayerController player;

    private long recordId;
    private CallRecordEntity record;
    private String recordingPath = "";
    private final List<TranscriptLine> transcriptLines = new ArrayList<>();
    private final java.util.Set<Long> triggeredRecoveryAttempts = new java.util.HashSet<>();

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = WbFragmentCallDetailBinding.inflate(inflater, container, false);
        com.huixin.outbound.ui.common.WindowInsetsHelper.applyScrollBottomInset(binding.getRoot());
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Bundle args = getArguments();
        recordId = args == null ? 0L : args.getLong(NavArgs.RECORD_ID, 0L);

        Context context = requireContext();
        player = new RecordingPlayerController(this);

        binding.cdAttemptList.setLayoutManager(new LinearLayoutManager(context,
                LinearLayoutManager.HORIZONTAL, false));
        attemptAdapter = new AttemptPillAdapter((index, attempt) -> selectAttempt(index, attempt));
        binding.cdAttemptList.setAdapter(attemptAdapter);

        binding.cdTranscriptList.setLayoutManager(new LinearLayoutManager(context));
        transcriptAdapter = new TranscriptAdapter((index, line) -> onTranscriptLineClicked(index, line));
        binding.cdTranscriptList.setAdapter(transcriptAdapter);
        binding.cdTranscriptEmpty.bind(R.drawable.ic_speech, "暂无对话转写", "该次呼叫没有可用的转写内容");

        wireClicks();

        if (recordId <= 0) {
            toast("通话记录不存在");
            if (nav() != null && nav().canPop()) {
                nav().pop();
            }
            return;
        }
        loadDetail();
    }

    private void wireClicks() {
        binding.cdPlayBtn.setOnClickListener(v -> player.toggle());
        binding.cdSpeedBtn.setOnClickListener(v -> showSpeedPicker());
        binding.cdDownloadBtn.setOnClickListener(v -> exportRecording());
        binding.cdSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && player.isPrepared() && player.durationMs() > 0) {
                    int targetMs = Math.round(player.durationMs() * progress / (float) SEEK_MAX);
                    binding.cdTime.setText(TimeUtil.formatDuration(targetMs / 1000)
                            + " / " + TimeUtil.formatDuration(player.durationMs() / 1000));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                player.setUserSeeking(true);
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (player.isPrepared() && player.durationMs() > 0) {
                    int targetMs = Math.round(player.durationMs() * seekBar.getProgress() / (float) SEEK_MAX);
                    player.seekTo(targetMs);
                }
                player.setUserSeeking(false);
            }
        });
        binding.cdDeleteBtn.setOnClickListener(v -> confirmDeleteRecord());
        binding.cdRedialBtn.setOnClickListener(v -> redialCustomer());
    }

    @Override
    public void onPause() {
        super.onPause();
        if (player != null) {
            player.pause();
        }
    }

    @Override
    public void onDestroyView() {
        if (player != null) {
            player.release();
            player = null;
        }
        binding = null;
        attemptAdapter = null;
        transcriptAdapter = null;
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
        return "外呼录音与意向详情";
    }

    // ---------------- 数据加载 ----------------

    private void bindDetailObservers() {
        Context context = requireContext();
        CallRepository.get(context).observeRecordById(recordId).observe(getViewLifecycleOwner(), result -> {
            if (binding == null) {
                return;
            }
            if (result == null) {
                toast("通话记录不存在");
                return;
            }
            record = result;
            bindHeader(result);
            loadAgentAvatar(result.agentId);
        });

        CallRepository.get(context).observeAttempts(recordId).observe(getViewLifecycleOwner(), attempts -> {
            if (binding == null) {
                return;
            }
            List<CallAttemptEntity> data = attempts == null ? new ArrayList<>() : new ArrayList<>(attempts);
            Collections.sort(data, new Comparator<CallAttemptEntity>() {
                @Override
                public int compare(CallAttemptEntity left, CallAttemptEntity right) {
                    return Integer.compare(right.seqNo, left.seqNo);
                }
            });
            if (data.isEmpty()) {
                attemptAdapter.submit(data, 0);
                toast("暂无呼叫明细");
                return;
            }
            int selectedIndex = 0;
            if (selectedAttemptId > 0L) {
                for (int i = 0; i < data.size(); i++) {
                    if (data.get(i).id == selectedAttemptId) {
                        selectedIndex = i;
                        break;
                    }
                }
            }
            attemptAdapter.submit(data, selectedIndex);
            int connected = 0;
            for (CallAttemptEntity item : data) {
                if (CallAttemptEntity.STATUS_CONNECTED.equals(item.status)) {
                    connected++;
                }
            }
            binding.cdAttemptInfo.setText("累计呼叫 " + data.size() + " 次 · 接通 " + connected + " 次");
            selectAttempt(selectedIndex, data.get(selectedIndex));
        });
    }

    private long selectedAttemptId;
    private String lastBoundRecordingPath;

    private void loadDetail() {
        bindDetailObservers();
    }

    private void loadAgentAvatar(long agentId) {
        if (agentId <= 0) {
            return;
        }
        AgentRepository.get(requireContext()).loadById(agentId, new RepositoryCallback<AgentEntity>() {
            @Override
            public void onSuccess(AgentEntity result) {
                if (binding != null) {
                    AgentAvatarLoader.load(binding.cdAgentAvatar, result == null ? "" : result.avatarUri);
                }
            }

            @Override
            public void onError(Throwable error) {
                Logger.w(TAG, "读取执行智能体失败", error);
            }
        });
    }

    private void bindHeader(CallRecordEntity item) {
        binding.cdName.setText(TextUtils.isEmpty(item.customerName) ? "未命名客户" : item.customerName);
        IntentGradeChip.apply(binding.cdGrade, item.latestIntent);
        binding.cdScore.setText(item.latestScore > 0 ? item.latestScore + " 分" : "");
        binding.cdPhone.setText(PhoneUtil.mask(item.phone));
        if (TextUtils.isEmpty(item.intentEvolution)) {
            binding.cdEvolutionRow.setVisibility(View.GONE);
        } else {
            binding.cdEvolutionRow.setVisibility(View.VISIBLE);
            binding.cdEvolution.setText(item.intentEvolution);
        }
    }

    private void selectAttempt(int index, CallAttemptEntity attempt) {
        if (binding == null || attempt == null) {
            return;
        }
        selectedAttemptId = attempt.id;
        int seq = Math.max(1, attempt.seqNo);
        boolean connected = CallAttemptEntity.STATUS_CONNECTED.equals(attempt.status);

        setVisible(binding.cdMissedCard, !connected);
        setVisible(binding.cdRecordCard, connected);
        setVisible(binding.cdIntentCard, connected);
        setVisible(binding.cdTranscriptCard, connected);
        binding.cdMissedTitle.setText("第 " + seq + " 次呼叫未接通");
        binding.cdMissedReason.setText(TextUtils.isEmpty(attempt.missReason)
                ? DEFAULT_MISS_REASON : attempt.missReason);
        binding.cdTranscriptTitle.setText("第 " + seq + " 次对话转写");

        if (!connected) {
            transcriptLines.clear();
            transcriptAdapter.submit(transcriptLines);
            if (!"".equals(lastBoundRecordingPath)) {
                lastBoundRecordingPath = "";
                player.bind("", 0);
            }
            return;
        }

        bindIntent(attempt, seq);
        transcriptLines.clear();
        transcriptLines.addAll(CallJsonParser.parseTranscript(attempt.transcriptJson));
        transcriptAdapter.submit(transcriptLines);
        setVisible(binding.cdTranscriptEmpty, transcriptLines.isEmpty());
        setVisible(binding.cdTranscriptList, !transcriptLines.isEmpty());
        bindQcChip();
        bindMarkers();
        bindRecording(attempt, seq);
        if (com.huixin.outbound.service.call.CallPostProcessor.isAnalysisPending(attempt)
                && triggeredRecoveryAttempts.add(attempt.id)) {
            com.huixin.outbound.service.call.CallPostProcessor.recoverAttemptAsync(
                    requireContext(), record, attempt, () -> {
                        if (binding != null && isAdded()) {
                            loadDetail();
                        }
                    });
        }
    }

    private void bindQcChip() {
        boolean sensitive = false;
        for (TranscriptLine line : transcriptLines) {
            if (MarkerLabels.isSensitive(line.marker)) {
                sensitive = true;
                break;
            }
        }
        binding.cdQcChip.setText(sensitive ? "敏感词告警" : "质检合规");
        binding.cdQcChip.setBackgroundResource(sensitive
                ? R.drawable.bg_chip_danger : R.drawable.bg_chip_green);
        binding.cdQcChip.setTextColor(requireContext().getColor(sensitive
                ? R.color.semantic_danger : R.color.semantic_green));
    }

    private void bindIntent(CallAttemptEntity attempt, int seq) {
        binding.cdIntentTitle.setText("第 " + seq + " 次意向分析");
        binding.cdIntentScore.setText(String.valueOf(Math.max(0, attempt.intentScore)));
        IntentGradeChip.apply(binding.cdIntentGrade, attempt.intentGrade);
        if (attempt.scoreDelta != 0) {
            binding.cdScoreDelta.setVisibility(View.VISIBLE);
            binding.cdScoreDelta.setText(attempt.scoreDelta > 0
                    ? "+" + attempt.scoreDelta + "分" : attempt.scoreDelta + "分");
        } else {
            binding.cdScoreDelta.setVisibility(View.GONE);
        }
        binding.cdIntentReason.setText(TextUtils.isEmpty(attempt.intentReason)
                ? "暂无意向说明" : attempt.intentReason);
        binding.cdSummary.setText(TextUtils.isEmpty(attempt.summary) ? "暂无通话纪要" : attempt.summary);
        binding.cdQualityMeta.setText("客户发言 " + attempt.customerTurnCount
                + " 轮 · 插话 " + attempt.bargeInCount
                + " 次 · 沉默恢复 " + attempt.silenceRecoveredCount + "/" + attempt.silenceProbeCount
                + " · 估算成本 " + com.huixin.outbound.service.call.CallCostEstimator.formatYuan(
                        attempt.estimatedCostMilliYuan));

        binding.cdDimContainer.removeAllViews();
        List<IntentDim> dims = CallJsonParser.parseDims(attempt.dimsJson);
        if (dims.isEmpty()) {
            binding.cdDimContainer.addView(placeholder("暂无维度评分"));
        } else {
            List<View> cells = new ArrayList<>();
            for (IntentDim dim : dims) {
                WbItemIntentDimBinding row = WbItemIntentDimBinding.inflate(getLayoutInflater(),
                        binding.cdDimContainer, false);
                row.dimLabel.setText(dim.label);
                row.dimScore.setText(dim.score + "%");
                ProgressFill.apply(row.dimFill, row.dimRest, dim.score);
                cells.add(row.getRoot());
            }
            addGridRows(binding.cdDimContainer, cells);
        }

        binding.cdSlotContainer.removeAllViews();
        Map<String, String> slots = CallJsonParser.parseSlots(attempt.slotsJson);
        if (slots.isEmpty()) {
            binding.cdSlotContainer.addView(placeholder("暂无槽位信息"));
        } else {
            List<View> cells = new ArrayList<>();
            for (Map.Entry<String, String> entry : slots.entrySet()) {
                WbItemSlotBinding row = WbItemSlotBinding.inflate(getLayoutInflater(),
                        binding.cdSlotContainer, false);
                row.slotKey.setText(entry.getKey());
                row.slotValue.setText(entry.getValue());
                cells.add(row.getRoot());
            }
            addGridRows(binding.cdSlotContainer, cells);
        }
    }

    /** 把单元格按 2 列拼成行，末行不足时补空占位保持对齐。 */
    private void addGridRows(LinearLayout container, List<View> cells) {
        int gap = dp(8);
        for (int start = 0; start < cells.size(); start += GRID_COLUMNS) {
            LinearLayout row = new LinearLayout(requireContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            if (start > 0) {
                row.setPadding(0, gap, 0, 0);
            }
            for (int offset = 0; offset < GRID_COLUMNS; offset++) {
                int index = start + offset;
                View cell = index < cells.size() ? cells.get(index) : new View(requireContext());
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (offset > 0) {
                    params.setMarginStart(gap);
                }
                cell.setLayoutParams(params);
                row.addView(cell);
            }
            container.addView(row);
        }
    }

    private View placeholder(String text) {
        WbItemNoteBinding row = WbItemNoteBinding.inflate(getLayoutInflater(), binding.cdDimContainer, false);
        row.noteText.setText(text);
        return row.getRoot();
    }

    private void bindMarkers() {
        binding.cdMarkerRow.removeAllViews();
        for (final TranscriptLine line : transcriptLines) {
            if (!line.hasMarker()) {
                continue;
            }
            WbItemMarkerChipBinding chip = WbItemMarkerChipBinding.inflate(getLayoutInflater(),
                    binding.cdMarkerRow, false);
            chip.markerChip.setText(MarkerLabels.label(line.marker) + " "
                    + TimeUtil.formatDuration((int) (line.startMs / 1000L)));
            chip.markerChip.setBackgroundResource(MarkerLabels.backgroundRes(line.marker));
            chip.markerChip.setTextColor(requireContext().getColor(MarkerLabels.colorRes(line.marker)));
            chip.markerChip.setOnClickListener(v -> {
                if (player.isPrepared()) {
                    player.seekTo((int) line.startMs);
                    if (!player.isPlaying()) {
                        player.play();
                    }
                }
                toast("已跳转至关键节点");
            });
            binding.cdMarkerRow.addView(chip.getRoot());
        }
    }

    // ---------------- 录音回放 ----------------

    private void bindRecording(CallAttemptEntity attempt, int seq) {
        binding.cdRecTitle.setText("第 " + seq + " 次通话高清录音");
        String nextPath = attempt.recordingPath == null ? "" : attempt.recordingPath.trim();
        boolean pathChanged = !TextUtils.equals(lastBoundRecordingPath, nextPath);
        recordingPath = nextPath;
        binding.cdRecName.setText(TextUtils.isEmpty(recordingPath) ? "—" : new File(recordingPath).getName());
        if (!pathChanged) {
            return;
        }
        lastBoundRecordingPath = nextPath;
        binding.cdSpeedBtn.setText(player.speed() + "x 倍速");
        binding.cdSeek.setProgress(0);
        binding.cdNoRecording.setVisibility(View.GONE);
        binding.cdTime.setText("00:00 / " + TimeUtil.formatDuration(attempt.durationSec));
        setRecordingEnabled(false);
        player.bind(recordingPath, attempt.durationSec);
    }

    @Override
    public void onPrepared(int durationMs) {
        if (binding == null) {
            return;
        }
        binding.cdNoRecording.setVisibility(View.GONE);
        setRecordingEnabled(true);
        updateProgress(0, durationMs);
    }

    @Override
    public void onProgress(int positionMs, int durationMs) {
        updateProgress(positionMs, durationMs);
        updateActiveLine(positionMs);
    }

    @Override
    public void onPlayingChanged(boolean playing) {
        if (binding != null) {
            binding.cdPlayBtn.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        }
    }

    @Override
    public void onCompleted() {
        if (transcriptAdapter != null) {
            transcriptAdapter.setActiveIndex(-1);
        }
    }

    @Override
    public void onUnavailable(String message) {
        if (binding == null) {
            return;
        }
        binding.cdNoRecording.setVisibility(View.VISIBLE);
        binding.cdRecName.setText("—");
        setRecordingEnabled(false);
        if (!TextUtils.isEmpty(message) && !"暂无录音".equals(message)) {
            toast(message);
        }
    }

    private void setRecordingEnabled(boolean enabled) {
        float alpha = enabled ? 1f : 0.4f;
        binding.cdPlayBtn.setEnabled(enabled);
        binding.cdPlayBtn.setAlpha(alpha);
        binding.cdSeek.setEnabled(enabled);
        binding.cdSpeedBtn.setEnabled(enabled);
        binding.cdSpeedBtn.setAlpha(alpha);
        binding.cdDownloadBtn.setEnabled(enabled);
        binding.cdDownloadBtn.setAlpha(alpha);
        binding.cdPlayBtn.setImageResource(R.drawable.ic_play);
    }

    private void updateProgress(int positionMs, int durationMs) {
        if (binding == null) {
            return;
        }
        binding.cdTime.setText(TimeUtil.formatDuration(positionMs / 1000)
                + " / " + TimeUtil.formatDuration(durationMs / 1000));
        if (!player.isUserSeeking() && durationMs > 0) {
            binding.cdSeek.setProgress(Math.round(positionMs * SEEK_MAX / (float) durationMs));
        }
    }

    private void updateActiveLine(int positionMs) {
        int index = -1;
        for (int i = 0; i < transcriptLines.size(); i++) {
            if (transcriptLines.get(i).startMs <= positionMs) {
                index = i;
            } else {
                break;
            }
        }
        if (transcriptAdapter == null || index == transcriptAdapter.getActiveIndex()) {
            return;
        }
        transcriptAdapter.setActiveIndex(index);
        if (index >= 0) {
            scrollToLine(index);
        }
    }

    private void scrollToLine(int index) {
        if (binding == null) {
            return;
        }
        binding.cdTranscriptList.post(() -> {
            if (binding == null) {
                return;
            }
            RecyclerView.ViewHolder holder =
                    binding.cdTranscriptList.findViewHolderForAdapterPosition(index);
            if (holder == null) {
                return;
            }
            int top = 0;
            View current = holder.itemView;
            while (current != null && current != binding.cdRoot) {
                top += current.getTop();
                ViewParent parent = current.getParent();
                current = parent instanceof View ? (View) parent : null;
            }
            binding.cdRoot.smoothScrollTo(0, Math.max(0, top - dp(24)));
        });
    }

    private void onTranscriptLineClicked(int index, TranscriptLine line) {
        transcriptAdapter.setActiveIndex(index);
        if (!player.isPrepared()) {
            toast("暂无录音，无法联动播放");
            return;
        }
        player.seekTo((int) line.startMs);
        if (!player.isPlaying()) {
            player.play();
        }
        toast("已跳转至 " + TimeUtil.formatDuration((int) (line.startMs / 1000L)) + " 录音片段");
    }

    private void showSpeedPicker() {
        List<ActionSheetPickerDialog.Option> options = new ArrayList<>();
        for (float value : SPEEDS) {
            options.add(new ActionSheetPickerDialog.Option(String.valueOf(value), value + "x",
                    value == 1.0f ? "原速播放" : "", value == 1.0f));
        }
        ActionSheetPickerDialog.show(requireContext(), "播放倍速", "仅影响本机回放速度，不改变录音文件",
                options, String.valueOf(player.speed()), option -> {
                    float value;
                    try {
                        value = Float.parseFloat(option.value);
                    } catch (NumberFormatException error) {
                        value = 1.0f;
                    }
                    player.setSpeed(value);
                    if (binding != null) {
                        binding.cdSpeedBtn.setText(value + "x 倍速");
                    }
                    toast("播放倍速：" + value + "x");
                });
    }

    // ---------------- 底部操作 ----------------

    private void redialCustomer() {
        if (record == null) {
            return;
        }
        Context context = getContext();
        if (context == null) {
            return;
        }
        OutboundDialHelper.dial(context, record.customerId, record.customerName, record.phone,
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
                        navigator.showToast("已发起回拨：" + record.customerName);
                        navigator.selectTab(MainNavigator.TAB_DIALER);
                    }
                });
    }

    private void confirmDeleteRecord() {
        if (record == null) {
            return;
        }
        Context context = getContext();
        if (context == null) {
            return;
        }
        ConfirmDialog.showDanger(context, "删除通话录音",
                "确认删除「" + record.customerName + "」的通话录音与意向记录吗？", () -> {
                    if (player != null) {
                        player.release();
                    }
                    final Context app = context.getApplicationContext();
                    AppExecutors.io().execute(() -> {
                        try {
                            com.huixin.outbound.data.db.dao.CallDao callDao = AppDatabase.get(app).callDao();
                            List<CallAttemptEntity> attempts = callDao.loadAttempts(recordId);
                            if (attempts != null) {
                                for (CallAttemptEntity attempt : attempts) {
                                    if (attempt != null && !TextUtils.isEmpty(attempt.recordingPath)) {
                                        File file = new File(attempt.recordingPath);
                                        if (file.isFile() && !file.delete()) {
                                            Logger.w(TAG, "删除录音文件失败: " + attempt.recordingPath);
                                        }
                                    }
                                }
                            }
                            callDao.deleteRecord(recordId);
                        } catch (Throwable error) {
                            Logger.w(TAG, "删除通话记录失败", error);
                        }
                        AppExecutors.runOnMain(() -> {
                            toast("已删除录音记录");
                            MainNavigator navigator = nav();
                            if (navigator != null && navigator.canPop()) {
                                navigator.pop();
                            }
                        });
                    });
                });
    }

    // ---------------- 导出录音 ----------------

    private void exportRecording() {
        if (TextUtils.isEmpty(recordingPath)) {
            toast("暂无录音可导出");
            return;
        }
        final Context app = requireContext().getApplicationContext();
        final String path = recordingPath;
        AppExecutors.io().execute(() -> {
            String message = copyToDownloads(app, path);
            AppExecutors.runOnMain(() -> toast(message));
        });
    }

    private String copyToDownloads(Context context, String path) {
        File source = new File(path);
        if (!source.isFile()) {
            return "录音文件不存在，无法导出";
        }
        String displayName = source.getName();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, displayName);
            values.put(android.provider.MediaStore.Downloads.MIME_TYPE, "audio/wav");
            values.put(android.provider.MediaStore.Downloads.IS_PENDING, 1);
            Uri target = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (target == null) {
                return "导出失败：无法创建下载文件";
            }
            try (InputStream in = new FileInputStream(source);
                 OutputStream out = resolver.openOutputStream(target)) {
                if (out == null) {
                    return "导出失败：无法写入下载目录";
                }
                copyStream(in, out);
                ContentValues done = new ContentValues();
                done.put(android.provider.MediaStore.Downloads.IS_PENDING, 0);
                resolver.update(target, done, null, null);
                return "已导出到「下载」目录：" + displayName;
            } catch (IOException | RuntimeException error) {
                Logger.w(TAG, "导出录音失败", error);
                try {
                    resolver.delete(target, null, null);
                } catch (RuntimeException ignored) {
                    // 清理 pending 占位
                }
                return "导出失败：" + (error.getMessage() == null ? "写入异常" : error.getMessage());
            }
        }
        File dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) {
            return "导出失败：存储目录不可用";
        }
        if (!dir.exists() && !dir.mkdirs()) {
            return "导出失败：存储目录不可用";
        }
        File target = new File(dir, displayName);
        try (InputStream in = new FileInputStream(source);
             OutputStream out = new FileOutputStream(target)) {
            copyStream(in, out);
            return "已保存到：" + target.getAbsolutePath();
        } catch (IOException error) {
            Logger.w(TAG, "导出录音失败", error);
            return "导出失败：" + (error.getMessage() == null ? "写入异常" : error.getMessage());
        }
    }

    private void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[COPY_BUFFER];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        out.flush();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
