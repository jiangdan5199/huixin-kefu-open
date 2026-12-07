package com.huixin.outbound.ui.agents;

import android.content.Context;
import android.widget.ImageView;

import com.bumptech.glide.Glide;
import com.huixin.outbound.R;

/**
 * 智能体头像加载器：统一处理「本地裁剪头像 URI」与「内置头像资源名」两种存储形式，
 * 任何无法解析的情况都回退到慧欣品牌标识。
 */
public final class AgentAvatarLoader {

    /** 未设置头像时的品牌兜底图。 */
    private static final int FALLBACK = R.drawable.avatar_huixin_logo;

    private AgentAvatarLoader() {
    }

    /**
     * @param target    目标 ImageView
     * @param avatarUri content/file/http URI 或 drawable 资源名
     */
    public static void load(ImageView target, String avatarUri) {
        if (target == null) {
            return;
        }
        Context context = target.getContext();
        target.setClipToOutline(true);
        String value = avatarUri == null ? "" : avatarUri.trim();
        if (value.isEmpty()) {
            target.setImageResource(FALLBACK);
            return;
        }
        if (value.startsWith("content:") || value.startsWith("file:") || value.startsWith("http")) {
            Glide.with(context)
                    .load(value)
                    .placeholder(FALLBACK)
                    .error(FALLBACK)
                    .into(target);
            return;
        }
        int resId = context.getResources().getIdentifier(value, "drawable", context.getPackageName());
        if (resId == 0) {
            target.setImageResource(FALLBACK);
            return;
        }
        Glide.with(context)
                .load(resId)
                .placeholder(FALLBACK)
                .error(FALLBACK)
                .into(target);
    }
}
