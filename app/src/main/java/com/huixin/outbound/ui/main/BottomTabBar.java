package com.huixin.outbound.ui.main;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.huixin.outbound.R;

/**
 * 自定义底部导航：5 Tab，中间「外呼」为凸起渐变方块，通话中变为橙色并显示「通话中」。
 */
public class BottomTabBar extends LinearLayout {

    public interface OnTabSelectedListener {
        void onTabSelected(int tab);
    }

    private View[] tabRoots;
    private ImageView[] tabIcons;
    private TextView[] tabLabels;
    private FrameLayout dialerBadge;
    private ImageView dialerIcon;
    private TextView dialerLabel;

    private int selectedTab = MainNavigator.TAB_WORKBENCH;
    private boolean inCall;
    private OnTabSelectedListener listener;

    public BottomTabBar(Context context) {
        this(context, null);
    }

    public BottomTabBar(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public BottomTabBar(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setOrientation(VERTICAL);
        // 中间「拨打」按钮向上凸起，需允许子视图超出父容器边界，避免被裁切
        setClipChildren(false);
        setClipToPadding(false);
        LayoutInflater.from(context).inflate(R.layout.view_bottom_nav, this, true);
        tabRoots = new View[]{
                findViewById(R.id.tabWorkbench),
                findViewById(R.id.tabTasks),
                findViewById(R.id.tabDialer),
                findViewById(R.id.tabAgents),
                findViewById(R.id.tabCrm)
        };
        tabIcons = new ImageView[]{
                findViewById(R.id.tabWorkbenchIcon),
                findViewById(R.id.tabTasksIcon),
                findViewById(R.id.tabDialerIcon),
                findViewById(R.id.tabAgentsIcon),
                findViewById(R.id.tabCrmIcon)
        };
        tabLabels = new TextView[]{
                findViewById(R.id.tabWorkbenchLabel),
                findViewById(R.id.tabTasksLabel),
                findViewById(R.id.tabDialerLabel),
                findViewById(R.id.tabAgentsLabel),
                findViewById(R.id.tabCrmLabel)
        };
        dialerBadge = findViewById(R.id.tabDialerBadge);
        dialerIcon = tabIcons[MainNavigator.TAB_DIALER];
        dialerLabel = tabLabels[MainNavigator.TAB_DIALER];

        for (int i = 0; i < tabRoots.length; i++) {
            final int index = i;
            tabRoots[i].setOnClickListener(v -> {
                if (listener != null) {
                    listener.onTabSelected(index);
                }
            });
        }
        applyState();
    }

    public void setOnTabSelectedListener(OnTabSelectedListener listener) {
        this.listener = listener;
    }

    public void setSelectedTab(int tab) {
        if (tab < 0 || tab >= tabRoots.length) {
            return;
        }
        selectedTab = tab;
        applyState();
    }

    public int getSelectedTab() {
        return selectedTab;
    }

    /** 通话中：中间键变橙、文案改为「通话中」。 */
    public void setInCall(boolean inCall) {
        if (this.inCall == inCall) {
            return;
        }
        this.inCall = inCall;
        applyState();
    }

    private void applyState() {
        Context context = getContext();
        int activeColor = context.getColor(R.color.brand_primary);
        int idleColor = context.getColor(R.color.nav_idle);

        for (int i = 0; i < tabRoots.length; i++) {
            if (i == MainNavigator.TAB_DIALER) {
                continue;
            }
            boolean active = i == selectedTab;
            tabIcons[i].setColorFilter(active ? activeColor : idleColor);
            tabLabels[i].setTextColor(active ? activeColor : idleColor);
            tabLabels[i].setTypeface(null, active ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        }

        if (inCall) {
            dialerBadge.setBackgroundResource(R.drawable.bg_squircle_calling);
            dialerIcon.setImageResource(R.drawable.ic_phone_call);
            dialerLabel.setText(R.string.tab_dialer_calling);
            dialerLabel.setTextColor(context.getColor(R.color.intent_a_text));
        } else {
            dialerBadge.setBackgroundResource(R.drawable.bg_squircle_blue);
            dialerIcon.setImageResource(R.drawable.ic_nav_dialer);
            dialerLabel.setText(R.string.tab_dialer);
            dialerLabel.setTextColor(selectedTab == MainNavigator.TAB_DIALER ? activeColor : idleColor);
        }
        dialerIcon.setColorFilter(context.getColor(R.color.ink_on_brand));
    }
}
