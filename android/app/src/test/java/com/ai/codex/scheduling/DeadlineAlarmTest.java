package com.ai.codex.scheduling;

import static org.junit.Assert.*;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class DeadlineAlarmTest {
    @Test public void aLaterDeadlineCannotBuildAQueueAndIdleCancelsEverything() {
        var pool = new ScheduledThreadPoolExecutor(1);
        pool.setRemoveOnCancelPolicy(true);
        var checks = new AtomicInteger();
        var alarm = new DeadlineAlarm(pool, () -> 1L, checks::incrementAndGet);
        try {
            alarm.arm(Long.MAX_VALUE);
            assertTrue(pool.getQueue().isEmpty());
            alarm.arm(60001);
            var first = pool.getQueue().peek();
            for (int i = 0; i < 5000; i++) alarm.arm(60001 + i);
            assertEquals(1, pool.getQueue().size());
            assertSame(first, pool.getQueue().peek());
            alarm.arm(15001);
            assertEquals(1, pool.getQueue().size());
            assertNotSame(first, pool.getQueue().peek());
            alarm.arm(Long.MAX_VALUE);
            assertTrue(pool.getQueue().isEmpty());
            assertEquals(0, checks.get());
        } finally { pool.shutdownNow(); }
    }

    @Test public void callbackCanScheduleAnotherDeadlineOnItsOwnWorker() throws Exception {
        var pool = new ScheduledThreadPoolExecutor(1);
        var fired = new java.util.concurrent.CountDownLatch(2);
        var alarm = new DeadlineAlarm[1];
        alarm[0] = new DeadlineAlarm(pool, () -> 444L, () -> {
            fired.countDown();
            if (fired.getCount() > 0) alarm[0].arm(444L);
        });
        try {
            pool.execute(() -> alarm[0].arm(441L));
            assertTrue(fired.await(3, TimeUnit.SECONDS));
        } finally { pool.shutdownNow(); }
    }
}
