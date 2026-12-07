package com.huixin.outbound.service.ai;

import com.huixin.outbound.hardware.hfp.HfpBridgeController;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 人工耳语指令队列：客户不可见，由编排器在下一轮注入 System Prompt。
 */
public final class WhisperQueue implements HfpBridgeController.WhisperSink {

    private static volatile WhisperQueue instance;

    private final ConcurrentLinkedQueue<String> queue = new ConcurrentLinkedQueue<>();

    private WhisperQueue() {
    }

    public static WhisperQueue get() {
        if (instance == null) {
            synchronized (WhisperQueue.class) {
                if (instance == null) {
                    instance = new WhisperQueue();
                }
            }
        }
        return instance;
    }

    @Override
    public void offer(String text) {
        if (text == null) {
            return;
        }
        String trimmed = text.trim();
        if (!trimmed.isEmpty()) {
            queue.offer(trimmed);
        }
    }

    /** 取走全部待注入指令（按入队顺序）。 */
    public List<String> drain() {
        List<String> result = new ArrayList<>();
        String item;
        while ((item = queue.poll()) != null) {
            result.add(item);
        }
        return result;
    }

    public boolean isEmpty() {
        return queue.isEmpty();
    }

    public void clear() {
        queue.clear();
    }
}
