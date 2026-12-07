package com.huixin.outbound.ui.dialer;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.content.res.AppCompatResources;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.service.call.CallSession;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 实况通话的阶段进度条：按智能体阶段数动态生成胶囊，并按当前阶段渲染「已完成 / 进行中 / 待推进」。
 *
 * <p>阶段名称按 {@code sortOrder} 排序后缓存，同一智能体只加载一次；切换智能体时自动重新加载。
 */
final class LiveStagePills {

    /** 最多展示的阶段胶囊数。 */
    private static final int MAX_PILLS = 4;
    /** 胶囊文字最多保留的字数。 */
    private static final int LABEL_MAX = 4;

    private final List<String> names = new ArrayList<>();
    private long loadedAgentId;

    /** 已加载的阶段数量。 */
    int nameCount() {
        return names.size();
    }

    /** 通话结束后清空缓存，下一通通话会重新加载阶段名称。 */
    void reset() {
        loadedAgentId = 0L;
        names.clear();
    }

    /** 确保已加载该智能体的阶段名称；加载完成后回调 {@code onChanged} 触发重绘。 */
    void ensureNames(Context context, long agentId, Runnable onChanged) {
        if (context == null || agentId <= 0 || agentId == loadedAgentId) {
            return;
        }
        final long expectedAgentId = agentId;
        loadedAgentId = agentId;
        names.clear();
        AgentRepository.get(context).loadStages(agentId, new RepositoryCallback<List<AgentStageEntity>>() {
            @Override
            public void onSuccess(List<AgentStageEntity> stages) {
                if (loadedAgentId != expectedAgentId) {
                    return;
                }
                names.clear();
                if (stages != null) {
                    List<AgentStageEntity> sorted = new ArrayList<>(stages);
                    Collections.sort(sorted, new Comparator<AgentStageEntity>() {
                        @Override
                        public int compare(AgentStageEntity left, AgentStageEntity right) {
                            return Integer.compare(left.sortOrder, right.sortOrder);
                        }
                    });
                    for (AgentStageEntity stage : sorted) {
                        if (stage != null && !stage.stageName.isEmpty()) {
                            names.add(stage.stageName);
                        }
                    }
                }
                if (onChanged != null) {
                    onChanged.run();
                }
            }

            @Override
            public void onError(Throwable error) {
                if (loadedAgentId != expectedAgentId) {
                    return;
                }
                names.clear();
                if (onChanged != null) {
                    onChanged.run();
                }
            }
        });
    }

    /** 按数量重建胶囊（数量未变时不重建）。 */
    void rebuild(Context context, LinearLayout row, int count) {
        if (context == null || row == null) {
            return;
        }
        int target = Math.max(1, Math.min(MAX_PILLS, count));
        if (row.getChildCount() == target) {
            return;
        }
        row.removeAllViews();
        for (int index = 0; index < target; index++) {
            TextView pill = new TextView(context);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(context, 34), 1f);
            params.setMarginStart(index == 0 ? 0 : dp(context, 4));
            pill.setLayoutParams(params);
            pill.setGravity(Gravity.CENTER);
            pill.setSingleLine(true);
            pill.setEllipsize(TextUtils.TruncateAt.END);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            pill.setPadding(dp(context, 4), 0, dp(context, 4), 0);
            pill.setIncludeFontPadding(false);
            row.addView(pill);
        }
    }

    /** 按当前会话阶段渲染胶囊与「当前阶段」文案。 */
    void update(Context context, LinearLayout row, TextView stageNameView, CallSession.Snapshot snapshot) {
        if (context == null || row == null || snapshot == null) {
            return;
        }
        int stageIndex = Math.max(0, snapshot.stageIndex);
        int desired = Math.min(MAX_PILLS, Math.max(1, Math.max(names.size(), snapshot.stageTotal)));
        if (row.getChildCount() != desired) {
            rebuild(context, row, desired);
        }
        int childCount = row.getChildCount();
        for (int index = 0; index < childCount; index++) {
            if (!(row.getChildAt(index) instanceof TextView)) {
                continue;
            }
            TextView pill = (TextView) row.getChildAt(index);
            String name = index < names.size() ? names.get(index) : "阶段" + (index + 1);
            if (name.length() > LABEL_MAX) {
                name = name.substring(0, LABEL_MAX);
            }
            boolean done = index < stageIndex;
            boolean active = index == stageIndex;
            if (done) {
                int onBrand = context.getColor(R.color.ink_on_brand);
                pill.setBackgroundResource(R.drawable.bg_stage_done);
                pill.setText(name);
                pill.setTextColor(onBrand);
                Drawable check = AppCompatResources.getDrawable(context, R.drawable.ic_check);
                if (check != null) {
                    check = check.mutate();
                    int iconSize = dp(context, 12);
                    check.setBounds(0, 0, iconSize, iconSize);
                    check.setTint(onBrand);
                    pill.setCompoundDrawablePadding(dp(context, 2));
                }
                pill.setCompoundDrawablesRelative(check, null, null, null);
            } else if (active) {
                pill.setBackgroundResource(R.drawable.bg_stage_active);
                pill.setText((index + 1) + "." + name);
                pill.setTextColor(context.getColor(R.color.ink_on_brand));
                pill.setCompoundDrawablesRelative(null, null, null, null);
                pill.setCompoundDrawablePadding(0);
            } else {
                pill.setBackgroundResource(R.drawable.bg_stage_pending);
                pill.setText((index + 1) + "." + name);
                pill.setTextColor(context.getColor(R.color.ink_muted));
                pill.setCompoundDrawablesRelative(null, null, null, null);
                pill.setCompoundDrawablePadding(0);
            }
        }
        if (stageNameView != null) {
            String current = snapshot.stageName;
            if (current.isEmpty() && stageIndex < names.size()) {
                current = names.get(stageIndex);
            }
            stageNameView.setText("当前阶段：" + (current.isEmpty() ? "—" : current));
        }
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
