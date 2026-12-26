package com.huixin.outbound.ui.crm;

import android.content.Context;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.databinding.CrmSheetDetailBinding;
import com.huixin.outbound.util.FormatUtil;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 客户详情弹窗：基本信息 + 自定义变量 + 跟进记录（可新增）+ 立即外呼。
 */
public final class CustomerDetailSheet {

    public interface OnDialListener {
        void onDial(CustomerEntity customer);
    }

    public interface OnOpenRecordListener {
        void onOpenRecord(long recordId);
    }

    public interface OnEditedListener {
        void onEdited(CustomerEntity customer);
    }

    private CustomerDetailSheet() {
    }

    public static void show(Context context, CustomerEntity customer, OnDialListener dialListener,
                            OnOpenRecordListener recordListener) {
        show(context, customer, dialListener, recordListener, null);
    }

    public static void show(Context context, CustomerEntity customer, OnDialListener dialListener,
                            OnOpenRecordListener recordListener, OnEditedListener editedListener) {
        if (context == null || customer == null) {
            return;
        }
        HuixinBottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        CrmSheetDetailBinding binding = CrmSheetDetailBinding.inflate(LayoutInflater.from(context));
        dialog.setContentView(binding.getRoot());
        dialog.expandOnShow();

        binding.crmDetailName.setText(FormatUtil.orDash(customer.name));
        CrmOptions.applyGradeChip(binding.crmDetailGrade, customer.intentGrade);
        binding.crmDetailMeta.setText(PhoneUtil.mask(customer.phone)
                + (customer.tag == null || customer.tag.isEmpty() ? "" : " · " + customer.tag));

        binding.crmDetailBase.removeAllViews();
        addRow(context, binding.crmDetailBase, "客户姓名", FormatUtil.orDash(customer.name));
        addRow(context, binding.crmDetailBase, "手机号", PhoneUtil.mask(customer.phone));
        addRow(context, binding.crmDetailBase, "意向等级", CrmOptions.gradeLabel(customer.intentGrade));
        addRow(context, binding.crmDetailBase, "跟进状态", FormatUtil.orDash(customer.followStatus));
        if (com.huixin.outbound.service.call.CustomerDncPolicy.isBlocked(customer)) {
            addRow(context, binding.crmDetailBase, "外呼限制",
                    com.huixin.outbound.service.call.CustomerDncPolicy.blockReason(customer));
        }
        addRow(context, binding.crmDetailBase, "标签", FormatUtil.orDash(customer.tag));
        addRow(context, binding.crmDetailBase, "最近通话", customer.lastCallAt > 0
                ? TimeUtil.formatRelative(customer.lastCallAt) : "未拨打");

        binding.crmDetailVars.removeAllViews();
        Map<String, String> vars = JsonUtil.toStringMap(customer.customVarsJson);
        if (vars.isEmpty()) {
            addRow(context, binding.crmDetailVars, "自定义变量", "—");
        } else {
            for (Map.Entry<String, String> entry : vars.entrySet()) {
                addRow(context, binding.crmDetailVars, entry.getKey(), FormatUtil.orDash(entry.getValue()));
            }
        }

        CustomerNoteAdapter noteAdapter = new CustomerNoteAdapter();
        binding.crmDetailNotes.setLayoutManager(new LinearLayoutManager(context));
        binding.crmDetailNotes.setAdapter(noteAdapter);
        Runnable refreshNotes = () -> {
            List<CustomerNote> notes = CustomerNote.parse(customer.notesJson);
            noteAdapter.submit(notes);
            binding.crmDetailNotesEmpty.setVisibility(notes.isEmpty() ? View.VISIBLE : View.GONE);
            binding.crmDetailNotes.setVisibility(notes.isEmpty() ? View.GONE : View.VISIBLE);
        };
        refreshNotes.run();

        binding.crmDetailNoteAdd.setOnClickListener(v -> {
            String text = binding.crmDetailNoteInput.getText() == null
                    ? "" : binding.crmDetailNoteInput.getText().toString().trim();
            if (text.isEmpty()) {
                Toast.makeText(context, "请输入跟进内容", Toast.LENGTH_SHORT).show();
                return;
            }
            List<CustomerNote> notes = new ArrayList<>(CustomerNote.parse(customer.notesJson));
            notes.add(0, new CustomerNote(text, TimeUtil.now()));
            final String updatedNotesJson = CustomerNote.serialize(notes);
            CustomerEntity pending = new CustomerEntity();
            pending.id = customer.id;
            pending.name = customer.name;
            pending.phone = customer.phone;
            pending.intentGrade = customer.intentGrade;
            pending.followStatus = customer.followStatus;
            pending.doNotCall = customer.doNotCall;
            pending.dncReason = customer.dncReason;
            pending.tag = customer.tag;
            pending.customVarsJson = customer.customVarsJson;
            pending.notesJson = updatedNotesJson;
            pending.lastCallAt = customer.lastCallAt;
            pending.createdAt = customer.createdAt;
            CustomerRepository.get(context).save(pending, new RepositoryCallback<Long>() {
                @Override
                public void onSuccess(Long result) {
                    customer.notesJson = updatedNotesJson;
                    if (dialog.isShowing()) {
                        binding.crmDetailNoteInput.setText("");
                        refreshNotes.run();
                    }
                    Toast.makeText(context, "已保存跟进记录", Toast.LENGTH_SHORT).show();
                }

                @Override
                public void onError(Throwable error) {
                    Toast.makeText(context, "保存跟进记录失败", Toast.LENGTH_SHORT).show();
                }
            });
        });

        binding.crmDetailClose.setOnClickListener(v -> dialog.dismiss());
        boolean blocked = com.huixin.outbound.service.call.CustomerDncPolicy.isBlocked(customer);
        if (blocked) {
            binding.crmDetailDial.setBackgroundResource(R.drawable.bg_btn_neutral);
            binding.crmDetailDial.setText("已禁呼（点编辑可恢复）");
            binding.crmDetailDial.setTextColor(context.getColor(R.color.semantic_danger));
        }
        binding.crmDetailEdit.setOnClickListener(v ->
                CustomerFormSheet.show(context, customer, savedId -> {
                    dialog.dismiss();
                    if (editedListener != null) {
                        editedListener.onEdited(customer);
                    }
                }));
        binding.crmDetailDial.setOnClickListener(v -> {
            dialog.dismiss();
            if (dialListener != null) {
                dialListener.onDial(customer);
            }
        });
        dialog.show();

        bindLatestRecord(context, customer, binding, dialog, recordListener);
    }

