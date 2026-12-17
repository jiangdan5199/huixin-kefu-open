package com.huixin.outbound.util;

import android.util.Log;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public class LoggerTest {

    @Test
    public void formatLineIsThreadSafeAndIncludesMetadata() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Callable<String>> tasks = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            final int idx = i;
            tasks.add(() -> Logger.formatLine(Log.INFO, "HX-Test", "msg-" + idx, ""));
        }
        List<Future<String>> futures = pool.invokeAll(tasks);
        pool.shutdown();

        for (int i = 0; i < futures.size(); i++) {
            String line = futures.get(i).get();
            Assert.assertTrue(line.contains(" I HX-Test: msg-" + i + "\n"));
        }
    }

    @Test
    public void maskingAndPriorityBoostStaySafeOnJvm() {
        Assert.assertEquals("138****8821", Logger.maskPhone("13899008821"));
        Assert.assertEquals("sk-****wxyz", Logger.maskSecret("sk-123456789wxyz"));
        AppExecutors.boostThreadPriority(-19, Thread.MAX_PRIORITY);
    }
}
