package com.huixin.outbound.ui.agents;

import android.content.Context;
import android.text.Editable;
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
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.databinding.AgentSheetCustomerItemBinding;
import com.huixin.outbound.databinding.AgentSheetCustomerPickerBinding;
import com.huixin.outbound.ui.crm.CrmOptions;
import com.huixin.outbound.util.FormatUtil;
import com.huixin.outbound.util.PhoneUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 智能体「拨打」客户选择弹窗：分页检索客户库，选中后由调用方通过 {@link com.huixin.outbound.ui.dialer.OutboundDialHelper} 发起外呼。
 */
public final class AgentCustomerPickerSheet {

    public interface OnCustomerPickedListener {
        void onPicked(CustomerEntity customer);
    }

    private static final int PAGE_SIZE = 20;

    private final Context context;
    private final BottomSheetDialog dialog;
    private final AgentSheetCustomerPickerBinding binding;
    private final PickerAdapter adapter;
    private final OnCustomerPickedListener listener;
    private String keyword = "";
    private int page = 1;

    private AgentCustomerPickerSheet(Context context, AgentEntity agent, OnCustomerPickedListener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        this.dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        this.binding = AgentSheetCustomerPickerBinding.inflate(LayoutInflater.from(context));
        this.adapter = new PickerAdapter(customer -> {
            dialog.dismiss();
            if (this.listener != null) {
                this.listener.onPicked(customer);
            }
        });
        dialog.setContentView(binding.getRoot());
        binding.pickerSheetTitle.setText("选择拨打客户");
        binding.pickerSheetSubtitle.setText("将使用「" + FormatUtil.orDash(agent.shortName) + "」发起拨打");
    }

    public static void show(Context context, AgentEntity agent, OnCustomerPickedListener listener) {
        if (context == null || agent == null) {
            return;
        }
        new AgentCustomerPickerSheet(context, agent, listener).present();
    }

    private void present() {
        binding.pickerSheetList.setLayoutManager(new LinearLayoutManager(context));
        binding.pickerSheetList.setAdapter(adapter);
        binding.pickerSheetSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable editable) {
                keyword = editable == null ? "" : editable.toString();
                page = 1;
                load();
            }
        });
        binding.pickerSheetPager.setOnPageChangeListener(newPage -> {
            page = newPage;
            load();
        });
        binding.pickerSheetClose.setOnClickListener(v -> dialog.dismiss());
        load();
        dialog.show();
    }

    private void load() {
        CustomerRepository repository = CustomerRepository.get(context);
        repository.loadPage(keyword, "", page, PAGE_SIZE, new RepositoryCallback<List<CustomerEntity>>() {
            @Override
            public void onSuccess(List<CustomerEntity> result) {
                List<CustomerEntity> data = result == null ? new ArrayList<>() : result;
                adapter.submit(data);
                boolean empty = data.isEmpty();
                binding.pickerSheetEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
                binding.pickerSheetList.setVisibility(empty ? View.GONE : View.VISIBLE);
            }

            @Override
            public void onError(Throwable error) {
                adapter.submit(new ArrayList<>());
                binding.pickerSheetEmpty.setVisibility(View.VISIBLE);
                binding.pickerSheetList.setVisibility(View.GONE);
            }
        });
        repository.countPage(keyword, "", new RepositoryCallback<Integer>() {
            @Override
            public void onSuccess(Integer result) {
                binding.pickerSheetPager.bind(page, result == null ? 0 : result, PAGE_SIZE);
            }

            @Override
            public void onError(Throwable error) {
                binding.pickerSheetPager.bind(page, 0, PAGE_SIZE);
            }
        });
    }

    private static final class PickerAdapter extends RecyclerView.Adapter<PickerAdapter.Holder> {

        private final List<CustomerEntity> items = new ArrayList<>();
        private final OnCustomerPickedListener listener;

        PickerAdapter(OnCustomerPickedListener listener) {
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
            return new Holder(AgentSheetCustomerItemBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            CustomerEntity customer = items.get(position);
            holder.binding.pickerCustomerName.setText(FormatUtil.orDash(customer.name));
            holder.binding.pickerCustomerPhone.setText(PhoneUtil.mask(customer.phone)
                    + (customer.tag == null || customer.tag.isEmpty() ? "" : " · " + customer.tag));
            CrmOptions.applyGradeChip(holder.binding.pickerCustomerGrade, customer.intentGrade);
            holder.binding.pickerCustomerRoot.setOnClickListener(v -> listener.onPicked(customer));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static final class Holder extends RecyclerView.ViewHolder {
            final AgentSheetCustomerItemBinding binding;

            Holder(@NonNull AgentSheetCustomerItemBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
