package com.huixin.outbound.service.call;

import android.content.Context;

import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.io.File;
import java.util.Arrays;

/**
 * 录音存储配额清理器：在每通电话归档后异步清理过期（> 30 天）或超出总空间上限（512 MB）的旧 WAV 录音，
 * 避免长周期外呼把应用私有外部存储写满。
 */
final class RecordingStorageCleaner {

    private static final String TAG = "RecordingCleaner";
    static final long MAX_AGE_MS = 30L * 24L * 60L * 60L * 1000L;
    static final long MAX_TOTAL_BYTES = 512L * 1024L * 1024L;

    private RecordingStorageCleaner() {
    }

    static void pruneInBackground(Context appContext, String activeRecordingPath) {
        if (appContext == null) {
            return;
        }
        final Context context = appContext.getApplicationContext();
        AppExecutors.io().execute(() -> {
            File baseDir = context.getExternalFilesDir(null);
            if (baseDir == null) {
                baseDir = context.getFilesDir();
            }
            if (baseDir == null) {
                return;
            }
            File dir = new File(baseDir, "recordings");
            java.util.List<String> deletedPaths = new java.util.ArrayList<>();
            int removed = pruneDirectoryCollecting(dir, activeRecordingPath,
                    System.currentTimeMillis(), MAX_AGE_MS, MAX_TOTAL_BYTES, deletedPaths);
            if (!deletedPaths.isEmpty()) {
                try {
                    com.huixin.outbound.data.db.AppDatabase db =
                            com.huixin.outbound.data.db.AppDatabase.get(context);
                    db.runInTransaction(() -> {
                        for (String path : deletedPaths) {
                            db.callDao().clearRecordingPath(path);
                        }
                    });
                } catch (Throwable error) {
                    Logger.w(TAG, "clear expired recording paths failed", error);
                }
            }
            if (removed > 0) {
                Logger.i(TAG, "pruned old recordings count=" + removed);
            }
        });
    }

    static int pruneDirectory(File dir, String activeRecordingPath, long nowMs,
                              long maxAgeMs, long maxTotalBytes) {
        return pruneDirectoryCollecting(dir, activeRecordingPath, nowMs, maxAgeMs, maxTotalBytes, null);
    }

    static int pruneDirectoryCollecting(File dir, String activeRecordingPath, long nowMs,
                                        long maxAgeMs, long maxTotalBytes,
                                        java.util.List<String> deletedPaths) {
        if (dir == null || !dir.isDirectory()) {
            return 0;
        }
        File[] files = dir.listFiles((d, name) -> name != null && name.endsWith(".wav"));
        if (files == null || files.length == 0) {
            return 0;
        }
        Arrays.sort(files, (left, right) -> Long.compare(left.lastModified(), right.lastModified()));
        String protectedPath = activeRecordingPath == null ? "" : activeRecordingPath;
        int deleted = 0;
        long remainingBytes = 0L;
        for (File file : files) {
            if (file != null && file.isFile()) {
                remainingBytes += file.length();
            }
        }
        for (File file : files) {
            if (file == null || !file.isFile() || file.getAbsolutePath().equals(protectedPath)) {
                continue;
            }
            boolean expired = maxAgeMs > 0L && nowMs - file.lastModified() > maxAgeMs;
            boolean overQuota = maxTotalBytes > 0L && remainingBytes > maxTotalBytes;
            if (!expired && !overQuota) {
                continue;
            }
            long size = file.length();
            String path = file.getAbsolutePath();
            if (file.delete()) {
                deleted++;
                remainingBytes = Math.max(0L, remainingBytes - size);
                if (deletedPaths != null) {
                    deletedPaths.add(path);
                }
            }
        }
        return deleted;
    }
}
