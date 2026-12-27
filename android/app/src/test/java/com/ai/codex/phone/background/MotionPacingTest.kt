package com.ai.codex.phone.background

import org.junit.Assert.*
import org.junit.Test

class MotionPacingTest {
    @Test fun cadenceTracksRefreshRateWithinInputBudget() {
        assertEquals(16L, MotionPacing.interval(60f))
        assertEquals(11L, MotionPacing.interval(90f))
        assertEquals(8L, MotionPacing.interval(120f))
        assertEquals(8L, MotionPacing.interval(165f))
        assertEquals(16L, MotionPacing.interval(Float.NaN))
        assertEquals(16L, MotionPacing.interval(0f))
    }

    @Test fun absoluteDeadlinesDoNotAccumulatePerEventCost() {
        val timestamps = mutableListOf<Long>()
        var now = 3L
        while (now < 96L) {
            val target = MotionPacing.next(now, 16L, 96L)
            assertTrue(target > now)
            timestamps.add(target)
            now = target + 3
        }
        assertEquals(listOf(16L, 32L, 48L, 64L, 80L, 96L), timestamps)
        assertEquals(48L, MotionPacing.next(36, 16, 48))
        assertEquals(49L, MotionPacing.next(41, 16, 49))
    }

    @Test fun bendsFollowPhysicalDistanceAndEndpointsStayExact() {
        var now = 0L
        val a = mutableListOf<Triple<Long, Float, Float>>()
        MotionPacing.draw(floatArrayOf(0f, 0f, 10f, 0f, 10f, 90f), 200L, 8L, { now }) { t, x, y ->
            a.add(Triple(t, x, y))
            now = t
        }
        assertTrue(a.contains(Triple(20L, 10f, 0f)))
        assertEquals(Triple(200L, 10f, 90f), a.last())
        assertTrue(a.zipWithNext().all { it.first.first < it.second.first })
    }

    @Test fun missedInterpolationTicksAreSkippedWithoutDroppingTheNextCorner() {
        var now = 0L
        val a = mutableListOf<Triple<Long, Float, Float>>()
        MotionPacing.draw(floatArrayOf(0f, 0f, 50f, 0f, 50f, 50f), 200L, 10L, { now }) { t, x, y ->
            a.add(Triple(t, x, y))
            now = maxOf(now, t) + if (t == 10L) 75 else 1
        }
        assertEquals(10L, a[0].first)
        assertEquals(90L, a[1].first)
        assertTrue(a.contains(Triple(100L, 50f, 0f)))
        assertEquals(Triple(200L, 50f, 50f), a.last())
    }

    @Test fun ordinaryScrollDeceleratesAndFlingIsLinear() {
        assertEquals(0f, MotionPacing.phase(0, 200, true))
        assertEquals(.75f, MotionPacing.phase(100, 200, true))
        assertEquals(.5f, MotionPacing.phase(100, 200, false))
        assertEquals(1f, MotionPacing.phase(250, 200, false))
        assertEquals(1f, MotionPacing.phase(200, 200, true))
    }
}
