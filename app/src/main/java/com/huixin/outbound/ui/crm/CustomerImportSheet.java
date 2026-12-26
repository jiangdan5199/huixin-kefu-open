package com.huixin.outbound.ui.crm;

import android.content.Context;
import android.net.Uri;
import android.view.LayoutInflater;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.databinding.CrmSheetImportBinding;

import java.util.List;

/**
 * 客户批量导入弹窗：CSV 经 SAF 选择后由宿主 Fragment 回调 {@link #importFrom(Uri)} 触发解析与入库。
 */
public final class CustomerImportSheet {

    public interface OnImportedListener {
        void onImported(CustomerRepository.ImportResult result);
    }

    private final Context context;
    private final BottomSheetDialog dialog;
    private final CrmSheetImportBinding binding;
    private final OnImportedListener listener;
    private boolean lastFromPaste;

    private CustomerImportSheet(Context context, Runnable pickCsv, OnImportedListener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        HuixinBottomSheetDialog bottomDialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        this.dialog = bottomDialog;
        this.binding = CrmSheetImportBinding.inflate(LayoutInflater.from(context));
        dialog.setContentView(binding.getRoot());
        bottomDialog.expandOnShow();
        binding.crmImportResult.setText("尚未选择文件");
        binding.crmImportPick.setOnClickListener(v -> {
            if (pickCsv != null) {
                pickCsv.run();
            }
        });
        binding.crmImportPasteSubmit.setOnClickListener(v -> importPastedText());
        binding.crmImportClose.setOnClickListener(v -> dialog.dismiss());
        binding.crmImportDone.setOnClickListener(v -> dialog.dismiss());
    }

    /**
     * @param pickCsv 由宿主 Fragment 提供的「打开系统文件选择器」动作
     * @return 弹窗实例，宿主在文件选择回调中调用 {@link #importFrom(Uri)}
     */
    public static CustomerImportSheet show(Context context, Runnable pickCsv, OnImportedListener listener) {
        if (context == null) {
            return null;
        }
        CustomerImportSheet sheet = new CustomerImportSheet(context, pickCsv, listener);
        sheet.dialog.show();
        return sheet;
    }

    /** 解析并导入所选 CSV 文件。 */
    public void importFrom(Uri uri) {
        if (uri == null) {
            return;
        }
        binding.crmImportResult.setText("正在解析文件…");
        CustomerBatchHelper.parseCsv(context, uri, new RepositoryCallback<CustomerBatchHelper.ParsedCsv>() {
            @Override
            public void onSuccess(CustomerBatchHelper.ParsedCsv parsed) {
                if (!parsed.headerRecognized) {
                    binding.crmImportResult.setText("未识别到「姓名 / 手机号」表头，请检查文件后重试");
                    return;
                }
                if (parsed.rows.isEmpty()) {
                    binding.crmImportResult.setText("解析 " + parsed.totalRows + " 行，未发现有效客户");
                    return;
                }
                importRows(parsed);
            }

            @Override
            public void onError(Throwable error) {
                binding.crmImportResult.setText("文件解析失败，请确认选择的是 CSV 文本文件");
            }
        });
    }

    private void importRows(CustomerBatchHelper.ParsedCsv parsed) {
        lastFromPaste = false;
        binding.crmImportResult.setText("解析到 " + parsed.rows.size() + " 位有效客户，正在入库…");
        importRows(parsed.rows);
    }

    /** 解析粘贴文本并入库。 */
    private void importPastedText() {
        String raw = binding.crmImportPaste.getText() == null
                ? "" : binding.crmImportPaste.getText().toString();
        List<CustomerEntity> rows = CustomerBatchHelper.parseFreeText(raw, "粘贴导入");
        if (rows.isEmpty()) {
            binding.crmImportResult.setText("未发现可导入的新手机号");
            return;
        }
        lastFromPaste = true;
        binding.crmImportResult.setText("解析到 " + rows.size() + " 位有效客户，正在入库…");
        importRows(rows);
    }

    private void importRows(List<CustomerEntity> rows) {
        CustomerRepository.get(context).importCustomers(rows,
                new RepositoryCallback<CustomerRepository.ImportResult>() {
                    @Override
                    public void onSuccess(CustomerRepository.ImportResult result) {
                        CustomerRepository.ImportResult stats = result == null
                                ? new CustomerRepository.ImportResult() : result;
                        binding.crmImportResult.setText("成功 " + stats.inserted + " 位 · 重复 "
                                + stats.skippedDuplicate + " 位 · 无效 " + stats.invalid + " 位");
                        if (lastFromPaste && stats.inserted > 0 && binding.crmImportPaste != null) {
                            binding.crmImportPaste.setText("");
                        }
                        if (listener != null) {
                            listener.onImported(stats);
                        }
                    }

                    @Override
                    public void onError(Throwable error) {
                        binding.crmImportResult.setText("导入失败，请稍后重试");
                    }
                });
    }
}
