package com.huixin.outbound.ui.dialer;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.databinding.DialItemPickCustomerBinding;
import com.huixin.outbound.databinding.DialSheetPickCustomerBinding;
import com.huixin.outbound.ui.workbench.CallJsonParser;
import com.huixin.outbound.ui.workbench.IntentGradeChip;
import com.huixin.outbound.util.PhoneUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 选择外呼客户半屏弹窗：支持按姓名/手机号搜索，选中后回填姓名与号码。
 */
public final class CustomerPickerSheet {

    public interface OnCustomerPickedListener {
        void onCustomerPicked(CustomerEntity customer);
    }

    private static final int PAGE_SIZE = 20;
    private static final long SEARCH_DEBOUNCE_MS = 300L;

    private CustomerPickerSheet() {
    }

    public static void show(Context context, OnCustomerPickedListener listener) {
        if (context == null) {
            return;
        }
        BottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        DialSheetPickCustomerBinding binding = DialSheetPickCustomerBinding.inflate(
                LayoutInflater.from(context));
        dialog.setContentView(binding.getRoot());

        PickAdapter adapter = new PickAdapter(customer -> {
            dialog.dismiss();
            if (listener != null) {
                listener.onCustomerPicked(customer);
            }
        });
        binding.pickList.setLayoutManager(new LinearLayoutManager(context));
        binding.pickList.setAdapter(adapter);

        final Handler searchHandler = new Handler(Looper.getMainLooper());
        final String[] keyword = {""};
        final int[] page = {1};
        final Runnable[] searchTask = new Runnable[1];
        searchTask[0] = () -> loadCustomers(context, keyword[0], page[0], adapter, binding);
        searchTask[0].run();

        binding.pickPager.setOnPageChangeListener(newPage -> {
            page[0] = newPage;
            searchTask[0].run();
        });

        binding.pickSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                // 无需处理
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                // 无需处理
            }

            @Override
            public void afterTextChanged(Editable editable) {
                keyword[0] = editable == null ? "" : editable.toString().trim();
                page[0] = 1;
                searchHandler.removeCallbacks(searchTask[0]);
                searchHandler.postDelayed(searchTask[0], SEARCH_DEBOUNCE_MS);
            }
        });

        binding.pickClose.setOnClickListener(v -> dialog.dismiss());
        dialog.setOnDismissListener(d -> searchHandler.removeCallbacks(searchTask[0]));
        dialog.show();
    }

    private static void loadCustomers(Context context, String keyword, int page, PickAdapter adapter,
                                      DialSheetPickCustomerBinding binding) {
        CustomerRepository repository = CustomerRepository.get(context);
        repository.loadPage(keyword, "", page, PAGE_SIZE,
                new RepositoryCallback<List<CustomerEntity>>() {
                    @Override
                    public void onSuccess(List<CustomerEntity> customers) {
                        List<CustomerEntity> data = customers == null ? new ArrayList<>() : customers;
                        adapter.submit(data);
                        binding.pickEmpty.setVisibility(data.isEmpty() ? View.VISIBLE : View.GONE);
                        binding.pickList.setVisibility(data.isEmpty() ? View.GONE : View.VISIBLE);
                    }

                    @Override
                    public void onError(Throwable error) {
                        binding.pickEmpty.setVisibility(View.VISIBLE);
                        binding.pickEmpty.setText("客户加载失败，请稍后重试");
                        binding.pickList.setVisibility(View.GONE);
                        binding.pickPager.setVisibility(View.GONE);
                    }
                });
        repository.countPage(keyword, "", new RepositoryCallback<Integer>() {
            @Override
            public void onSuccess(Integer total) {
                int count = total == null ? 0 : total;
                binding.pickPager.setVisibility(count > PAGE_SIZE ? View.VISIBLE : View.GONE);
                binding.pickPager.bind(page, count, PAGE_SIZE);
            }

            @Override
            public void onError(Throwable error) {
                binding.pickPager.setVisibility(View.GONE);
            }
        });
    }

    private static final class PickAdapter extends RecyclerView.Adapter<PickAdapter.Holder> {

        private final List<CustomerEntity> items = new ArrayList<>();
        private final OnCustomerPickedListener listener;

        PickAdapter(OnCustomerPickedListener listener) {
            this.listener = listener;
        }

        void submit(List<CustomerEntity> data) {
            items.clear();
            if (data != null) {
                items.addAll(data);
            }
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            DialItemPickCustomerBinding binding = DialItemPickCustomerBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new Holder(binding);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            CustomerEntity item = items.get(position);
            holder.binding.pickName.setText(TextUtils.isEmpty(item.name) ? "未命名客户" : item.name);
            IntentGradeChip.apply(holder.binding.pickGrade, item.intentGrade);
            holder.binding.pickMeta.setText(buildMeta(item));
            holder.binding.getRoot().setOnClickListener(v -> {
                if (listener != null) {
                    listener.onCustomerPicked(item);
                }
            });
        }

        private String buildMeta(CustomerEntity item) {
            StringBuilder builder = new StringBuilder(PhoneUtil.mask(item.phone));
            if (com.huixin.outbound.service.call.CustomerDncPolicy.isBlocked(item)) {
                builder.append(" · 已禁呼");
            }
            Map<String, String> vars = CallJsonParser.parseSlots(item.customVarsJson);
            String city = vars.get("城市");
            if (city == null) {
                city = vars.get("所在城市");
            }
            if (!TextUtils.isEmpty(city)) {
                builder.append(" · ").append(city);
            }
            if (!TextUtils.isEmpty(item.followStatus)) {
                builder.append(" · ").append(item.followStatus);
            }
            return builder.toString();
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static final class Holder extends RecyclerView.ViewHolder {

            final DialItemPickCustomerBinding binding;

            Holder(@NonNull DialItemPickCustomerBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
