package com.ai.codex.phone

import com.ai.codex.phone.a11y.KeeperPlan
import org.junit.Assert.*
import org.junit.Test

class PhoneTaskDeadlineTest {
    @Test fun activeAndPausedDeadlinesUseTheCurrentOwnerAndTheIdleBoundary() {
        var now = 1_000L
        val tasks = PhoneTasks(clock = { now }, idleMs = 120L)
        assertEquals(Long.MAX_VALUE, tasks.idleCheckIn())
        tasks.callStarted()
        tasks.begin()
        val first = tasks.activeOwner()
        now += 500L
        assertFalse(tasks.expireIdle())
        assertTrue(tasks.idleCheckIn() > 0L)
        tasks.callEnded(first)
        assertEquals(121L, tasks.idleCheckIn())
        tasks.setPaused(true)
        now += 1000L
        assertEquals(Long.MAX_VALUE, tasks.idleCheckIn())
        assertFalse(tasks.expireIdle())
        tasks.setPaused(false)
        now += 120L
        assertEquals(1L, tasks.idleCheckIn())
        assertFalse(tasks.expireIdle())
        ++now
        assertTrue(tasks.expireIdle())
        assertEquals(Long.MAX_VALUE, tasks.idleCheckIn())
    }

    @Test fun aStableConnectionHasNoRecurringTimer() {
        val keeper = KeeperPlan("pkg", "pkg.Service")
        keeper.next(true, false, null, true, 0)
        assertEquals(Long.MAX_VALUE, keeper.stableCheckIn(0))
        assertEquals(KeeperPlan.Step.ADD, keeper.next(true, true, "", false, 5_000L))
        keeper.next(true, false, null, true, 6_000L)
        assertEquals(KeeperPlan.STABLE_MS - 500L, keeper.stableCheckIn(6_500L))
        keeper.next(true, false, null, true, 6_000L + KeeperPlan.STABLE_MS)
        assertEquals(Long.MAX_VALUE, keeper.stableCheckIn(100_000L))
    }
}
