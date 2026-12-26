package com.huixin.outbound.ui.kb;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.KnowledgeChunkEntity;
import com.huixin.outbound.data.db.entity.KnowledgeDocEntity;
import com.huixin.outbound.data.repository.KnowledgeRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.databinding.KbFragmentKnowledgeBaseBinding;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.common.ConfirmDialog;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.DocTextExtractor;
import com.huixin.outbound.util.Logger;

import java.util.List;

/**
 * 业务知识库：文档检索、分类筛选、分页浏览、SAF 上传解析、手动 FAQ 与召回测试。
 */
public class KnowledgeBaseFragment extends BaseFragment implements KbDocAdapter.Listener {

    private static final String TAG = "KnowledgeBase";
    private static final int PAGE_SIZE = 4;
    private static final long MAX_FILE_BYTES = 10L * 1024L * 1024L;
    private static final long SEARCH_DELAY_MS = 300L;
    private static final long RELOAD_GUARD_MS = 500L;
    private static final String[] UPLOAD_MIME_TYPES = {
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/msword",
            "text/csv",
            "text/plain",
            "text/markdown"
    };

    private final Handler searchHandler = new Handler(Looper.getMainLooper());
    private final Runnable searchRunnable = this::reload;

    private KbFragmentKnowledgeBaseBinding binding;
    private KbDocAdapter adapter;
    private String[] categories = new String[0];
    private String keyword = "";
    private String category = "";
    private int page = 1;
    private int reloadToken;
    private int enabledCount;
    private long lastLoadAt;

