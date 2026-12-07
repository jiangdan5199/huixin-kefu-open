package com.huixin.outbound.data.repository;

/**
 * 仓储层统一异步回调：成功结果与异常都在主线程交付。
 *
 * @param <T> 结果类型
 */
public interface RepositoryCallback<T> {

    void onSuccess(T result);

    void onError(Throwable error);
}
