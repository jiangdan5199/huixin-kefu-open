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
 * 底部半屏选择弹窗：全应用禁止使用原生 Spinner，所有选项类配置统一复用本弹窗。
 *
 * <p>结构：顶部 40dp×4dp 拖拽条 → 标题/副标题 → 选项列表（主标题 + 绿色推荐标 + 场景副说明 + 蓝色勾选圆圈）。
 */
public final class ActionSheetPickerDialog {

    /** 单个选项。 */
    public static final class Option {
        public final String value;
        public final String title;
        public final String subtitle;
        public final boolean recommended;

        public Option(String value, String title, String subtitle, boolean recommended) {
            this.value = value == null ? "" : value;
            this.title = title == null ? "" : title;
            this.subtitle = subtitle == null ? "" : subtitle;
            this.recommended = recommended;
        }

        public Option(String value, String title) {
            this(value, title, "", false);
        }

        public Option(String value, String title, String subtitle) {
            this(value, title, subtitle, false);
        }
    }

    public interface OnSelectListener {
        void onSelect(Option option);
    }

    private ActionSheetPickerDialog() {
    }

    public static void show(Context context, String title, String subtitle, List<Option> options,
                            String currentValue, OnSelectListener listener) {
        if (context == null || options == null || options.isEmpty()) {
            return;
        }
        BottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        View content = LayoutInflater.from(context).inflate(R.layout.dialog_action_sheet_picker, null, false);
        dialog.setContentView(content);

        TextView titleView = content.findViewById(R.id.pickerTitle);
        TextView subtitleView = content.findViewById(R.id.pickerSubtitle);
        RecyclerView list = content.findViewById(R.id.pickerList);
        View closeView = content.findViewById(R.id.pickerClose);

        titleView.setText(title == null ? "" : title);
        if (subtitle == null || subtitle.trim().isEmpty()) {
            subtitleView.setVisibility(View.GONE);
        } else {
            subtitleView.setText(subtitle);
        }

        list.setLayoutManager(new LinearLayoutManager(context));
        OptionAdapter adapter = new OptionAdapter(new ArrayList<>(options), currentValue, option -> {
            dialog.dismiss();
            if (listener != null) {
                listener.onSelect(option);
            }
        });
        list.setAdapter(adapter);
        closeView.setOnClickListener(v -> dialog.dismiss());

        dialog.show();
    }

    /** 由字符串数组快速构造选项。 */
    public static List<Option> optionsOf(String[] values) {
        List<Option> options = new ArrayList<>();
        if (values == null) {
            return options;
        }
        for (String value : values) {
            options.add(new Option(value, value));
        }
        return options;
    }

    private static final class OptionAdapter extends RecyclerView.Adapter<OptionAdapter.Holder> {

        private final List<Option> options;
        private final String currentValue;
        private final OnSelectListener listener;

        OptionAdapter(List<Option> options, String currentValue, OnSelectListener listener) {
            this.options = options;
            this.currentValue = currentValue == null ? "" : currentValue;
            this.listener = listener;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_picker_option, parent, false);
            return new Holder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            Option option = options.get(position);
            holder.title.setText(option.title);
            if (option.subtitle.isEmpty()) {
                holder.subtitle.setVisibility(View.GONE);
            } else {
                holder.subtitle.setVisibility(View.VISIBLE);
                holder.subtitle.setText(option.subtitle);
            }
            holder.recommend.setVisibility(option.recommended ? View.VISIBLE : View.GONE);
            boolean selected = option.value.equals(currentValue);
            holder.itemView.setBackgroundResource(
                    selected ? R.drawable.bg_picker_selected : R.drawable.bg_row_clickable);
            holder.title.setTextColor(holder.itemView.getContext().getColor(
                    selected ? R.color.brand_primary : R.color.ink_primary));
            holder.title.setTypeface(null,
                    selected ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            holder.check.setVisibility(View.VISIBLE);
            if (selected) {
                holder.check.setBackgroundResource(R.drawable.bg_circle_brand);
                holder.check.setImageResource(R.drawable.ic_check);
            } else {
                holder.check.setBackgroundResource(R.drawable.bg_circle_outline);
                holder.check.setImageDrawable(null);
            }
            holder.itemView.setOnClickListener(v -> {
                if (listener != null) {
                    listener.onSelect(option);
                }
            });
        }

        @Override
        public int getItemCount() {
            return options.size();
        }

        static final class Holder extends RecyclerView.ViewHolder {
            final TextView title;
            final TextView subtitle;
            final TextView recommend;
            final ImageView check;

            Holder(@NonNull View itemView) {
                super(itemView);
                title = itemView.findViewById(R.id.optionTitle);
                subtitle = itemView.findViewById(R.id.optionSubtitle);
                recommend = itemView.findViewById(R.id.optionRecommend);
                check = itemView.findViewById(R.id.optionCheck);
            }
        }
    }
}
