package com.huixin.outbound.ui.kb;

import android.content.Context;

import com.huixin.outbound.R;

import java.util.ArrayList;
import java.util.List;

/**
 * 知识库分类选项：{@code kb_category_options} 中的「全部」只用于筛选条，
 * 不作为文档归属分类，这里统一过滤掉，避免出现重复筛选项与「全部」分类的文档。
 */
final class KbCategories {

    static final String ALL = "全部";

    private KbCategories() {
    }

    /** 可选归属分类（不含「全部」）。 */
    static String[] options(Context context) {
        String[] raw = context.getResources().getStringArray(R.array.kb_category_options);
        List<String> result = new ArrayList<>();
        for (String option : raw) {
            if (option != null && !option.trim().isEmpty() && !ALL.equals(option.trim())) {
                result.add(option.trim());
            }
        }
        return result.toArray(new String[0]);
    }

    /** 新建文档的默认分类：第一个真实分类。 */
    static String defaultCategory(Context context) {
        String[] options = options(context);
        return options.length == 0 ? "" : options[0];
    }
}
