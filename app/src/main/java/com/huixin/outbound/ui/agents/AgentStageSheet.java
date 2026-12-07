package com.huixin.outbound.ui.agents;

import android.content.Context;
import android.view.LayoutInflater;
import android.widget.Toast;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.databinding.AgentSheetStageBinding;

/**
 * 通话阶段新增 / 编辑底部弹窗。
 */
final class AgentStageSheet {

    interface OnSaveListener {
        void onSave(AgentStageEntity stage);
    }

    private static final String DEFAULT_CONDITION = "目标达成自动下一步";

    private AgentStageSheet() {
    }

    /**
     * @param isNew true 表示新增（内部新建实体），false 表示直接修改传入实体
     * @param stage 编辑时传入既有实体，新增时传 null
     */
    static void show(Context context, boolean isNew, AgentStageEntity stage, OnSaveListener listener) {
        if (context == null) {
            return;
        }
        HuixinBottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        AgentSheetStageBinding binding = AgentSheetStageBinding.inflate(LayoutInflater.from(context));
        dialog.setContentView(binding.getRoot());
        dialog.expandOnShow();

        binding.stageSheetTitle.setText(isNew ? "添加通话阶段" : "编辑通话阶段");
        if (stage != null) {
            binding.stageSheetName.setText(stage.stageName);
            binding.stageSheetSlots.setText(stage.targetSlots);
            binding.stageSheetCondition.setText(stage.advanceCondition);
            binding.stageSheetPrompt.setText(stage.stagePrompt);
        } else {
            binding.stageSheetCondition.setText(DEFAULT_CONDITION);
        }

        binding.stageSheetClose.setOnClickListener(v -> dialog.dismiss());
        binding.stageSheetCancel.setOnClickListener(v -> dialog.dismiss());
        binding.stageSheetSave.setOnClickListener(v -> {
            String name = binding.stageSheetName.getText().toString().trim();
            String slots = binding.stageSheetSlots.getText().toString().trim();
            String condition = binding.stageSheetCondition.getText().toString().trim();
            String prompt = binding.stageSheetPrompt.getText().toString().trim();
            if (name.isEmpty()) {
                Toast.makeText(context, "请输入阶段名称", Toast.LENGTH_SHORT).show();
                return;
            }
            if (prompt.isEmpty()) {
                Toast.makeText(context, "请输入本阶段专属提词", Toast.LENGTH_SHORT).show();
                return;
            }
            AgentStageEntity target = stage == null ? new AgentStageEntity() : stage;
            target.stageName = name;
            target.targetSlots = slots;
            target.advanceCondition = condition.isEmpty() ? DEFAULT_CONDITION : condition;
            target.stagePrompt = prompt;
            dialog.dismiss();
            if (listener != null) {
                listener.onSave(target);
            }
        });
        dialog.show();
    }
}
