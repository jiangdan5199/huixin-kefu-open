package com.huixin.outbound.ui.main;

import androidx.fragment.app.Fragment;

/**
 * 主界面导航契约：所有页面通过该接口切换 Tab、打开二级页与弹窗。
 */
public interface MainNavigator {

    /** 底部 5 Tab。 */
    int TAB_WORKBENCH = 0;
    int TAB_TASKS = 1;
    int TAB_DIALER = 2;
    int TAB_AGENTS = 3;
    int TAB_CRM = 4;

    /** 系统配置二级页类型。 */
    String SUB_SETTINGS_ANDROID = "settings_android";
    String SUB_SETTINGS_AI = "settings_ai";
    String SUB_SETTINGS_QA = "settings_qa";
    String SUB_SETTINGS_PROFILE = "settings_profile";

    void selectTab(int tab);

    int currentTab();

    /** 压入二级页（带返回栈）。 */
    void push(Fragment fragment);

    /** 弹出当前二级页。 */
    void pop();

    boolean canPop();

    void openKnowledgeBase();

    void openSettings();

    void openSettingsSubPage(String type);

    void openCallDetail(long recordId);

    void openCallRecords();

    void openStatistics();

    void openIntentOverview();

    void openAgentForm(long agentId);

    void openTaskForm(long taskId);

    /** 切到拨号页并预填客户与号码（不自动起呼）。 */
    void openDialerWithCustomer(long customerId, String customerName, String phone);

    /** 打开百炼配置弹窗。 */
    void openBailianKeyDialog();

    /** 打开硬件连接与蓝牙配对弹窗。 */
    void openHfpPairingDialog();

    /** 打开预约回拨提醒列表弹窗。 */
    void openCallbackRemindersDialog();

    void showToast(String message);
}
