package com.huixin.outbound.ui.common;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;

import java.util.ArrayList;
import java.util.List;

/**
 * 卡片「···」更多操作菜单：低频动作（复制、删除、复制号码）统一收进此处。
 */
public final class MoreActionSheetDialog {

    public static final int TONE_NEUTRAL = 0;
    public static final int TONE_BRAND = 1;
    public static final int TONE_DANGER = 2;

    /** 单个动作。 */
    public static final class Action {
        public final String id;
        public final String title;
        public final int iconRes;
        public final int tone;

        public Action(String id, String title, int iconRes, int tone) {
            this.id = id == null ? "" : id;
            this.title = title == null ? "" : title;
            this.iconRes = iconRes;
            this.tone = tone;
        }
    }

    public interface OnActionListener {
        void onAction(Action action);
    }

    private MoreActionSheetDialog() {
    }

    public static void show(Context context, String title, List<Action> actions, OnActionListener listener) {
        if (context == null || actions == null || actions.isEmpty()) {
            return;
        }
        BottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        View content = LayoutInflater.from(context).inflate(R.layout.dialog_more_actions, null, false);
        dialog.setContentView(content);

        TextView titleView = content.findViewById(R.id.moreTitle);
        titleView.setText(title == null ? "" : title);
        RecyclerView list = content.findViewById(R.id.moreList);
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setAdapter(new ActionAdapter(new ArrayList<>(actions), action -> {
            dialog.dismiss();
            if (listener != null) {
                listener.onAction(action);
            }
        }));
        dialog.show();
    }

    private static final class ActionAdapter extends RecyclerView.Adapter<ActionAdapter.Holder> {

        private final List<Action> actions;
        private final OnActionListener listener;

        ActionAdapter(List<Action> actions, OnActionListener listener) {
            this.actions = actions;
            this.listener = listener;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_more_action, parent, false);
            return new Holder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            Action action = actions.get(position);
            holder.title.setText(action.title);
            if (action.iconRes != 0) {
                holder.icon.setImageResource(action.iconRes);
                holder.icon.setVisibility(View.VISIBLE);
            } else {
                holder.icon.setVisibility(View.GONE);
            }
            int colorRes;
            switch (action.tone) {
                case TONE_DANGER:
                    colorRes = R.color.semantic_danger;
                    break;
                case TONE_BRAND:
                    colorRes = R.color.brand_primary;
                    break;
                default:
                    colorRes = R.color.ink_primary;
                    break;
            }
            holder.title.setTextColor(holder.itemView.getContext().getColor(colorRes));
            holder.icon.setColorFilter(holder.itemView.getContext().getColor(colorRes));
            holder.itemView.setOnClickListener(v -> {
                if (listener != null) {
                    listener.onAction(action);
                }
            });
        }

        @Override
        public int getItemCount() {
            return actions.size();
        }

        static final class Holder extends RecyclerView.ViewHolder {
            final TextView title;
            final ImageView icon;

            Holder(@NonNull View itemView) {
                super(itemView);
                title = itemView.findViewById(R.id.moreActionTitle);
                icon = itemView.findViewById(R.id.moreActionIcon);
            }
        }
    }
}
