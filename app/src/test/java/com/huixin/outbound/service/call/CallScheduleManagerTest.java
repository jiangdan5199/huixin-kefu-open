package com.huixin.outbound.service.call;

import com.huixin.outbound.data.db.entity.CallbackReminderEntity;

import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

public class CallScheduleManagerTest {

    @Test
    public void skipsAlreadyNotifiedOverdueRemindersAndSelectsFutureNext() {
        long now = 1_798_000_000_000L;

        CallbackReminderEntity overdueAlreadyNotified = new CallbackReminderEntity();
        overdueAlreadyNotified.id = 101L;
        overdueAlreadyNotified.remindAt = now - 60_000L;
        overdueAlreadyNotified.isDone = false;

        CallbackReminderEntity overdueUnnotified = new CallbackReminderEntity();
        overdueUnnotified.id = 102L;
        overdueUnnotified.remindAt = now - 30_000L;
        overdueUnnotified.isDone = false;

        CallbackReminderEntity futureReminder = new CallbackReminderEntity();
        futureReminder.id = 103L;
        futureReminder.remindAt = now + 600_000L;
        futureReminder.isDone = false;

        Map<Long, Long> notified = new HashMap<>();
        notified.put(101L, overdueAlreadyNotified.remindAt);
        CallScheduleManager.NotifiedLookup lookup =
                id -> notified.containsKey(id) ? notified.get(id) : Long.MIN_VALUE;

        CallbackReminderEntity selected = CallScheduleManager.selectNextUnnotifiedReminder(
                Arrays.asList(overdueAlreadyNotified, overdueUnnotified, futureReminder), lookup);
        Assert.assertNotNull(selected);
        Assert.assertEquals(102L, selected.id);

        // Once 102 is also notified at its current remindAt, selection advances to future 103 instead of looping every 5s
        notified.put(102L, overdueUnnotified.remindAt);
        CallbackReminderEntity nextAfterBoth = CallScheduleManager.selectNextUnnotifiedReminder(
                Arrays.asList(overdueAlreadyNotified, overdueUnnotified, futureReminder), lookup);
        Assert.assertNotNull(nextAfterBoth);
        Assert.assertEquals(103L, nextAfterBoth.id);
    }
}
