package com.huixin.outbound.ui.crm;

import android.content.Context;
import android.view.LayoutInflater;
import android.widget.Toast;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.databinding.CrmSheetFormBinding;
import com.huixin.outbound.ui.common.ActionSheetPickerDialog;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 客户新建 / 编辑底部弹窗。
 */
public final class CustomerFormSheet {

    public interface OnSavedListener {
        void onSaved(long customerId);
    }

    private CustomerFormSheet() {
    }

    /**
     * @param existing 为 null 表示新建客户
     */
    public static void show(Context context, CustomerEntity existing, OnSavedListener listener) {
        if (context == null) {
            return;
        }
        final boolean isNew = existing == null;
        HuixinBottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        CrmSheetFormBinding binding = CrmSheetFormBinding.inflate(LayoutInflater.from(context));
        dialog.setContentView(binding.getRoot());
        dialog.expandOnShow();

        binding.crmFormTitle.setText(isNew ? "新增客户" : "修改客户资料");
        binding.crmFormSave.setText(isNew ? "保存客户" : "保存修改");

        final String[] gradeCode = {isNew ? CrmOptions.defaultGrade(context) : gradeOf(existing.intentGrade)};
        final String[] followStatus = {isNew ? firstFollowStatus(context) : safe(existing.followStatus)};
        Map<String, String> vars = isNew
                ? new LinkedHashMap<>() : JsonUtil.toStringMap(existing.customVarsJson);

        if (!isNew) {
            binding.crmFormName.setText(existing.name);
            binding.crmFormPhone.setText(existing.phone);
            binding.crmFormTag.setText(existing.tag);
            binding.crmFormCity.setText(firstNonEmpty(vars.get("城市"), vars.get("所在城市")));
            binding.crmFormBudget.setText(firstNonEmpty(vars.get("预算"), vars.get("开店预算")));
            binding.crmFormSource.setText(safe(vars.get("来源")));
        } else {
            binding.crmFormSource.setText("手动录入");
        }
        binding.crmFormGradeValue.setText(CrmOptions.gradeLabel(gradeCode[0]));
        binding.crmFormFollowValue.setText(followStatus[0].isEmpty() ? "请选择" : followStatus[0]);

        binding.crmFormGradeRow.setOnClickListener(v -> {
            List<ActionSheetPickerDialog.Option> options = new ArrayList<>();
            String current = "";
            for (String option : CrmOptions.gradeOptions(context)) {
                String code = CrmOptions.gradeCodeOf(option);
                if (code.isEmpty()) {
                    continue;
                }
                if (code.equals(gradeCode[0])) {
                    current = option;
                }
                options.add(new ActionSheetPickerDialog.Option(option, option));
            }
            ActionSheetPickerDialog.show(context, "选择意向等级", "", options, current, option -> {
                gradeCode[0] = CrmOptions.gradeCodeOf(option.value);
                binding.crmFormGradeValue.setText(CrmOptions.gradeLabel(gradeCode[0]));
            });
        });

        binding.crmFormFollowRow.setOnClickListener(v -> {
            String[] statuses = CrmOptions.followStatusOptions(context);
            ActionSheetPickerDialog.show(context, "选择跟进状态", "",
                    ActionSheetPickerDialog.optionsOf(statuses), followStatus[0], option -> {
                        followStatus[0] = option.value;
                        binding.crmFormFollowValue.setText(option.value);
                    });
        });

        binding.crmFormClose.setOnClickListener(v -> dialog.dismiss());
        binding.crmFormCancel.setOnClickListener(v -> dialog.dismiss());
        binding.crmFormSave.setOnClickListener(v -> {
            String name = text(binding.crmFormName.getText());
            String phone = PhoneUtil.normalize(text(binding.crmFormPhone.getText()));
            if (name.isEmpty()) {
                Toast.makeText(context, "请输入客户姓名", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!PhoneUtil.isValid(phone)) {
                Toast.makeText(context, "请输入有效的手机号", Toast.LENGTH_SHORT).show();
                return;
            }

            CustomerEntity entity = new CustomerEntity();
            if (!isNew) {
                entity.id = existing.id;
                entity.createdAt = existing.createdAt;
                entity.lastCallAt = existing.lastCallAt;
                entity.notesJson = existing.notesJson;
                entity.doNotCall = existing.doNotCall;
                entity.dncReason = existing.dncReason;
            }
            entity.name = name;
            entity.phone = phone;
            entity.intentGrade = gradeCode[0];
            entity.followStatus = followStatus[0];
            entity.tag = text(binding.crmFormTag.getText());

            Map<String, String> updatedVars = new LinkedHashMap<>(vars);
            updatedVars.remove("所在城市");
            updatedVars.remove("开店预算");
            putIfPresent(updatedVars, "城市", text(binding.crmFormCity.getText()));
            putIfPresent(updatedVars, "预算", text(binding.crmFormBudget.getText()));
            putIfPresent(updatedVars, "来源", text(binding.crmFormSource.getText()));
            entity.customVarsJson = JsonUtil.fromStringMap(updatedVars);

            String note = text(binding.crmFormNote.getText());
            if (!note.isEmpty()) {
                List<CustomerNote> notes = new ArrayList<>(CustomerNote.parse(entity.notesJson));
                notes.add(0, new CustomerNote(note, TimeUtil.now()));
                entity.notesJson = CustomerNote.serialize(notes);
            }

            CustomerRepository.get(context).save(entity, new RepositoryCallback<Long>() {
                @Override
                public void onSuccess(Long result) {
                    long id = result == null ? 0L : result;
                    if (id <= 0) {
                        Toast.makeText(context, "该手机号已存在，请直接修改既有客户", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (!isNew) {
                        existing.name = entity.name;
                        existing.phone = entity.phone;
                        existing.intentGrade = entity.intentGrade;
                        existing.followStatus = entity.followStatus;
                        existing.doNotCall = entity.doNotCall;
                        existing.dncReason = entity.dncReason;
                        existing.tag = entity.tag;
                        existing.customVarsJson = entity.customVarsJson;
                        existing.notesJson = entity.notesJson;
                    }
                    dialog.dismiss();
                    Toast.makeText(context, isNew ? "已新增客户" : "资料已修改", Toast.LENGTH_SHORT).show();
                    if (listener != null) {
                        listener.onSaved(id);
                    }
                }

                @Override
                public void onError(Throwable error) {
                    Toast.makeText(context, error == null || error.getMessage() == null
                            ? "保存失败" : error.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
        });
        dialog.show();
    }

    private static String firstFollowStatus(Context context) {
        String[] statuses = CrmOptions.followStatusOptions(context);
        return statuses.length == 0 ? "" : statuses[0];
    }

    private static String gradeOf(String intentGrade) {
        return safe(CrmOptions.gradeCodeOf(intentGrade));
    }

    private static String firstNonEmpty(String primary, String fallback) {
        String p = safe(primary).trim();
        return p.isEmpty() ? safe(fallback).trim() : p;
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String text(CharSequence value) {
        return value == null ? "" : value.toString().trim();
    }

    private static void putIfPresent(Map<String, String> target, String key, String value) {
        if (value.isEmpty()) {
            target.remove(key);
        } else {
            target.put(key, value);
        }
    }
}
