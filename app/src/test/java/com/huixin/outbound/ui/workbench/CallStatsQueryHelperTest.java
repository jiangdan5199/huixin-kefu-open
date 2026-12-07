package com.huixin.outbound.ui.workbench;

import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class CallStatsQueryHelperTest {

    @Test
    public void buildHourBucketsExpandsForEveningAndEarlyCalls() {
        Map<Integer, int[]> counts = new HashMap<>();
        counts.put(8, new int[]{2, 1});
        counts.put(19, new int[]{4, 3});
        counts.put(10, new int[]{5, 4});

        List<CallStatsQuery.HourBucket> buckets = CallStatsQuery.buildHourBuckets(counts, 9, 18);
        assertEquals(12, buckets.size());
        assertEquals(8, buckets.get(0).hour);
        assertEquals(2, buckets.get(0).total);
        assertEquals(19, buckets.get(buckets.size() - 1).hour);
        assertEquals(4, buckets.get(buckets.size() - 1).total);
        assertEquals(1, buckets.get(buckets.size() - 1).missed());
        assertEquals(75, buckets.get(buckets.size() - 1).connectRate());

        CallStatsQuery.HourBucket peak = CallStatsQuery.findPeakHour(buckets);
        assertNotNull(peak);
        assertEquals(10, peak.hour);
        assertEquals(5, peak.total);
    }

    @Test
    public void findPeakHourReturnsNullWhenAllZero() {
        List<CallStatsQuery.HourBucket> emptyBuckets = CallStatsQuery.buildHourBuckets(new HashMap<>(), 9, 18);
        assertEquals(10, emptyBuckets.size());
        assertNull(CallStatsQuery.findPeakHour(emptyBuckets));
    }
}