    /** 存在通话记录时展示「查看最近通话录音与意向详情」入口。 */
    private static void bindLatestRecord(Context context, CustomerEntity customer,
                                         CrmSheetDetailBinding binding, BottomSheetDialog dialog,
                                         OnOpenRecordListener recordListener) {
        if (recordListener == null) {
            return;
        }
        CallRepository.get(context).loadRecordByPhone(customer.phone,
                new RepositoryCallback<CallRecordEntity>() {
                    @Override
                    public void onSuccess(CallRecordEntity record) {
                        if (record == null || !dialog.isShowing()) {
                            return;
                        }
                        binding.crmDetailRecord.setVisibility(View.VISIBLE);
                        binding.crmDetailRecord.setText("查看最近通话录音与意向详情（最近通话 "
                                + TimeUtil.formatRelative(record.updatedAt) + "）");
                        binding.crmDetailRecord.setOnClickListener(v -> {
                            dialog.dismiss();
                            recordListener.onOpenRecord(record.id);
                        });
                    }

                    @Override
                    public void onError(Throwable error) {
                        Toast.makeText(context, "读取通话记录失败", Toast.LENGTH_SHORT).show();
                    }
                });
    }

    private static void addRow(Context context, LinearLayout parent, String label, String value) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(context, 4), 0, dp(context, 4));

        TextView labelView = new TextView(context);
        labelView.setText(label);
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        labelView.setTextColor(context.getColor(R.color.ink_muted));
        labelView.setLayoutParams(new LinearLayout.LayoutParams(dp(context, 84),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        row.addView(labelView);

        TextView valueView = new TextView(context);
        valueView.setText(value);
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        valueView.setTextColor(context.getColor(R.color.ink_primary));
        valueView.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(valueView);

        parent.addView(row);
    }

    private static int dp(Context context, int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics());
    }
}
