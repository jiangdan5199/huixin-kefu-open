package com.huixin.outbound.ui.crm;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.databinding.CrmSheetNoteItemBinding;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户跟进记录列表适配器。
 */
class CustomerNoteAdapter extends RecyclerView.Adapter<CustomerNoteAdapter.Holder> {

    private final List<CustomerNote> items = new ArrayList<>();

    void submit(List<CustomerNote> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(CrmSheetNoteItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        CustomerNote note = items.get(position);
        holder.binding.crmNoteText.setText(note.text);
        if (note.createdAt > 0) {
            holder.binding.crmNoteTime.setVisibility(View.VISIBLE);
            holder.binding.crmNoteTime.setText(TimeUtil.formatRelative(note.createdAt));
        } else {
            holder.binding.crmNoteTime.setVisibility(View.GONE);
        }
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final CrmSheetNoteItemBinding binding;

        Holder(@NonNull CrmSheetNoteItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
