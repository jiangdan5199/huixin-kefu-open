package com.huixin.outbound.util;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 统一日志：Logcat + 可选落盘。严禁打印完整 API Key 与未脱敏手机号。
 */
public final class Logger {

    private static final String PREFIX = "HX-";
    private static final int MAX_LOG_FILE_BYTES = 2 * 1024 * 1024;
    private static final SimpleDateFormat TIME_FORMAT =
            new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.CHINA);

    private static volatile boolean enabled = true;
    private static volatile boolean writeToFile = false;
    private static volatile File logFile;

    private Logger() {
    }

    public static void init(Context context) {
        File dir = new File(context.getExternalFilesDir(null), "logs");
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
        File file = logFile;
        if (file == null) {
            return;
        }
        AppExecutors.io().execute(() -> {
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
                try (FileWriter writer = new FileWriter(file, true)) {
                    writer.write(TIME_FORMAT.format(new Date()));
                    writer.write(' ');
                    writer.write(levelName(level));
                    writer.write(' ');
                    writer.write(tag);
                    writer.write(": ");
                    writer.write(message);
                    writer.write('\n');
                    if (error != null) {
                        writer.write(Log.getStackTraceString(error));
                    }
                }
            } catch (IOException ignored) {
                // 日志落盘失败不影响主流程
            }
        });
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
