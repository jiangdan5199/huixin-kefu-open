package com.huixin.outbound.ui.agents;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Toast;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.databinding.AgentSheetIntentBinding;
import com.huixin.outbound.ui.common.ActionSheetPickerDialog;

import java.util.ArrayList;
import java.util.List;

/**
 * 全局意图规则新增 / 编辑底部弹窗：动作类型与跳转目标阶段均通过 {@link ActionSheetPickerDialog} 选择。
 */
final class AgentIntentSheet {

    interface OnSaveListener {
        /**
         * @param intent      已写入表单内容的意图实体（新增时为新实例）
         * @param targetStage JUMP_STAGE 时选中的目标阶段，其他动作类型为 null
         */
        void onSave(AgentGlobalIntentEntity intent, AgentStageEntity targetStage);
    }

    private AgentIntentSheet() {
    }

    static void show(Context context, boolean isNew, AgentGlobalIntentEntity intent,
                     List<AgentStageEntity> stages, AgentStageEntity currentTarget, OnSaveListener listener) {
        if (context == null) {
            return;
        }
        HuixinBottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        AgentSheetIntentBinding binding = AgentSheetIntentBinding.inflate(LayoutInflater.from(context));
        dialog.setContentView(binding.getRoot());
        dialog.expandOnShow();

        binding.intentSheetTitle.setText(isNew ? "新增全局意图规则" : "编辑意图规则");
        if (intent != null) {
            binding.intentSheetName.setText(intent.intentName);
            binding.intentSheetTriggers.setText(intent.triggerExamples);
            binding.intentSheetPrompt.setText(intent.responsePrompt);
        }

        final String[] actionType = {intent == null
                ? AgentGlobalIntentEntity.ACTION_RETURN_STAGE : intent.actionType};
        final AgentStageEntity[] targetStage = {currentTarget};

        Runnable refreshAction = () -> {
            binding.intentSheetActionValue.setText(IntentActions.labelOf(actionType[0]));
            boolean jump = AgentGlobalIntentEntity.ACTION_JUMP_STAGE.equals(actionType[0]);
            binding.intentSheetStageRow.setVisibility(jump ? View.VISIBLE : View.GONE);
            binding.intentSheetStageValue.setText(targetStage[0] == null
                    ? "请选择" : targetStage[0].stageName);
        };
        refreshAction.run();

        binding.intentSheetActionRow.setOnClickListener(v -> ActionSheetPickerDialog.show(context,
                "命中后执行动作", "处理完不打断主线推进", IntentActions.options(), actionType[0],
                option -> {
                    actionType[0] = option.value;
                    if (!AgentGlobalIntentEntity.ACTION_JUMP_STAGE.equals(actionType[0])) {
                        targetStage[0] = null;
                    }
                    refreshAction.run();
                }));

        binding.intentSheetStageRow.setOnClickListener(v -> {
            if (stages == null || stages.isEmpty()) {
                Toast.makeText(context, "请先添加通话阶段", Toast.LENGTH_SHORT).show();
                return;
            }
            List<ActionSheetPickerDialog.Option> options = new ArrayList<>();
            String currentValue = "";
            for (int index = 0; index < stages.size(); index++) {
                AgentStageEntity stage = stages.get(index);
                String value = String.valueOf(index);
                if (stage == targetStage[0]) {
                    currentValue = value;
                }
                options.add(new ActionSheetPickerDialog.Option(value, stage.stageName,
                        "第 " + (index + 1) + " 阶段", false));
            }
            ActionSheetPickerDialog.show(context, "选择跳转目标阶段", "", options, currentValue, option -> {
                int index = Integer.parseInt(option.value);
                targetStage[0] = stages.get(index);
                refreshAction.run();
            });
        });

        binding.intentSheetClose.setOnClickListener(v -> dialog.dismiss());
        binding.intentSheetCancel.setOnClickListener(v -> dialog.dismiss());
        binding.intentSheetSave.setOnClickListener(v -> {
            String name = binding.intentSheetName.getText().toString().trim();
            String triggers = binding.intentSheetTriggers.getText().toString().trim();
            String prompt = binding.intentSheetPrompt.getText().toString().trim();
            if (name.isEmpty()) {
                Toast.makeText(context, "请输入意图名称", Toast.LENGTH_SHORT).show();
                return;
            }
            if (triggers.isEmpty()) {
                Toast.makeText(context, "请输入触发关键词", Toast.LENGTH_SHORT).show();
                return;
            }
            if (prompt.isEmpty()) {
                Toast.makeText(context, "请输入拦截回复提词", Toast.LENGTH_SHORT).show();
                return;
            }
            boolean jump = AgentGlobalIntentEntity.ACTION_JUMP_STAGE.equals(actionType[0]);
            if (jump && targetStage[0] == null) {
                Toast.makeText(context, "请选择跳转目标阶段", Toast.LENGTH_SHORT).show();
                return;
            }
            AgentGlobalIntentEntity target = intent == null ? new AgentGlobalIntentEntity() : intent;
            target.intentName = name;
            target.triggerExamples = triggers;
            target.responsePrompt = prompt;
            target.actionType = actionType[0];
            if (!jump) {
                target.targetStageId = 0L;
            }
            dialog.dismiss();
            if (listener != null) {
                listener.onSave(target, jump ? targetStage[0] : null);
            }
        });
        dialog.show();
    }
}
