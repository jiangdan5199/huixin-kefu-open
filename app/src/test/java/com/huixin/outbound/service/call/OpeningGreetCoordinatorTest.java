package com.huixin.outbound.service.call;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class OpeningGreetCoordinatorTest {

    @Test
    public void concurrentTimerAndAsrFinalClaimOpeningAtMostOnce() throws Exception {
        AtomicInteger firedCount = new AtomicInteger();
        AtomicLong clockMs = new AtomicLong(1000L);
        List<Runnable> scheduled = new ArrayList<>();
        OpeningGreetCoordinator coordinator = new OpeningGreetCoordinator(
                new OpeningGreetCoordinator.Scheduler() {
                    @Override public void schedule(Runnable r, long delayMs) {
                        synchronized (scheduled) { scheduled.add(r); }
                    }
                    @Override public void cancel(Runnable r) {}
                    @Override public long nowMs() { return clockMs.get(); }
                },
                firedCount::incrementAndGet);

        coordinator.onConnected(500);
        Runnable timerTask;
        synchronized (scheduled) {
            timerTask = scheduled.get(0);
        }

        CountDownLatch gate = new CountDownLatch(1);
        Thread t1 = new Thread(() -> {
            try { gate.await(); } catch (InterruptedException ignored) {}
            timerTask.run();
        });
        Thread t2 = new Thread(() -> {
            try { gate.await(); } catch (InterruptedException ignored) {}
            coordinator.consumeFinalIfHandled("喂，你好", false);
        });
        t1.start();
        t2.start();
        gate.countDown();
        t1.join();
        t2.join();

        Assert.assertEquals(1, firedCount.get());
        Assert.assertFalse(coordinator.isPending());

        // 开场播放中的第二次“喂”仅吞掉，不再新开回复
        Assert.assertTrue(coordinator.consumeFinalIfHandled("喂", true));
        Assert.assertEquals(1, firedCount.get());
    }

    @Test
    public void extendsForAnyNonEmptyPartialAndYieldsAtDeadline() {
        AtomicInteger fired = new AtomicInteger();
        AtomicLong clockMs = new AtomicLong(1000L);
        List<Long> delays = new ArrayList<>();
        OpeningGreetCoordinator coordinator = new OpeningGreetCoordinator(
                new OpeningGreetCoordinator.Scheduler() {
                    @Override public void schedule(Runnable r, long delayMs) { delays.add(delayMs); }
                    @Override public void cancel(Runnable r) {}
                    @Override public long nowMs() { return clockMs.get(); }
                },
                fired::incrementAndGet);

        coordinator.onConnected(500);
        clockMs.set(1400L);
        // 非“喂”字长句开头同样应该顺延，不能抢话
        Assert.assertFalse(coordinator.onPartial("喂，我现在在开会"));
        Assert.assertEquals(2, delays.size());
        Assert.assertEquals(280L, (long) delays.get(1));

        // 超出 deadline 仍在开口：主动让出固定开场
        clockMs.set(2500L);
        Assert.assertTrue(coordinator.onPartial("什么事你说"));
        Assert.assertFalse(coordinator.isPending());
    }
}
