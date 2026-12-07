package com.huixin.outbound.util;

import org.junit.Assert;
import org.junit.Test;

import java.util.Calendar;

public class TimeUtilTest {

    @Test
    public void blankWindowAllowsAllDay_invalidNonEmptyFailsClosed() {
        long sampleMs = millisAt(10, 30);
        Assert.assertTrue(TimeUtil.isWithinWindow("", sampleMs));
        Assert.assertTrue(TimeUtil.isWithinWindow(null, sampleMs));
        Assert.assertFalse(TimeUtil.isWithinWindow("invalid-window", sampleMs));
    }

    @Test
    public void supportsFullWidthColonAndOvernightWindows() {
        Assert.assertTrue(TimeUtil.isWithinWindow("09：30-12：00,14：00-18：00", millisAt(10, 15)));
        Assert.assertFalse(TimeUtil.isWithinWindow("09：30-12：00", millisAt(13, 0)));
        Assert.assertTrue(TimeUtil.isWithinWindow("22:00-02:00", millisAt(23, 30)));
        Assert.assertTrue(TimeUtil.isWithinWindow("22:00-02:00", millisAt(1, 30)));
    }

    @Test
    public void supportsLabeledAndSpacedWindowsAndNextStart() {
        Assert.assertTrue(TimeUtil.hasValidWindows("08:00-22:00"));
        Assert.assertTrue(TimeUtil.hasValidWindows("全天 08:00-22:00"));
        Assert.assertTrue(TimeUtil.isWithinWindow("全天 08:00-22:00", millisAt(9, 0)));
        Assert.assertTrue(TimeUtil.isWithinWindow("09:00-12:00 / 14:00-18:30", millisAt(15, 0)));
        Assert.assertFalse(TimeUtil.isWithinWindow("09:00-12:00 / 14:00-18:30", millisAt(13, 0)));
        Assert.assertFalse(TimeUtil.hasValidWindows("无有效时段"));

        long noon = millisAt(12, 30);
        long nextAfternoon = TimeUtil.nextWindowStart("09:00-12:00 / 14:00-18:30", noon);
        Assert.assertEquals(millisAt(14, 0), nextAfternoon);
    }

    private static long millisAt(int hour, int minute) {
        Calendar cal = Calendar.getInstance();
        cal.set(2026, Calendar.MAY, 10, hour, minute, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }
}