    private final ActivityResultLauncher<String[]> uploadLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onDocumentPicked);

    private final TextWatcher searchWatcher = new TextWatcher() {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            searchHandler.removeCallbacks(searchRunnable);
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
            keyword = s == null ? "" : s.toString().trim();
        }

        @Override
        public void afterTextChanged(Editable s) {
            page = 1;
            searchHandler.removeCallbacks(searchRunnable);
            searchHandler.postDelayed(searchRunnable, SEARCH_DELAY_MS);
        }
    };

    @Override
    public boolean showsBottomNav() {
        return false;
    }

    @Override
    public boolean showsHeaderActions() {
        return false;
    }

    @Override
    public String pageTitle() {
        return "业务知识库";
    }

    @Override
    public String pageSubtitle() {
        return enabledCount + " 份已生效";
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = KbFragmentKnowledgeBaseBinding.inflate(inflater, container, false);
        com.huixin.outbound.ui.common.WindowInsetsHelper.applyBottomInset(binding.getRoot());
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        Context context = requireContext();
        categories = KbCategories.options(context);

        adapter = new KbDocAdapter(this);
        binding.kbList.setLayoutManager(new LinearLayoutManager(context));
        binding.kbList.setHasFixedSize(false);
        binding.kbList.setAdapter(adapter);
        binding.kbPager.setOnPageChangeListener(newPage -> {
            page = newPage;
            reload();
        });

        binding.kbSearch.addTextChangedListener(searchWatcher);
        binding.kbUpload.setOnClickListener(v -> uploadLauncher.launch(UPLOAD_MIME_TYPES));
        binding.kbFaq.setOnClickListener(v -> KbDocFormSheet.show(context, null, this::onDocSaved));
        binding.kbRecall.setOnClickListener(v -> KbRecallTestSheet.show(context, keyword, this::reload));
        binding.kbEmpty.bind(R.drawable.ic_book_open, "暂无知识库文档",
                "上传 PDF / Word / CSV / TXT / MD，或手动录入 FAQ",
                "上传文档", v -> uploadLauncher.launch(UPLOAD_MIME_TYPES));

        buildCategoryBar();

        KnowledgeRepository.get(context).observeAllDocs().observe(getViewLifecycleOwner(), docs -> {
            int count = 0;
            if (docs != null) {
                for (KnowledgeDocEntity doc : docs) {
                    if (doc.enabled) {
                        count++;
                    }
                }
            }
            enabledCount = count;
            refreshHeaderSubtitle();
        });

        reload();
    }

    /** 数据变化后同步顶栏副标题（MainActivity 仅在导航切换时刷新顶栏）。 */
    private void refreshHeaderSubtitle() {
        FragmentActivity activity = getActivity();
        if (activity == null || !isAdded()) {
            return;
        }
        Fragment current = activity.getSupportFragmentManager().findFragmentById(R.id.contentContainer);
        if (current != this) {
            return;
        }
        TextView subtitle = activity.findViewById(R.id.headerSubtitle);
        if (subtitle == null) {
            return;
        }
        String text = pageSubtitle();
        subtitle.setText(text);
        subtitle.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    @Override
    public void onPageShown() {
        if (System.currentTimeMillis() - lastLoadAt > RELOAD_GUARD_MS) {
            reload();
        }
    }

    @Override
    public void onDestroyView() {
        searchHandler.removeCallbacks(searchRunnable);
        if (binding != null) {
            binding.kbSearch.removeTextChangedListener(searchWatcher);
        }
        binding = null;
        adapter = null;
        super.onDestroyView();
    }

    // ---------------- 列表与分页 ----------------

    private void reload() {
        if (binding == null || !isAdded()) {
            return;
        }
        lastLoadAt = System.currentTimeMillis();
        final int token = ++reloadToken;
        final Context context = requireContext();
        final String currentKeyword = keyword;
        final String currentCategory = category;
        final int targetPage = page;
        final KnowledgeRepository repository = KnowledgeRepository.get(context);

        repository.countDocPage(currentKeyword, currentCategory, new RepositoryCallback<Integer>() {
            @Override
            public void onSuccess(Integer total) {
                if (binding == null || token != reloadToken) {
                    return;
                }
                int count = total == null ? 0 : total;
                int totalPages = Math.max(1, (int) Math.ceil(count / (double) PAGE_SIZE));
                if (targetPage > totalPages) {
                    page = totalPages;
                    reload();
                    return;
                }
                repository.loadDocPage(currentKeyword, currentCategory, targetPage, PAGE_SIZE,
                        new RepositoryCallback<List<KnowledgeDocEntity>>() {
                            @Override
                            public void onSuccess(List<KnowledgeDocEntity> docs) {
                                if (binding == null || adapter == null || token != reloadToken) {
                                    return;
                                }
                                adapter.submit(docs);
                                boolean empty = docs == null || docs.isEmpty();
                                setVisible(binding.kbEmpty, empty);
                                setVisible(binding.kbList, !empty);
                                setVisible(binding.kbPager, !empty);
                                binding.kbPager.bind(targetPage, count, PAGE_SIZE);
                            }

                            @Override
                            public void onError(Throwable error) {
                                if (token == reloadToken) {
                                    toastError(error);
                                }
                            }
                        });
            }

            @Override
            public void onError(Throwable error) {
                if (token == reloadToken) {
                    toastError(error);
                }
            }
        });
    }

    private void buildCategoryBar() {
        LinearLayout bar = binding.kbCategoryBar;
        bar.removeAllViews();
        addCategoryChip(bar, "全部", "");
        for (String option : categories) {
            addCategoryChip(bar, option, option);
        }
        updateCategorySelection();
    }

    private void addCategoryChip(LinearLayout bar, String label, String value) {
        Context context = requireContext();
        TextView tab = new TextView(context);
        LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32));
        params.setMarginEnd(dp(16));
        tab.setLayoutParams(params);
        tab.setGravity(Gravity.CENTER);
        tab.setPadding(dp(2), 0, dp(2), 0);
        tab.setText(label);
        tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tab.setTag(value);
        tab.setOnClickListener(v -> {
            category = value;
            page = 1;
            updateCategorySelection();
            reload();
        });
        bar.addView(tab);
    }

    private void updateCategorySelection() {
        if (binding == null) {
            return;
        }
        LinearLayout bar = binding.kbCategoryBar;
        int brand = ContextCompat.getColor(bar.getContext(), R.color.brand_primary);
        int muted = ContextCompat.getColor(bar.getContext(), R.color.ink_secondary);
        for (int index = 0; index < bar.getChildCount(); index++) {
            View child = bar.getChildAt(index);
            if (!(child instanceof TextView)) {
                continue;
            }
            TextView tab = (TextView) child;
            boolean selected = category.equals(tab.getTag());
            tab.setTextColor(selected ? brand : muted);
            tab.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            // 设计稿：选中项底部 2dp 品牌色指示线
            GradientDrawable line = new GradientDrawable();
            line.setColor(selected ? brand : Color.TRANSPARENT);
            line.setSize(0, dp(2));
            LayerDrawable layer = new LayerDrawable(new Drawable[]{line});
            layer.setLayerInset(0, 0, dp(30), 0, 0);
            tab.setBackground(layer);
        }
    }

    // ---------------- 卡片交互 ----------------

    @Override
    public void onPreview(KnowledgeDocEntity doc) {
        if (isAdded()) {
            KbDocPreviewSheet.show(requireContext(), doc);
        }
    }

    @Override
    public void onEdit(KnowledgeDocEntity doc) {
        if (isAdded()) {
            KbDocFormSheet.show(requireContext(), doc, this::onDocSaved);
        }
    }

    @Override
    public void onDelete(KnowledgeDocEntity doc) {
        if (isAdded()) {
            confirmDelete(doc);
        }
    }

    @Override
    public void onToggle(KnowledgeDocEntity doc, boolean enabled) {
        if (!isAdded()) {
            return;
        }
        KnowledgeRepository.get(requireContext()).setEnabled(doc.id, enabled, new RepositoryCallback<Boolean>() {
            @Override
            public void onSuccess(Boolean result) {
                toast(enabled ? "已启用" : "已停用");
                reload();
            }

            @Override
            public void onError(Throwable error) {
                toastError(error);
                reload();
            }
        });
    }

    private void confirmDelete(KnowledgeDocEntity doc) {
        ConfirmDialog.show(requireContext(), "删除知识条目",
                "确定要删除「" + doc.title + "」吗？其全部切片将一并移除且无法恢复。",
                getString(R.string.common_delete), true, () -> {
                    KnowledgeRepository.get(requireContext()).deleteDoc(doc.id, new RepositoryCallback<Boolean>() {
                        @Override
                        public void onSuccess(Boolean result) {
                            toast("已删除");
                            reload();
                        }

                        @Override
                        public void onError(Throwable error) {
                            toastError(error);
                        }
                    });
                });
    }

    private void onDocSaved(long docId) {
        toast("知识条目已保存");
        page = 1;
        reload();
    }

    // ---------------- 文档上传与解析 ----------------

    private void onDocumentPicked(@Nullable Uri uri) {
        if (uri == null || !isAdded()) {
            return;
        }
        final Context appContext = requireContext().getApplicationContext();
        final String targetCategory = defaultCategory();
        toast("正在解析文档…");
        AppExecutors.io().execute(() -> {
            try {
                long size = resolveFileSize(appContext, uri);
                if (size > MAX_FILE_BYTES) {
                    AppExecutors.runOnMain(() -> toast("文件超过 10 MB，请拆分后再上传"));
                    return;
                }
                String fileName = resolveDisplayName(appContext, uri);
                String text = DocTextExtractor.extract(appContext, uri);
                final List<KnowledgeChunkEntity> chunks = KbChunkFactory.build(KbChunkFactory.splitText(text));
                if (chunks.isEmpty()) {
                    AppExecutors.runOnMain(() -> toast("未从文档中提取到可用内容"));
                    return;
                }
                KnowledgeDocEntity doc = new KnowledgeDocEntity();
                doc.title = KbChunkFactory.titleOf(fileName);
                doc.category = targetCategory;
                doc.docType = KbChunkFactory.docTypeOf(fileName);
                doc.sourceUri = uri.toString();
                doc.contentPreview = KbChunkFactory.previewOf(text);
                doc.enabled = true;
                Logger.i(TAG, "document parsed: name=" + fileName + " chunks=" + chunks.size());

                KnowledgeRepository.get(appContext).saveDoc(doc, chunks, new RepositoryCallback<Long>() {
                    @Override
                    public void onSuccess(Long docId) {
                        toast("文档解析完成，已入库 " + chunks.size() + " 个切片");
                        page = 1;
                        reload();
                    }

                    @Override
                    public void onError(Throwable error) {
                        toastError(error);
                    }
                });
            } catch (Throwable error) {
                Logger.w(TAG, "文档解析失败", error);
                AppExecutors.runOnMain(() -> toastError(error));
            }
        });
    }

    private String defaultCategory() {
        if (!category.isEmpty()) {
            return category;
        }
        return KbCategories.defaultCategory(requireContext());
    }

    private static long resolveFileSize(Context context, Uri uri) {
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver()
                    .query(uri, new String[]{OpenableColumns.SIZE}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (index >= 0 && !cursor.isNull(index)) {
                    return cursor.getLong(index);
                }
            }
        } catch (Throwable error) {
            Logger.w(TAG, "读取文件大小失败，按未知大小处理", error);
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return 0L;
    }

    private static String resolveDisplayName(Context context, Uri uri) {
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver()
                    .query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0 && !cursor.isNull(index)) {
                    String name = cursor.getString(index);
                    if (name != null && !name.trim().isEmpty()) {
                        return name.trim();
                    }
                }
            }
        } catch (Throwable error) {
            Logger.w(TAG, "读取文件名失败，改用路径推断", error);
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        String segment = uri.getLastPathSegment();
        return segment == null ? "未命名文档" : segment;
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }
}
