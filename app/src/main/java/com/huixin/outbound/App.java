package com.huixin.outbound;

import android.app.Application;

import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.DatabaseSeeder;
import com.huixin.outbound.service.call.CallSessionManager;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.NotificationChannels;

/**
 * 全局 Application：初始化 Room、线程池与通知渠道。
 */
public class App extends Application {

    private static volatile App instance;

    public static App get() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        Logger.init(this);
        AppExecutors.init();
        NotificationChannels.ensure(this);
        // 同步全局手机号脱敏开关
        com.huixin.outbound.util.PhoneUtil.setMaskEnabled(
                com.huixin.outbound.data.prefs.SecurePrefsManager.get(this).isPhoneMaskEnabled());
        // 触发 Room 单例构建（数据库文件首次创建在 IO 线程完成），随后写入首次运行的默认智能体与阶段/意图
        AppExecutors.io().execute(() -> {
            AppDatabase.get(this).getOpenHelper().getWritableDatabase();
            DatabaseSeeder.seedIfNeeded(this);
            com.huixin.outbound.service.call.CallPostProcessor.recoverPendingAnalyses(this);
        });
        // 初始化硬件链路（USB 蓝牙适配器 + HFP 协议栈）与敏感词库；原生库缺失时降级为仅 UI 可用
        try {
            CallSessionManager.get().init(this);
        } catch (Throwable error) {
            Logger.e("App", "hardware init failed, call chain disabled", error);
        }
    }
}
