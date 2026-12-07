package com.huixin.outbound.ui.settings;

import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.huixin.outbound.databinding.SetFragmentSubPageBinding;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.main.MainNavigator;
import com.huixin.outbound.ui.main.NavArgs;

/**
 * 系统配置二级页容器：按 {@link NavArgs#SUB_TYPE} 装载权限、AI、质检或个人资料子页。
 */
public class SettingsSubPageFragment extends BaseFragment {

    /** 二级页内容契约。 */
    interface Page {
        View createView(LayoutInflater inflater, ViewGroup parent);

        /** 页面重新可见或权限/数据变化后刷新展示。 */
        void refresh();

        /** 页面离开时提交尚未落盘的输入。 */
        void flush();
    }

    private String type = MainNavigator.SUB_SETTINGS_ANDROID;
    private SetFragmentSubPageBinding binding;
    private Page page;

    private final ActivityResultLauncher<String[]> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                if (page != null) {
                    page.refresh();
                }
            });

    private final ActivityResultLauncher<String[]> avatarLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onAvatarPicked);

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Bundle args = getArguments();
        String argType = args == null ? null : args.getString(NavArgs.SUB_TYPE);
        if (argType != null && !argType.trim().isEmpty()) {
            type = argType;
        }
    }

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
        switch (type) {
            case MainNavigator.SUB_SETTINGS_AI:
                return "AI 模型与语音引擎";
            case MainNavigator.SUB_SETTINGS_QA:
                return "通话质检与隐私偏好";
            case MainNavigator.SUB_SETTINGS_PROFILE:
                return "个人资料与默认头像";
            case MainNavigator.SUB_SETTINGS_ANDROID:
            default:
                return "Android 7+ 权限与防频呼";
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = SetFragmentSubPageBinding.inflate(inflater, container, false);
        page = createPage(type);
        binding.setSubPageContainer.addView(page.createView(inflater, binding.setSubPageContainer));
        return binding.getRoot();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (page != null) {
            page.refresh();
        }
    }

    @Override
    public void onPause() {
        if (page != null) {
            page.flush();
        }
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        page = null;
        binding = null;
        super.onDestroyView();
    }

    private Page createPage(String pageType) {
        switch (pageType) {
            case MainNavigator.SUB_SETTINGS_AI:
                return new SettingsAiPage(this);
            case MainNavigator.SUB_SETTINGS_QA:
                return new SettingsQaPage(this);
            case MainNavigator.SUB_SETTINGS_PROFILE:
                return new SettingsProfilePage(this);
            case MainNavigator.SUB_SETTINGS_ANDROID:
            default:
                return new SettingsAndroidPage(this);
        }
    }

    // ---------------- 供子页调用 ----------------

    void requestPermissions(String[] permissions) {
        if (permissions != null && permissions.length > 0) {
            permissionLauncher.launch(permissions);
        }
    }

    void pickAvatar() {
        avatarLauncher.launch(new String[]{"image/*"});
    }

    void showToast(String message) {
        toast(message);
    }

    void showError(Throwable error) {
        toastError(error);
    }

    @Nullable
    MainNavigator navigator() {
        return nav();
    }

    private void onAvatarPicked(@Nullable Uri uri) {
        if (uri != null && page instanceof SettingsProfilePage) {
            ((SettingsProfilePage) page).onAvatarPicked(uri);
        }
    }
}
