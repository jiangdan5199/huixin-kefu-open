package com.huixin.outbound.util;

import android.content.Context;
import android.os.Process;
import android.util.Log;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;

/**
 * 统一日志：Logcat + 独立低优先级批写落盘线程。严禁打印完整 API Key 与未脱敏手机号。
 */
public final class Logger {

    private static final String PREFIX = "HX-";
    private static final int MAX_LOG_FILE_BYTES = 2 * 1024 * 1024;
    private static final int LOG_QUEUE_CAPACITY = 2048;
    private static final int LOG_BATCH_LIMIT = 64;
    private static final ThreadLocal<SimpleDateFormat> TIME_FORMAT = ThreadLocal.withInitial(
            () -> new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.CHINA));
    private static final ArrayBlockingQueue<String> LOG_QUEUE =
            new ArrayBlockingQueue<>(LOG_QUEUE_CAPACITY);
    private static final Object WRITER_INIT_LOCK = new Object();

    private static volatile boolean enabled = true;
    private static volatile boolean writeToFile = false;
    private static volatile File logFile;
    private static volatile boolean writerStarted = false;

    private Logger() {
    }

    public static void init(Context context) {
        boolean debuggable = context.getApplicationInfo() != null
                && (context.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        File base = debuggable ? context.getExternalFilesDir(null) : context.getFilesDir();
        if (base == null) {
            base = context.getFilesDir();
        }
        File dir = new File(base, "logs");
        if (!dir.exists() && !dir.mkdirs()) {
            return;
        }
        logFile = new File(dir, "app.log");
        writeToFile = true;
    }

    public static void setEnabled(boolean value) {
        enabled = value;
    }

    public static void d(String tag, String message) {
        log(Log.DEBUG, tag, message, null);
    }

    public static void i(String tag, String message) {
        log(Log.INFO, tag, message, null);
    }

    public static void w(String tag, String message) {
        log(Log.WARN, tag, message, null);
    }

    public static void w(String tag, String message, Throwable error) {
        log(Log.WARN, tag, message, error);
    }

    public static void e(String tag, String message) {
        log(Log.ERROR, tag, message, null);
    }

    public static void e(String tag, String message, Throwable error) {
        log(Log.ERROR, tag, message, error);
    }

    private static void log(int level, String tag, String message, Throwable error) {
        if (!enabled) {
            return;
        }
        String fullTag = PREFIX + tag;
        try {
            switch (level) {
                case Log.DEBUG:
                    Log.d(fullTag, message, error);
                    break;
                case Log.WARN:
                    Log.w(fullTag, message, error);
                    break;
                case Log.ERROR:
                    Log.e(fullTag, message, error);
                    break;
                default:
                    Log.i(fullTag, message, error);
                    break;
            }
        } catch (RuntimeException e) {
            String msg = e.getMessage();
            if (msg == null || !msg.contains("not mocked")) {
                throw e;
            }
        }
        if (writeToFile) {
            appendToFile(level, fullTag, message, error);
        }
    }

    private static void appendToFile(int level, String tag, String message, Throwable error) {
        if (logFile == null) {
            return;
        }
        ensureWriterStarted();
        String stackTrace = error == null ? "" : safeStackTrace(error);
        LOG_QUEUE.offer(formatLine(level, tag, message, stackTrace));
    }

    static String formatLine(int level, String tag, String message, String stackTrace) {
        StringBuilder sb = new StringBuilder(96);
        SimpleDateFormat fmt = TIME_FORMAT.get();
        sb.append(fmt != null ? fmt.format(new Date()) : "");
        sb.append(' ').append(levelName(level)).append(' ').append(tag).append(": ").append(message).append('\n');
        if (stackTrace != null && !stackTrace.isEmpty()) {
            sb.append(stackTrace);
            if (!stackTrace.endsWith("\n")) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    private static String safeStackTrace(Throwable error) {
        try {
            return Log.getStackTraceString(error);
        } catch (RuntimeException e) {
            String msg = e.getMessage();
            if (msg != null && msg.contains("not mocked")) {
                return error.toString();
            }
            throw e;
        }
    }

    private static void ensureWriterStarted() {
        if (writerStarted) {
            return;
        }
        synchronized (WRITER_INIT_LOCK) {
            if (writerStarted) {
                return;
            }
            writerStarted = true;
            Thread writer = new Thread(Logger::runWriterLoop, "hx-log");
            writer.setDaemon(true);
            writer.start();
        }
    }

    private static void runWriterLoop() {
        AppExecutors.boostThreadPriority(Process.THREAD_PRIORITY_BACKGROUND, Thread.MIN_PRIORITY + 1);
        List<String> batch = new ArrayList<>(LOG_BATCH_LIMIT);
        while (true) {
            try {
                String first = LOG_QUEUE.take();
                batch.clear();
                batch.add(first);
                LOG_QUEUE.drainTo(batch, LOG_BATCH_LIMIT - 1);
                flushBatchToFile(batch);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static void flushBatchToFile(List<String> batch) {
        File file = logFile;
        if (file == null || batch.isEmpty()) {
            return;
        }
        try {
            if (file.exists() && file.length() > MAX_LOG_FILE_BYTES) {
                File backup = new File(file.getParentFile(), "app.log.1");
                if (backup.exists() && !backup.delete()) {
                    return;
                }
                if (!file.renameTo(backup)) {
                    return;
                }
            }
            try (BufferedWriter writer = new BufferedWriter(new FileWriter(file, true), 16 * 1024)) {
                for (int i = 0; i < batch.size(); i++) {
                    writer.write(batch.get(i));
                }
                writer.flush();
            }
        } catch (IOException ignored) {
            // 日志落盘失败不影响主流程
        }
    }

    private static String levelName(int level) {
        switch (level) {
            case Log.DEBUG:
                return "D";
            case Log.WARN:
                return "W";
            case Log.ERROR:
                return "E";
            default:
                return "I";
        }
    }

    /** 脱敏手机号：138****8821 */
    public static String maskPhone(String phone) {
        if (phone == null) {
            return "";
        }
        String digits = phone.trim();
        if (digits.length() < 7) {
            return "***";
        }
        return digits.substring(0, 3) + "****" + digits.substring(digits.length() - 4);
    }

    /** 脱敏密钥：sk-****abcd */
    public static String maskSecret(String secret) {
        if (secret == null || secret.length() < 8) {
            return "***";
        }
        return secret.substring(0, 3) + "****" + secret.substring(secret.length() - 4);
    }
}
