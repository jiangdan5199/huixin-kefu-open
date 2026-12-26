package com.huixin.outbound.util;

import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 全局线程池：IO（数据库/文件/网络）、音频（重采样与写盘）、主线程 Handler。
 * 所有耗时操作禁止在主线程执行。
 */
public final class AppExecutors {

    private static final int IO_POOL_SIZE = 6;
    private static final int AUDIO_POOL_SIZE = 2;

    private static volatile ExecutorService ioExecutor;
    private static volatile ExecutorService audioExecutor;
    private static volatile ExecutorService networkExecutor;
    private static volatile ExecutorService singleExecutor;
    private static volatile Handler mainHandler;

    private AppExecutors() {
    }

    public static void init() {
        io();
        audio();
        network();
        single();
        main();
    }

    public static ExecutorService io() {
        if (ioExecutor == null) {
            synchronized (AppExecutors.class) {
                if (ioExecutor == null) {
                    ioExecutor = Executors.newFixedThreadPool(IO_POOL_SIZE, namedFactory("hx-io-"));
                }
            }
        }
        return ioExecutor;
    }

    public static ExecutorService audio() {
        if (audioExecutor == null) {
            synchronized (AppExecutors.class) {
                if (audioExecutor == null) {
                    audioExecutor = Executors.newFixedThreadPool(AUDIO_POOL_SIZE, namedFactory("hx-audio-"));
                }
            }
        }
        return audioExecutor;
    }

    /** 网络 HTTP 专用线程池：与本地数据库 IO 池隔离，避免同步探测在弱网下饿死 Room 查询。 */
    public static ExecutorService network() {
        if (networkExecutor == null) {
            synchronized (AppExecutors.class) {
                if (networkExecutor == null) {
                    networkExecutor = Executors.newCachedThreadPool(namedFactory("hx-net-"));
                }
            }
        }
        return networkExecutor;
    }

    /** 单线程顺序执行器：用于通话状态机、任务调度等必须串行的逻辑。 */
    public static ExecutorService single() {
        if (singleExecutor == null) {
            synchronized (AppExecutors.class) {
                if (singleExecutor == null) {
                    singleExecutor = Executors.newSingleThreadExecutor(namedFactory("hx-seq-"));
                }
            }
        }
        return singleExecutor;
    }

    public static Handler main() {
        if (mainHandler == null) {
            synchronized (AppExecutors.class) {
                if (mainHandler == null) {
                    mainHandler = new Handler(Looper.getMainLooper());
                }
            }
        }
        return mainHandler;
    }

    public static void runOnMain(Runnable task) {
        if (task == null) {
            return;
        }
        try {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                task.run();
            } else {
                main().post(task);
            }
        } catch (RuntimeException error) {
            String msg = error.getMessage();
            if (msg != null && msg.contains("not mocked")) {
                task.run();
            } else {
                throw error;
            }
        }
    }

    /** 在当前线程安全提升系统调度优先级，兼容 JVM 单测与受限设备。 */
    public static void boostThreadPriority(int osPriority, int jvmPriority) {
        int clampedJvm = Math.max(Thread.MIN_PRIORITY, Math.min(Thread.MAX_PRIORITY, jvmPriority));
        try {
            Thread.currentThread().setPriority(clampedJvm);
        } catch (Throwable ignored) {
            // 忽略虚拟机策略限制
        }
        try {
            Process.setThreadPriority(osPriority);
        } catch (Throwable ignored) {
            // JVM 单元测试或非特权环境下保持安全降级
        }
    }

    private static ThreadFactory namedFactory(String prefix) {
        AtomicInteger index = new AtomicInteger(1);
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + index.getAndIncrement());
            thread.setPriority(Thread.NORM_PRIORITY);
            return thread;
        };
    }
}
