package com.huixin.outbound.data.repository;

import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * 仓储层公共执行器：所有数据库/文件操作统一投递到 {@link AppExecutors#io()}，
 * 结果与异常一律切回主线程回调，调用方永不阻塞。
 */
public final class Repositories {

    private static final String TAG = "Repo";
    /** SQLite 单条语句参数上限为 999，IN 分批固定按 500 切分。 */
    public static final int IN_CLAUSE_BATCH_SIZE = 500;

    public interface ChunkConsumer<T> {
        void accept(List<T> chunk);
    }

    public interface ChunkLoader<T, R> {
        List<R> load(List<T> chunk);
    }

    public static <T> void forEachChunk(List<T> items, ChunkConsumer<T> consumer) {
        if (items == null || items.isEmpty() || consumer == null) {
            return;
        }
        int total = items.size();
        for (int start = 0; start < total; start += IN_CLAUSE_BATCH_SIZE) {
            int end = Math.min(total, start + IN_CLAUSE_BATCH_SIZE);
            consumer.accept(new ArrayList<>(items.subList(start, end)));
        }
    }

    public static <T, R> List<R> collectChunks(List<T> items, ChunkLoader<T, R> loader) {
        List<R> result = new ArrayList<>();
        if (items == null || items.isEmpty() || loader == null) {
            return result;
        }
        int total = items.size();
        for (int start = 0; start < total; start += IN_CLAUSE_BATCH_SIZE) {
            int end = Math.min(total, start + IN_CLAUSE_BATCH_SIZE);
            List<R> part = loader.load(new ArrayList<>(items.subList(start, end)));
            if (part != null && !part.isEmpty()) {
                result.addAll(part);
            }
        }
        return result;
    }

    private Repositories() {
    }

    /**
     * 包装回调，保证 {@code onSuccess}/{@code onError} 在主线程执行；传入 null 时返回空实现。
     *
     * @param cb 原始回调，可为 null
     * @return 永不为 null 的主线程回调包装
     */
    public static <T> RepositoryCallback<T> main(final RepositoryCallback<T> cb) {
        return new RepositoryCallback<T>() {
            @Override
            public void onSuccess(final T result) {
                if (cb == null) {
                    return;
                }
                AppExecutors.runOnMain(() -> cb.onSuccess(result));
            }

            @Override
            public void onError(final Throwable error) {
                if (cb == null) {
                    return;
                }
                AppExecutors.runOnMain(() -> cb.onError(error));
            }
        };
    }

    /**
     * 在 IO 线程执行带返回值的任务，并在主线程回调结果。
     *
     * @param task 业务任务
     * @param cb   回调，可为 null
     * @param <T>  结果类型
     */
    public static <T> void exec(final Callable<T> task, final RepositoryCallback<T> cb) {
        final RepositoryCallback<T> target = main(cb);
        AppExecutors.io().execute(() -> {
            try {
                target.onSuccess(task.call());
            } catch (Throwable error) {
                Logger.e(TAG, "仓储任务执行失败", error);
                target.onError(error);
            }
        });
    }

    /**
     * 在 IO 线程执行无返回值的任务，成功回调 {@code true}，异常走 {@code onError}。
     *
     * @param task 业务任务
     * @param cb   回调，可为 null
     */
    public static void run(final Runnable task, final RepositoryCallback<Boolean> cb) {
        exec(() -> {
            task.run();
            return Boolean.TRUE;
        }, cb);
    }
}
