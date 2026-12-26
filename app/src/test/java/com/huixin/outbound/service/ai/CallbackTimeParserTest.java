package com.huixin.outbound.service.ai;

import org.junit.Assert;
import org.junit.Test;

import java.util.Calendar;

public class CallbackTimeParserTest {

    @Test
    public void parsesChineseNumeralsAndHalfHour() {
        Calendar base = Calendar.getInstance();
        base.set(2026, Calendar.MAY, 10, 9, 0, 0);
        base.set(Calendar.MILLISECOND, 0);

        long parsed = CallbackTimeParser.parse("明天下午三点半", base.getTimeInMillis());
        Calendar out = Calendar.getInstance();
        out.setTimeInMillis(parsed);

        Assert.assertEquals(11, out.get(Calendar.DAY_OF_MONTH));
        Assert.assertEquals(15, out.get(Calendar.HOUR_OF_DAY));
        Assert.assertEquals(30, out.get(Calendar.MINUTE));
    }

    @Test
    public void parsesEveningTwelveAsMidnightNextDay() {
        Calendar base = Calendar.getInstance();
        base.set(2026, Calendar.MAY, 10, 20, 0, 0);
        base.set(Calendar.MILLISECOND, 0);

        long parsed = CallbackTimeParser.parse("今天晚上12点", base.getTimeInMillis());
        Calendar out = Calendar.getInstance();
        out.setTimeInMillis(parsed);

        Assert.assertEquals(11, out.get(Calendar.DAY_OF_MONTH));
        Assert.assertEquals(0, out.get(Calendar.HOUR_OF_DAY));
        Assert.assertEquals(0, out.get(Calendar.MINUTE));
    }

    @Test
    public void parsesRelativeOffsetsAndLeadingZeroMinutes() {
        Calendar base = Calendar.getInstance();
        base.set(2026, Calendar.MAY, 10, 9, 0, 0);
        base.set(Calendar.MILLISECOND, 0);
        long baseMs = base.getTimeInMillis();

        Assert.assertEquals(baseMs + 30L * 60_000L, CallbackTimeParser.parse("半小时后打给我", baseMs));
        Assert.assertEquals(baseMs + 15L * 60_000L, CallbackTimeParser.parse("15分钟后", baseMs));
        Assert.assertEquals(baseMs + 60L * 60_000L, CallbackTimeParser.parse("一小时后联系", baseMs));

        long zeroFive = CallbackTimeParser.parse("今天十点零五", baseMs);
        Calendar out = Calendar.getInstance();
        out.setTimeInMillis(zeroFive);
        Assert.assertEquals(10, out.get(Calendar.HOUR_OF_DAY));
        Assert.assertEquals(5, out.get(Calendar.MINUTE));
    }

    @Test
    public void fallsBackToTwoHoursLaterWhenUnparseable() {
        long now = 1_700_000_000_000L;
        Assert.assertEquals(now + 2 * 60 * 60 * 1000L, CallbackTimeParser.parse("下周有空再说", now));
    }

    @Test
    public void explicitTimeRequiredToConfirmCallbackReminder() {
        Assert.assertFalse(CallbackTimeParser.hasExplicitTime(null));
        Assert.assertFalse(CallbackTimeParser.hasExplicitTime(""));
        Assert.assertFalse(CallbackTimeParser.hasExplicitTime("   "));
        Assert.assertFalse(CallbackTimeParser.hasExplicitTime("null"));
        Assert.assertFalse(CallbackTimeParser.hasExplicitTime("稍后回拨"));
        Assert.assertFalse(CallbackTimeParser.hasExplicitTime("改天再说"));
        Assert.assertFalse(CallbackTimeParser.hasExplicitTime("下周有空再说"));
        Assert.assertFalse(CallbackTimeParser.hasExplicitTime("不方便"));

        Assert.assertTrue(CallbackTimeParser.hasExplicitTime("明天下午三点"));
        Assert.assertTrue(CallbackTimeParser.hasExplicitTime("半小时后"));
        Assert.assertTrue(CallbackTimeParser.hasExplicitTime("15分钟后"));
        Assert.assertTrue(CallbackTimeParser.hasExplicitTime("今天晚上8点"));
        Assert.assertTrue(CallbackTimeParser.hasExplicitTime("周五上午"));
        Assert.assertTrue(CallbackTimeParser.hasExplicitTime("下午"));
    }

    @Test
    public void parsesWeekdayAndDefaultsExplicitDayWithoutClockToTenAm() {
        // 2026-05-11 is Monday 14:00
        Calendar monday = Calendar.getInstance();
        monday.set(2026, Calendar.MAY, 11, 14, 0, 0);
        monday.set(Calendar.MILLISECOND, 0);

        long friday = CallbackTimeParser.parse("本周五下午三点", monday.getTimeInMillis());
        Calendar out = Calendar.getInstance();
        out.setTimeInMillis(friday);
        Assert.assertEquals(Calendar.FRIDAY, out.get(Calendar.DAY_OF_WEEK));
        Assert.assertEquals(15, out.get(Calendar.DAY_OF_MONTH));
        Assert.assertEquals(15, out.get(Calendar.HOUR_OF_DAY));

        // Explicit day without clock ("明天") should default to 10:00 instead of 2h fallback
        long tomorrowDefault = CallbackTimeParser.parse("明天", monday.getTimeInMillis());
        Calendar tomorrowCal = Calendar.getInstance();
        tomorrowCal.setTimeInMillis(tomorrowDefault);
        Assert.assertEquals(12, tomorrowCal.get(Calendar.DAY_OF_MONTH));
        Assert.assertEquals(10, tomorrowCal.get(Calendar.HOUR_OF_DAY));
        Assert.assertEquals(0, tomorrowCal.get(Calendar.MINUTE));
    }
}
