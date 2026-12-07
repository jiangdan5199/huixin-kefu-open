package com.huixin.outbound.ui.agents;

import android.content.Context;
import android.content.res.Resources;

import com.huixin.outbound.R;
import com.huixin.outbound.ui.common.ActionSheetPickerDialog;

/**
 * 智能体表单的字符串数组选项辅助：统一用 {@link ActionSheetPickerDialog} 展示，并提供新建智能体时的默认值。
 */
final class AgentOptionHelper {

    interface OnPicked {
        void onPicked(String value);
    }

    private AgentOptionHelper() {
    }

    /** 以底部半屏弹窗展示字符串数组选项，存储值为数组项文本。 */
    static void show(Context context, int arrayRes, String title, String subtitle,
                     String currentValue, OnPicked listener) {
        String[] options = context.getResources().getStringArray(arrayRes);
        ActionSheetPickerDialog.show(context, title, subtitle,
                ActionSheetPickerDialog.optionsOf(options), currentValue,
                option -> listener.onPicked(option.value));
    }

    /** 新建智能体时的默认选项：优先命中 preferred，否则取第一项。 */
    static String defaultOption(Resources resources, int arrayRes, String preferred) {
        String[] options = resources.getStringArray(arrayRes);
        if (options.length == 0) {
            return preferred;
        }
        if (preferred != null && !preferred.isEmpty()) {
            for (String option : options) {
                if (option.equals(preferred)) {
                    return option;
                }
            }
        }
        return options[0];
    }

    /** 打断灵敏度默认值：优先包含「中」的选项，否则取第二项。 */
    static String defaultInterruptLevel(Resources resources) {
        String[] options = resources.getStringArray(R.array.agent_interrupt_options);
        if (options.length == 0) {
            return "中";
        }
        for (String option : options) {
            if (option != null && option.contains("中")) {
                return option;
            }
        }
        return options[Math.min(1, options.length - 1)];
    }
}
