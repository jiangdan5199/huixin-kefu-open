package com.huixin.outbound.ui.main;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;

import com.bumptech.glide.Glide;
import com.huixin.outbound.R;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.databinding.ActivityMainBinding;
import com.huixin.outbound.hardware.hfp.HfpBridgeController;
import com.huixin.outbound.service.call.CallController;
import com.huixin.outbound.service.call.CallSession;
import com.huixin.outbound.ui.agents.AgentFormFragment;
import com.huixin.outbound.ui.agents.AgentListFragment;
import com.huixin.outbound.ui.common.BaseFragment;
import com.huixin.outbound.ui.crm.CrmFragment;
import com.huixin.outbound.ui.dialer.DialerFragment;
import com.huixin.outbound.ui.kb.KnowledgeBaseFragment;
import com.huixin.outbound.ui.settings.BailianConfigDialog;
import com.huixin.outbound.ui.settings.HfpPairingDialog;
import com.huixin.outbound.ui.settings.SettingsFragment;
import com.huixin.outbound.ui.settings.SettingsSubPageFragment;
import com.huixin.outbound.ui.tasks.TaskFormFragment;
import com.huixin.outbound.ui.tasks.TaskListFragment;
import com.huixin.outbound.ui.workbench.CallDetailFragment;
import com.huixin.outbound.ui.workbench.CallRecordsFragment;
import com.huixin.outbound.ui.workbench.CallbackRemindersDialog;
import com.huixin.outbound.ui.workbench.IntentOverviewFragment;
import com.huixin.outbound.ui.workbench.StatisticsFragment;
import com.huixin.outbound.ui.workbench.WorkbenchFragment;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.PermissionHelper;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 主界面：5 Tab 底部导航 + 顶栏 + 全局通话悬浮迷你条 + 二级页返回栈。
 */
public class MainActivity extends AppCompatActivity implements MainNavigator {

    private static final String TAG = "MainActivity";

    private ActivityMainBinding binding;
    private final Handler ticker = new Handler(Looper.getMainLooper());
    private int currentTab = TAB_WORKBENCH;
    private boolean miniBarShown;
    private boolean lastCallStateActive;
    private boolean imeVisible;
    private Runnable pendingNavAction;
    private final com.huixin.outbound.hardware.hfp.UsbBtDongleManager.Listener usbListener =
            new com.huixin.outbound.hardware.hfp.UsbBtDongleManager.Listener() {
                @Override
                public void onUsbStateChanged(int state, @Nullable android.hardware.usb.UsbDevice device) {
                    runOnUiThread(() -> {
                        if (binding != null && !isDestroyed()) {
                            refreshWorkbenchHeader();
                        }
                    });
                }

                @Override
                public void onUsbConnectionReady(@NonNull android.hardware.usb.UsbDevice device,
                                                 @NonNull android.hardware.usb.UsbDeviceConnection connection) {
                    // HFP 状态随后由 HfpBridgeController 同步
                }
            };

