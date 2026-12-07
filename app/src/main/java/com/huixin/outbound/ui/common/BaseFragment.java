package com.huixin.outbound.ui.common;

import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.huixin.outbound.ui.main.MainNavigator;

/**
 * 页面基类：统一导航入口与提示方法。
 */
public abstract class BaseFragment extends Fragment {

    @Nullable
    private MainNavigator navigator;

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        if (context instanceof MainNavigator) {
            navigator = (MainNavigator) context;
        }
    }

    @Override
    public void onDetach() {
        navigator = null;
        super.onDetach();
    }

    @Nullable
    protected MainNavigator nav() {
        return navigator;
    }

    protected void toast(String message) {
        Context context = getContext();
        if (context != null && message != null) {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
        }
    }

    protected void toastError(Throwable error) {
        String message = error == null || error.getMessage() == null ? "操作失败" : error.getMessage();
        toast(message);
    }

    protected void setVisible(View view, boolean visible) {
        if (view != null) {
            view.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    /** 子类可覆盖：返回当前页是否需要显示底部导航。 */
    public boolean showsBottomNav() {
        return true;
    }

    /** 子类可覆盖：返回当前页是否显示顶栏右侧「知识库 / 系统配置」入口。 */
    public boolean showsHeaderActions() {
        return true;
    }

    /** 子类可覆盖：返回页面标题。 */
    public String pageTitle() {
        return "";
    }

    /** 子类可覆盖：返回页面副标题。 */
    public String pageSubtitle() {
        return "";
    }

    /** 子类可覆盖：页面首次可见时调用（用于懒加载）。 */
    public void onPageShown() {
    }

    protected static Bundle argsOf(String key, long value) {
        Bundle bundle = new Bundle();
        bundle.putLong(key, value);
        return bundle;
    }
}
