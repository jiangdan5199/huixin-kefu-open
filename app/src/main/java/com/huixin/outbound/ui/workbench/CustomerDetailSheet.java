package com.huixin.outbound.ui.workbench;

import android.content.Context;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.databinding.WbItemNoteBinding;
import com.huixin.outbound.databinding.WbItemSlotBinding;
import com.huixin.outbound.databinding.WbSheetCustomerDetailBinding;
import com.huixin.outbound.util.PhoneUtil;

import java.util.List;
import java.util.Map;

/**
 * 客户详情半屏弹窗：展示客户变量与跟进记录，并提供「立即外呼」入口。
 */
public final class CustomerDetailSheet {

    public interface OnDialListener {
        void onDial(CustomerEntity customer);
    }

    private static final String NO_VARS = "暂无客户变量";
    private static final String NO_NOTES = "暂无跟进记录";

    private CustomerDetailSheet() {
    }

    public static void show(Context context, CustomerEntity customer, OnDialListener listener) {
        if (context == null || customer == null) {
            return;
        }
        BottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        WbSheetCustomerDetailBinding binding = WbSheetCustomerDetailBinding.inflate(
                LayoutInflater.from(context));
        dialog.setContentView(binding.getRoot());

        binding.csdName.setText(TextUtils.isEmpty(customer.name) ? "未命名客户" : customer.name);
        IntentGradeChip.apply(binding.csdGrade, customer.intentGrade);
        binding.csdPhone.setText(PhoneUtil.mask(customer.phone));
        String status = TextUtils.isEmpty(customer.followStatus) ? "未跟进" : customer.followStatus;
        String tag = TextUtils.isEmpty(customer.tag) ? "" : " · " + customer.tag;
        boolean blocked = com.huixin.outbound.service.call.CustomerDncPolicy.isBlocked(customer);
        binding.csdStatus.setText((blocked ? "外呼状态：禁止外呼 · " : "跟进状态：") + status + tag);
        if (blocked) {
            binding.csdDial.setBackgroundResource(R.drawable.bg_btn_neutral);
            binding.csdDial.setText("已禁止外呼");
            binding.csdDial.setTextColor(context.getColor(R.color.semantic_danger));
        }

        Map<String, String> vars = CallJsonParser.parseSlots(customer.customVarsJson);
        binding.csdVars.removeAllViews();
        if (vars.isEmpty()) {
            binding.csdVars.addView(placeholder(context, binding.csdVars, NO_VARS));
        } else {
            for (Map.Entry<String, String> entry : vars.entrySet()) {
                WbItemSlotBinding row = WbItemSlotBinding.inflate(LayoutInflater.from(context),
                        binding.csdVars, false);
                row.slotKey.setText(entry.getKey());
                row.slotValue.setText(entry.getValue());
                binding.csdVars.addView(row.getRoot());
            }
        }

        List<String> notes = CallJsonParser.parseNotes(customer.notesJson);
        binding.csdNotes.removeAllViews();
        if (notes.isEmpty()) {
            binding.csdNotes.addView(placeholder(context, binding.csdNotes, NO_NOTES));
        } else {
            for (String note : notes) {
                binding.csdNotes.addView(placeholder(context, binding.csdNotes, note));
            }
        }

        binding.csdDial.setOnClickListener(v -> {
            dialog.dismiss();
            if (listener != null) {
                listener.onDial(customer);
            }
        });
        binding.csdClose.setOnClickListener(v -> dialog.dismiss());
        dialog.show();
    }

    private static View placeholder(Context context, ViewGroup parent, String text) {
        WbItemNoteBinding row = WbItemNoteBinding.inflate(LayoutInflater.from(context), parent, false);
        row.noteText.setText(text);
        return row.getRoot();
    }
}