    private final OnBackPressedCallback backPressedCallback = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            if (canPop()) {
                pop();
                return;
            }
            if (currentTab != TAB_WORKBENCH) {
                selectTab(TAB_WORKBENCH);
            }
        }
    };

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            updateMiniBarDuration();
            ticker.postDelayed(this, 1000L);
        }
    };

    private final ActivityResultLauncher<String[]> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                for (java.util.Map.Entry<String, Boolean> entry : result.entrySet()) {
                    if (entry.getValue() == null || !entry.getValue()) {
                        Logger.w(TAG, "permission denied: " + entry.getKey());
                    }
                }
                // 必需权限是否齐备由 PermissionHelper 判定；可选权限（系统直拨）被拒不影响 AI 链路
                startCallServiceIfAllowed();
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        androidx.activity.EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        getOnBackPressedDispatcher().addCallback(this, backPressedCallback);
        applyWindowInsets();

        binding.bottomNav.setOnTabSelectedListener(this::selectTab);
        binding.appHeader.headerBack.setOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        binding.appHeader.headerKb.setOnClickListener(v -> openKnowledgeBase());
        binding.appHeader.headerSettings.setOnClickListener(v -> openSettings());
        binding.appHeader.headerWbAvatar.setOnClickListener(
                v -> openSettingsSubPage(SUB_SETTINGS_PROFILE));
        binding.appHeader.headerWbGreeting.setOnClickListener(
                v -> openSettingsSubPage(SUB_SETTINGS_PROFILE));
        binding.appHeader.headerWbHfpChip.setOnClickListener(v -> openHfpPairingDialog());

        binding.miniCallBar.miniCallBarRoot.setOnClickListener(v -> selectTab(TAB_DIALER));
        binding.miniCallBar.miniHangup.setOnClickListener(v -> CallController.get().hangup(this));

        getSupportFragmentManager().addOnBackStackChangedListener(this::refreshChrome);
        HfpBridgeController.get(this).observeState().observe(this, state -> refreshWorkbenchHeader());
        com.huixin.outbound.hardware.hfp.UsbBtDongleManager.getInstance(this).addListener(usbListener);
        CallSession.get().observe().observe(this, snapshot -> {
            lastCallStateActive = snapshot.isActive();
            binding.bottomNav.setInCall(snapshot.isActive());
            refreshChrome();
        });

        if (savedInstanceState == null) {
            selectTab(TAB_WORKBENCH);
            requestRuntimePermissions();
            if (!SecurePrefsManager.get(this).isOnboardingDone()) {
                OnboardingDialog.show(this);
            }
            startCallServiceIfAllowed();
            handleLaunchIntent(getIntent());
        } else {
            currentTab = savedInstanceState.getInt("currentTab", TAB_WORKBENCH);
            binding.bottomNav.setSelectedTab(currentTab);
            refreshChrome();
        }
    }

    /**
     * Android 15（targetSdk 35）强制边到边：必须自行为状态栏与手势导航条留出空间，
     * 否则顶栏会压在状态栏下、底部导航会被手势条遮挡。
     */
    private void applyWindowInsets() {
        final int rootPaddingBottom = binding.getRoot().getPaddingBottom();
        final int headerPaddingTop = binding.appHeader.appHeaderRoot.getPaddingTop();
        final int navPaddingBottom = binding.bottomNav.getPaddingBottom();
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (view, insets) -> {
            androidx.core.graphics.Insets bars =
                    insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars());
            androidx.core.graphics.Insets ime =
                    insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime());
            boolean nextImeVisible = insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
                    && ime.bottom > 0;
            boolean imeChanged = nextImeVisible != imeVisible;
            imeVisible = nextImeVisible;
            view.setPadding(
                    view.getPaddingLeft(),
                    view.getPaddingTop(),
                    view.getPaddingRight(),
                    nextImeVisible ? rootPaddingBottom + ime.bottom : rootPaddingBottom);
            binding.appHeader.appHeaderRoot.setPadding(
                    binding.appHeader.appHeaderRoot.getPaddingLeft(),
                    headerPaddingTop + bars.top,
                    binding.appHeader.appHeaderRoot.getPaddingRight(),
                    binding.appHeader.appHeaderRoot.getPaddingBottom());
            binding.bottomNav.setPadding(
                    binding.bottomNav.getPaddingLeft(),
                    binding.bottomNav.getPaddingTop(),
                    binding.bottomNav.getPaddingRight(),
                    nextImeVisible ? navPaddingBottom : navPaddingBottom + bars.bottom);
            if (imeChanged && binding != null) {
                boolean isSubPage = getSupportFragmentManager().getBackStackEntryCount() > 0;
                Fragment cur = getSupportFragmentManager().findFragmentById(R.id.contentContainer);
                boolean showBottom = !isSubPage && (!(cur instanceof BaseFragment) || ((BaseFragment) cur).showsBottomNav());
                binding.bottomNav.setVisibility(showBottom && !imeVisible ? View.VISIBLE : View.GONE);
            }
            return insets;
        });
        androidx.core.view.ViewCompat.requestApplyInsets(binding.getRoot());
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("currentTab", currentTab);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshWorkbenchHeader();
        refreshMiniBar();
        updateBackCallbackEnabled();
        startCallServiceIfAllowed();
    }

    @Override
    protected void onResumeFragments() {
        super.onResumeFragments();
        Runnable pending = pendingNavAction;
        pendingNavAction = null;
        if (pending != null && !isFinishing() && !isDestroyed()
                && !getSupportFragmentManager().isStateSaved()) {
            pending.run();
        }
    }

    @Override
    protected void onDestroy() {
        pendingNavAction = null;
        com.huixin.outbound.hardware.hfp.UsbBtDongleManager.getInstance(this).removeListener(usbListener);
        ticker.removeCallbacks(tickRunnable);
        super.onDestroy();
    }

    // ---------------- 导航 ----------------

    @Override
    public void selectTab(int tab) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        FragmentManager fm = getSupportFragmentManager();
        if (fm.isStateSaved()) {
            pendingNavAction = () -> selectTab(tab);
            return;
        }
        if (fm.getBackStackEntryCount() > 0) {
            fm.popBackStackImmediate(null, FragmentManager.POP_BACK_STACK_INCLUSIVE);
        }
        currentTab = tab;
        binding.bottomNav.setSelectedTab(tab);
        Fragment fragment = createTabFragment(tab);
        fm.beginTransaction()
                .replace(R.id.contentContainer, fragment, "tab_" + tab)
                .commit();
        fm.executePendingTransactions();
        refreshChrome();
        if (fragment instanceof BaseFragment) {
            ((BaseFragment) fragment).onPageShown();
        }
    }

    @Override
    public int currentTab() {
        return currentTab;
    }

    private Fragment createTabFragment(int tab) {
        switch (tab) {
            case TAB_TASKS:
                return new TaskListFragment();
            case TAB_DIALER:
                return new DialerFragment();
            case TAB_AGENTS:
                return new AgentListFragment();
            case TAB_CRM:
                return new CrmFragment();
            case TAB_WORKBENCH:
            default:
                return new WorkbenchFragment();
        }
    }

    @Override
    public void push(Fragment fragment) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        FragmentManager fm = getSupportFragmentManager();
        if (fm.isStateSaved()) {
            pendingNavAction = () -> push(fragment);
            return;
        }
        fm.beginTransaction()
                .replace(R.id.contentContainer, fragment)
                .addToBackStack(null)
                .commit();
        fm.executePendingTransactions();
        refreshChrome();
        if (fragment instanceof BaseFragment) {
            ((BaseFragment) fragment).onPageShown();
        }
    }

    @Override
    public void pop() {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        FragmentManager fm = getSupportFragmentManager();
        if (fm.isStateSaved()) {
            pendingNavAction = this::pop;
            return;
        }
        if (canPop()) {
            fm.popBackStack();
            fm.executePendingTransactions();
            refreshChrome();
            Fragment revealed = fm.findFragmentById(R.id.contentContainer);
            if (revealed instanceof BaseFragment) {
                ((BaseFragment) revealed).onPageShown();
            }
        }
    }

    @Override
    public boolean canPop() {
        return getSupportFragmentManager().getBackStackEntryCount() > 0;
    }

    @Override
    public void openKnowledgeBase() {
        if (isCurrentOfType(KnowledgeBaseFragment.class)) {
            return;
        }
        push(new KnowledgeBaseFragment());
    }

    @Override
    public void openSettings() {
        if (isCurrentOfType(SettingsFragment.class)) {
            return;
        }
        push(new SettingsFragment());
    }

    @Override
    public void openSettingsSubPage(String type) {
        SettingsSubPageFragment fragment = new SettingsSubPageFragment();
        Bundle args = new Bundle();
        args.putString(NavArgs.SUB_TYPE, type);
        fragment.setArguments(args);
        push(fragment);
    }

    @Override
    public void openCallDetail(long recordId) {
        CallDetailFragment fragment = new CallDetailFragment();
        Bundle args = new Bundle();
        args.putLong(NavArgs.RECORD_ID, recordId);
        fragment.setArguments(args);
        push(fragment);
    }

    @Override
    public void openCallRecords() {
        push(new CallRecordsFragment());
    }

    @Override
    public void openStatistics() {
        push(new StatisticsFragment());
    }

    @Override
    public void openIntentOverview() {
        push(new IntentOverviewFragment());
    }

    @Override
    public void openAgentForm(long agentId) {
        AgentFormFragment fragment = new AgentFormFragment();
        Bundle args = new Bundle();
        args.putLong(NavArgs.AGENT_ID, agentId);
        fragment.setArguments(args);
        push(fragment);
    }

    @Override
    public void openTaskForm(long taskId) {
        TaskFormFragment fragment = new TaskFormFragment();
        Bundle args = new Bundle();
        args.putLong(NavArgs.TASK_ID, taskId);
        fragment.setArguments(args);
        push(fragment);
    }

    @Override
    public void openDialerWithCustomer(long customerId, String customerName, String phone) {
        selectTab(TAB_DIALER);
        Fragment current = getSupportFragmentManager().findFragmentById(R.id.contentContainer);
        if (current instanceof com.huixin.outbound.ui.dialer.DialerFragment) {
            ((com.huixin.outbound.ui.dialer.DialerFragment) current)
                    .prefillCustomer(customerId, customerName, phone);
        }
    }

    @Override
    public void openBailianKeyDialog() {
        BailianConfigDialog.show(this);
    }

    @Override
    public void openHfpPairingDialog() {
        HfpPairingDialog.show(this);
    }

    @Override
    public void openCallbackRemindersDialog() {
        CallbackRemindersDialog.show(this);
    }

    @Override
    public void showToast(String message) {
        if (!TextUtils.isEmpty(message)) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        }
    }

    private void updateBackCallbackEnabled() {
        backPressedCallback.setEnabled(canPop() || currentTab != TAB_WORKBENCH);
    }

    // ---------------- 顶栏 / 底栏 / 迷你条 ----------------

    private boolean isCurrentOfType(Class<?> type) {
        Fragment current = getSupportFragmentManager().findFragmentById(R.id.contentContainer);
        return current != null && type.isInstance(current);
    }

    /** 供二级页在数据变化后主动刷新顶栏标题/副标题。 */
    public void refreshChrome() {
        if (binding == null || isDestroyed()) {
            return;
        }
        Fragment current = getSupportFragmentManager().findFragmentById(R.id.contentContainer);
        boolean isSubPage = getSupportFragmentManager().getBackStackEntryCount() > 0;
        boolean isWorkbenchTop = !isSubPage && currentTab == TAB_WORKBENCH;

        boolean showBottom = !isSubPage;
        boolean showHeaderActions = true;
        String title = getString(R.string.app_name);
        String subtitle = "";

        if (current instanceof BaseFragment) {
            BaseFragment base = (BaseFragment) current;
            showBottom = showBottom && base.showsBottomNav();
            showHeaderActions = base.showsHeaderActions();
            String pageTitle = base.pageTitle();
            String pageSubtitle = base.pageSubtitle();
            if (!TextUtils.isEmpty(pageTitle)) {
                title = pageTitle;
            }
            subtitle = pageSubtitle == null ? "" : pageSubtitle;
        }

        int headerBgColor = getColor(isWorkbenchTop ? R.color.bg_header_wash_top : R.color.bg_surface);
        binding.appHeader.appHeaderRoot.setBackgroundColor(headerBgColor);
        binding.appHeader.headerDivider.setVisibility(isWorkbenchTop ? View.GONE : View.VISIBLE);
        binding.appHeader.headerWbSection.setVisibility(isWorkbenchTop ? View.VISIBLE : View.GONE);
        binding.appHeader.headerStandardSection.setVisibility(isWorkbenchTop ? View.GONE : View.VISIBLE);

        int actionBtnBg = isWorkbenchTop ? R.drawable.bg_action_white : R.drawable.bg_action_neutral;
        binding.appHeader.headerKb.setBackgroundResource(actionBtnBg);
        binding.appHeader.headerSettings.setBackgroundResource(actionBtnBg);

        binding.bottomNav.setVisibility(showBottom && !imeVisible ? View.VISIBLE : View.GONE);
        binding.appHeader.headerBack.setVisibility(isSubPage ? View.VISIBLE : View.GONE);
        binding.appHeader.headerKb.setVisibility(showHeaderActions ? View.VISIBLE : View.GONE);
        binding.appHeader.headerSettings.setVisibility(showHeaderActions ? View.VISIBLE : View.GONE);
        binding.appHeader.headerTitle.setText(title);
        if (TextUtils.isEmpty(subtitle)) {
            binding.appHeader.headerSubtitle.setVisibility(View.GONE);
        } else {
            binding.appHeader.headerSubtitle.setVisibility(View.VISIBLE);
            binding.appHeader.headerSubtitle.setText(subtitle);
        }
        if (isWorkbenchTop) {
            refreshWorkbenchHeader();
        }
        refreshMiniBar();
        updateBackCallbackEnabled();
    }

    private void refreshWorkbenchHeader() {
        if (binding == null) {
            return;
        }
        SecurePrefsManager prefs = SecurePrefsManager.get(this);
        String name = prefs.getProfileName();
        String greet = resolveTimeGreeting();
        binding.appHeader.headerWbGreeting.setText(TextUtils.isEmpty(name) ? greet : greet + "，" + name);
        loadHeaderAvatar(prefs.getProfileAvatar());

        HfpBridgeController.State state = HfpBridgeController.get(this).currentState();
        boolean connected = state != null && state.hfpConnected;
        boolean adapterReady = state != null && state.adapterReady();
        int usbState = com.huixin.outbound.hardware.hfp.UsbBtDongleManager.getInstance(this).getState();
        boolean usbWaitAuth = usbState == com.huixin.outbound.hardware.hfp.UsbBtDongleManager.STATE_PERMISSION_REQUIRED
                || usbState == com.huixin.outbound.hardware.hfp.UsbBtDongleManager.STATE_PERMISSION_DENIED;
        String hfpText = connected
                ? "HFP 已连接 · 点击管理"
                : (adapterReady ? "适配器就绪 · 去连接手机"
                : (usbWaitAuth ? "USB 待授权 · 去授权" : "HFP 未连接 · 去连接"));
        int chipColor = getColor(connected ? R.color.semantic_green : R.color.semantic_amber);
        binding.appHeader.headerWbHfpChip.setBackgroundResource(
                connected ? R.drawable.bg_chip_green : R.drawable.bg_chip_amber);
        binding.appHeader.headerWbHfpDot.setBackgroundTintList(ColorStateList.valueOf(chipColor));
        binding.appHeader.headerWbHfpText.setTextColor(chipColor);
        binding.appHeader.headerWbHfpText.setText(hfpText);
    }

    private void loadHeaderAvatar(String avatarUri) {
        if (TextUtils.isEmpty(avatarUri)) {
            binding.appHeader.headerWbAvatar.setImageResource(R.drawable.ic_avatar_placeholder);
            return;
        }
        if (avatarUri.startsWith("content:") || avatarUri.startsWith("file:") || avatarUri.startsWith("http")) {
            Glide.with(this)
                    .load(avatarUri)
                    .placeholder(R.drawable.ic_avatar_placeholder)
                    .error(R.drawable.ic_avatar_placeholder)
                    .circleCrop()
                    .into(binding.appHeader.headerWbAvatar);
            return;
        }
        int resId = getResources().getIdentifier(avatarUri, "drawable", getPackageName());
        if (resId != 0) {
            Glide.with(this)
                    .load(resId)
                    .placeholder(R.drawable.ic_avatar_placeholder)
                    .circleCrop()
                    .into(binding.appHeader.headerWbAvatar);
        } else {
            binding.appHeader.headerWbAvatar.setImageResource(R.drawable.ic_avatar_placeholder);
        }
    }

    private static String resolveTimeGreeting() {
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        if (hour < 6) {
            return "夜深了";
        }
        if (hour < 11) {
            return "早上好";
        }
        if (hour < 14) {
            return "中午好";
        }
        if (hour < 18) {
            return "下午好";
        }
        return "晚上好";
    }

    private void refreshMiniBar() {
        CallSession.Snapshot snapshot = CallSession.get().current();
        boolean isSubPage = getSupportFragmentManager().getBackStackEntryCount() > 0;
        boolean shouldShow = snapshot.isActive() && !isSubPage && currentTab != TAB_DIALER;
        if (shouldShow != miniBarShown) {
            miniBarShown = shouldShow;
            binding.miniCallBar.miniCallBarRoot.setVisibility(shouldShow ? View.VISIBLE : View.GONE);
            if (shouldShow) {
                ticker.removeCallbacks(tickRunnable);
                ticker.post(tickRunnable);
            } else {
                ticker.removeCallbacks(tickRunnable);
            }
        }
        if (!shouldShow) {
            return;
        }
        String displayName = TextUtils.isEmpty(snapshot.customerName)
                ? (TextUtils.isEmpty(snapshot.phone)
                ? "未知客户" : com.huixin.outbound.util.PhoneUtil.mask(snapshot.phone))
                : snapshot.customerName;
        binding.miniCallBar.miniCustomerName.setText("通话中 · " + displayName);
        binding.miniCallBar.miniStatus.setText("· " + buildMiniStatus(snapshot) + " · 点击返回");
        loadMiniAvatar(snapshot.agentAvatar);
        updateMiniBarDuration();
    }

    private String buildMiniStatus(CallSession.Snapshot snapshot) {
        if (snapshot.humanTakeover) {
            return "人工接管中";
        }
        switch (snapshot.state) {
            case CallSession.STATE_DIALING:
                return "正在拨号";
            case CallSession.STATE_RINGING:
                return "对方振铃中";
            case CallSession.STATE_CONNECTED:
                return snapshot.aiSpeaking ? "AI 播报中" : (snapshot.customerSpeaking ? "客户说话中" : "AI 自动托管中");
            case CallSession.STATE_ENDING:
                return "正在挂断";
            default:
                return snapshot.statusText;
        }
    }

    private void loadMiniAvatar(String avatarUri) {
        if (TextUtils.isEmpty(avatarUri)) {
            binding.miniCallBar.miniAvatar.setImageResource(R.drawable.ic_avatar_placeholder);
            return;
        }
        if (avatarUri.startsWith("content:") || avatarUri.startsWith("file:") || avatarUri.startsWith("http")) {
            Glide.with(this)
                    .load(avatarUri)
                    .placeholder(R.drawable.ic_avatar_placeholder)
                    .error(R.drawable.ic_avatar_placeholder)
                    .circleCrop()
                    .into(binding.miniCallBar.miniAvatar);
            return;
        }
        int resId = getResources().getIdentifier(avatarUri, "drawable", getPackageName());
        if (resId != 0) {
            Glide.with(this).load(resId).placeholder(R.drawable.ic_avatar_placeholder).circleCrop()
                    .into(binding.miniCallBar.miniAvatar);
        } else {
            binding.miniCallBar.miniAvatar.setImageResource(R.drawable.ic_avatar_placeholder);
        }
    }

    private void updateMiniBarDuration() {
        if (!miniBarShown) {
            return;
        }
        CallSession.Snapshot snapshot = CallSession.get().current();
        binding.miniCallBar.miniDuration.setText(
                TimeUtil.formatDuration(snapshot.durationSec(System.currentTimeMillis())));
    }

    private void requestRuntimePermissions() {
        String[] required = PermissionHelper.requiredPermissions();
        String[] optional = PermissionHelper.optionalPermissions();
        if ((required == null || required.length == 0) && (optional == null || optional.length == 0)) {
            return;
        }
        List<String> request = new ArrayList<>();
        if (required != null) {
            for (String permission : required) {
                if (ContextCompat.checkSelfPermission(this, permission)
                        != PackageManager.PERMISSION_GRANTED) {
                    request.add(permission);
                }
            }
        }
        if (optional != null) {
            for (String permission : optional) {
                if (ContextCompat.checkSelfPermission(this, permission)
                        != PackageManager.PERMISSION_GRANTED) {
                    request.add(permission);
                }
            }
        }
        if (request.isEmpty()) {
            return;
        }
        SecurePrefsManager.get(this).markPermissionsRequested(request);
        permissionLauncher.launch(request.toArray(new String[0]));
    }

    /**
     * 启动外呼前台服务：保证硬件监听与批量任务调度在应用打开期间始终存活。
     * 权限未齐时跳过，避免 startForeground 抛异常。
     */
    private void startCallServiceIfAllowed() {
        if (!PermissionHelper.hasAll(this)) {
            return;
        }
        try {
            com.huixin.outbound.service.call.OutboundCallService.start(this);
        } catch (Exception error) {
            Logger.w(TAG, "start call service failed", error);
        }
    }

    @Nullable
    public ActivityResultLauncher<String[]> getPermissionLauncher() {
        return permissionLauncher;
    }

    /** 供二级页在需要时重新申请权限。 */
    public void requestPermissionsAgain() {
        requestRuntimePermissions();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleLaunchIntent(intent);
    }

    private void handleLaunchIntent(@Nullable Intent intent) {
        if (intent == null) {
            return;
        }
        if (intent.getBooleanExtra("open_dialer", false)) {
            selectTab(TAB_DIALER);
            return;
        }
        if (intent.getBooleanExtra(com.huixin.outbound.service.call.CallScheduleManager.EXTRA_OPEN_CALLBACKS, false)) {
            intent.removeExtra(com.huixin.outbound.service.call.CallScheduleManager.EXTRA_OPEN_CALLBACKS);
            selectTab(TAB_WORKBENCH);
            Fragment current = getSupportFragmentManager().findFragmentById(R.id.contentContainer);
            if (current instanceof WorkbenchFragment) {
                ticker.post(((WorkbenchFragment) current)::openCallbackReminders);
            }
        }
    }

    public boolean isCallActive() {
        return lastCallStateActive;
    }
}
