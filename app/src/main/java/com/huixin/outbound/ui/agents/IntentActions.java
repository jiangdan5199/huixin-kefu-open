package com.huixin.outbound.ui.agents;

import android.widget.TextView;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.ui.common.ActionSheetPickerDialog;

import java.util.ArrayList;
import java.util.List;

/**
 * 全局意图动作类型（{@link AgentGlobalIntentEntity} 的四个常量）与展示文案、配色映射。
 */
final class IntentActions {

    private IntentActions() {
    }

    static String labelOf(String actionType) {
        if (AgentGlobalIntentEntity.ACTION_JUMP_STAGE.equals(actionType)) {
            return "直接跳转到指定阶段";
        }
        if (AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP.equals(actionType)) {
            return "预约回拨并挂机";
        }
        if (AgentGlobalIntentEntity.ACTION_REJECT_HANGUP.equals(actionType)) {
            return "礼貌挂机并打 D 类";
        }
        return "回答后回原阶段";
    }

    static List<ActionSheetPickerDialog.Option> options() {
        List<ActionSheetPickerDialog.Option> options = new ArrayList<>();
        options.add(new ActionSheetPickerDialog.Option(AgentGlobalIntentEntity.ACTION_RETURN_STAGE,
                labelOf(AgentGlobalIntentEntity.ACTION_RETURN_STAGE), "处理完回到原主线阶段", true));
        options.add(new ActionSheetPickerDialog.Option(AgentGlobalIntentEntity.ACTION_JUMP_STAGE,
                labelOf(AgentGlobalIntentEntity.ACTION_JUMP_STAGE), "跳到指定阶段继续推进"));
        options.add(new ActionSheetPickerDialog.Option(AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP,
                labelOf(AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP), "写入预约回拨提醒后挂机"));
        options.add(new ActionSheetPickerDialog.Option(AgentGlobalIntentEntity.ACTION_REJECT_HANGUP,
                labelOf(AgentGlobalIntentEntity.ACTION_REJECT_HANGUP), "礼貌结束通话并标记为 D 类"));
        return options;
    }

    static void applyChip(TextView view, String actionType) {
        int backgroundRes;
        int colorRes;
        if (AgentGlobalIntentEntity.ACTION_CALLBACK_HANGUP.equals(actionType)
                || AgentGlobalIntentEntity.ACTION_REJECT_HANGUP.equals(actionType)) {
            backgroundRes = R.drawable.bg_chip_danger;
            colorRes = R.color.semantic_danger;
        } else if (AgentGlobalIntentEntity.ACTION_JUMP_STAGE.equals(actionType)) {
            backgroundRes = R.drawable.bg_chip_green;
            colorRes = R.color.semantic_green;
        } else {
            backgroundRes = R.drawable.bg_chip_brand;
            colorRes = R.color.brand_primary;
        }
        view.setText(labelOf(actionType));
        view.setBackgroundResource(backgroundRes);
        view.setTextColor(view.getContext().getColor(colorRes));
    }
}
