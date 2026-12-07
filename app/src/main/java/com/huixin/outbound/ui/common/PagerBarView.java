package com.huixin.outbound.ui.common;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.huixin.outbound.R;

/**
 * 智能分页条：总页数 <= 1 时隐藏翻页按钮，仅显示居中「已显示全部 N 条记录」。
 */
public class PagerBarView extends LinearLayout {

    public interface OnPageChangeListener {
        void onPageChange(int newPage);
    }

    private TextView summary;
    private TextView prevButton;
    private TextView nextButton;
    private TextView pageIndicator;

    private int currentPage = 1;
    private int totalPages = 1;
    private int totalCount;
    private OnPageChangeListener listener;

    public PagerBarView(Context context) {
        this(context, null);
    }

    public PagerBarView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public PagerBarView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setOrientation(VERTICAL);
        LayoutInflater.from(context).inflate(R.layout.view_pager_bar, this, true);
        summary = findViewById(R.id.pagerSummary);
        prevButton = findViewById(R.id.pagerPrev);
        nextButton = findViewById(R.id.pagerNext);
        pageIndicator = findViewById(R.id.pagerIndicator);

        prevButton.setOnClickListener(v -> {
            if (currentPage > 1 && listener != null) {
                listener.onPageChange(currentPage - 1);
            }
        });
        nextButton.setOnClickListener(v -> {
            if (currentPage < totalPages && listener != null) {
                listener.onPageChange(currentPage + 1);
            }
        });
    }

    public void setOnPageChangeListener(OnPageChangeListener listener) {
        this.listener = listener;
    }

    /**
     * @param currentPage 当前页（从 1 开始）
     * @param totalCount  总记录数
     * @param pageSize    每页条数
     */
    public void bind(int currentPage, int totalCount, int pageSize) {
        this.currentPage = Math.max(1, currentPage);
        this.totalCount = Math.max(0, totalCount);
        this.totalPages = pageSize <= 0 ? 1 : Math.max(1, (int) Math.ceil(totalCount / (double) pageSize));

        if (totalPages <= 1) {
            prevButton.setVisibility(View.GONE);
            nextButton.setVisibility(View.GONE);
            pageIndicator.setVisibility(View.GONE);
            summary.setVisibility(View.VISIBLE);
            summary.setText(getContext().getString(R.string.common_all_displayed, totalCount));
        } else {
            summary.setVisibility(View.GONE);
            prevButton.setVisibility(View.VISIBLE);
            nextButton.setVisibility(View.VISIBLE);
            pageIndicator.setVisibility(View.VISIBLE);
            prevButton.setEnabled(currentPage > 1);
            nextButton.setEnabled(currentPage < totalPages);
            prevButton.setAlpha(currentPage > 1 ? 1f : 0.4f);
            nextButton.setAlpha(currentPage < totalPages ? 1f : 0.4f);
            pageIndicator.setText("共 " + this.totalCount + " 条 · " + currentPage + "/" + totalPages + " 页");
        }
    }

    public int getCurrentPage() {
        return currentPage;
    }
}
