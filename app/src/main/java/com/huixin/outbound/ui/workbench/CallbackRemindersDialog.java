package com.huixin.outbound.ui.workbench;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.CallbackReminderEntity;
import com.huixin.outbound.data.repository.CallbackRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 预约回拨提醒列表弹窗：支持标记完成与一键回拨。
 */
public final class CallbackRemindersDialog {

    public interface OnDialListener {
        void onDial(CallbackReminderEntity reminder);
    }

    private CallbackRemindersDialog() {
    }

    public static void show(Context context) {
        show(context, null);
    }

    public static void show(Context context, OnDialListener dialListener) {
        if (context == null) {
            return;
        }
        BottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        View content = LayoutInflater.from(context).inflate(R.layout.dialog_callback_reminders, null, false);
        dialog.setContentView(content);

        RecyclerView list = content.findViewById(R.id.callbackList);
        TextView emptyView = content.findViewById(R.id.callbackEmpty);
        TextView titleView = content.findViewById(R.id.callbackTitle);
        View closeView = content.findViewById(R.id.callbackClose);

        list.setLayoutManager(new LinearLayoutManager(context));
        CallbackAdapter adapter = new CallbackAdapter(reminder -> {
            CallbackRepository.get(context).markDone(reminder.id, new RepositoryCallback<Boolean>() {
                @Override
                public void onSuccess(Boolean result) {
                    // 仅标记当前条已完成，由 LiveData 自动刷新剩余提醒
                }

                @Override
                public void onError(Throwable error) {
                    // 保留弹窗，避免误关正在处理的其余提醒
                }
            });
        }, reminder -> {
            dialog.dismiss();
            if (dialListener != null) {
                dialListener.onDial(reminder);
            }
        });
        list.setAdapter(adapter);

        androidx.lifecycle.LiveData<List<CallbackReminderEntity>> pendingLive =
                CallbackRepository.get(context).observePending();
        androidx.lifecycle.Observer<List<CallbackReminderEntity>> observer = reminders -> {
            if (!dialog.isShowing()) {
                return;
            }
            List<CallbackReminderEntity> data = reminders == null ? new ArrayList<>() : reminders;
            adapter.submit(data);
            titleView.setText("预约回拨与待跟进（" + data.size() + "）");
            emptyView.setVisibility(data.isEmpty() ? View.VISIBLE : View.GONE);
            list.setVisibility(data.isEmpty() ? View.GONE : View.VISIBLE);
        };
        if (context instanceof androidx.lifecycle.LifecycleOwner) {
            pendingLive.observe((androidx.lifecycle.LifecycleOwner) context, observer);
        } else {
            pendingLive.observeForever(observer);
        }
        dialog.setOnDismissListener(d -> pendingLive.removeObserver(observer));

        closeView.setOnClickListener(v -> dialog.dismiss());
        dialog.show();
    }

    private static final class CallbackAdapter extends RecyclerView.Adapter<CallbackAdapter.Holder> {

        private final List<CallbackReminderEntity> items = new ArrayList<>();
        private final OnDoneListener doneListener;
        private final OnDialListener dialListener;

        CallbackAdapter(OnDoneListener doneListener, OnDialListener dialListener) {
            this.doneListener = doneListener;
            this.dialListener = dialListener;
        }

        void submit(List<CallbackReminderEntity> data) {
            items.clear();
            items.addAll(data);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_callback_reminder, parent, false);
            return new Holder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            CallbackReminderEntity item = items.get(position);
            holder.name.setText(item.customerName);
            holder.phone.setText(PhoneUtil.mask(item.phone));
            holder.time.setText(TimeUtil.formatRelative(item.remindAt));
            holder.reason.setText(item.reason);
            holder.done.setOnClickListener(v -> doneListener.onDone(item));
            holder.dial.setOnClickListener(v -> dialListener.onDial(item));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        interface OnDoneListener {
            void onDone(CallbackReminderEntity reminder);
        }

        static final class Holder extends RecyclerView.ViewHolder {
            final TextView name;
            final TextView phone;
            final TextView time;
            final TextView reason;
            final TextView done;
            final TextView dial;

            Holder(@NonNull View itemView) {
                super(itemView);
                name = itemView.findViewById(R.id.callbackName);
                phone = itemView.findViewById(R.id.callbackPhone);
                time = itemView.findViewById(R.id.callbackTime);
                reason = itemView.findViewById(R.id.callbackReason);
                done = itemView.findViewById(R.id.callbackDone);
                dial = itemView.findViewById(R.id.callbackDial);
            }
        }
    }
}
