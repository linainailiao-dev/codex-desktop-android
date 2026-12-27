package com.ai.codex.phone.a11y

import com.ai.codex.phone.a11y.SkydiveTouch.Point
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SkydiveGestureTest {
    private val view = SkydiveTouch(480, 1056)
    private fun at(x: Double, y: Double) = JSONObject().put("x", x).put("y", y)
    private fun path(n: Int) = JSONObject().put("path", JSONArray().apply {
        for (i in 0 until n) put(at(10.0 + 360.0 * i / (n - 1), 100.0))
    })

    @Test fun straightInkHasTheSameSpeedAndEndpointsAtAnyDensity() {
        val expected = view.plan("drag", path(2), null)
        for (n in listOf(3, 17, 255, 256, 257, 640, 1024)) {
            val drag = view.plan("drag", path(n), null)
            assertEquals(expected.paths, drag.paths)
            assertEquals(expected.duration, drag.duration)
        }
        assertEquals(324L, expected.duration)
    }

    @Test fun explicitTimingAndBoundsRemainInForce() {
        assertEquals(110L, view.plan("drag", path(900).put("duration_ms", 110), null).duration)
        assertEquals(1800L, view.plan("drag", path(2).put("duration_ms", 6000), null).duration)
        assertThrows(IllegalArgumentException::class.java) { view.plan("drag", path(1025), null) }
        assertThrows(IllegalArgumentException::class.java) { view.plan("drag", path(2).put("duration_ms", -1), null) }
        assertThrows(IllegalArgumentException::class.java) { view.plan("tap", at(480.0, 50.0), null) }
        assertThrows(IllegalArgumentException::class.java) { view.plan("tap", at(-1.0, 1.0), null) }
    }

    @Test fun unnumberedAnchorAndRelativeSegmentsDoNotFabricateATap() {
        val anchor = view.plan("drag", at(8.0, 15.0), null)
        assertTrue(anchor.paths.isEmpty())
        val step = JSONObject().put("x", JSONObject().put("relative", 10))
        val tail = JSONObject().put("to", JSONObject().put("y", JSONObject().put("relative", -3)))
        val motion = view.plan("drag", JSONObject().put("segments", JSONArray().put(step).put(tail)), anchor.cursor)
        assertEquals(listOf(Point(8.0, 15.0), Point(18.0, 15.0), Point(18.0, 12.0)), motion.paths.single())
        assertEquals(Point(18.0, 12.0), motion.cursor)
    }

    @Test fun reversalClosedShapeAndTinyCornerStayInOrder() {
        val line = listOf(Point(0.0, 1.0), Point(10.0, 1.0), Point(8.0, 1.0), Point(5.0, 1.0))
        assertEquals(listOf(line.first(), line[1], line.last()), StrokePath.reduce(line))
        val loop = listOf(Point(0.0, 0.0), Point(4.0, 0.0), Point(4.0, 1.0), Point(0.0, 0.0))
        assertEquals(loop, StrokePath.reduce(loop))
        val tiny = listOf(Point(0.0, 0.0), Point(0.1, 0.0), Point(0.0, 0.0))
        assertEquals(tiny, StrokePath.reduce(tiny))
    }

    @Test fun longCurvesKeepTheLargeBendEvenAtTheIpcLimit() {
        val points = List(1024) { i -> Point(i * .25, if (i == 512) 340.0 else (i % 2).toDouble()) }
        val reduced = StrokePath.reduce(points)
        assertEquals(256, reduced.size)
        assertTrue(reduced.contains(points[512]))
        assertEquals(points.first(), reduced.first())
        assertEquals(points.last(), reduced.last())
        assertTrue(reduced.zipWithNext().all { it.first.x < it.second.x })
    }

    @Test fun packedMultitouchKeepsFingerOrderAndUsesTheNegotiatedSize() {
        val first = JSONArray().put(at(12.0, 14.0)).put(at(24.0, 30.0))
        val second = JSONArray().put(at(32.0, 40.0))
        val motion = view.plan("multi_touch", JSONObject().put("fingers", JSONArray().put(first).put(second)), null)
        assertEquals(listOf(2, 1), motion.paths.map { it.size })
        assertArrayEquals(floatArrayOf(24f, 28f, 48f, 60f, 64f, 80f), motion.coordinates(960, 2112, view), 0f)
        val pinch = view.plan("pinch", JSONObject().put("scale", 2.0), null)
        assertEquals(2, pinch.paths.size)
        assertFalse(pinch.paths[0].last() == pinch.paths[1].last())
        assertThrows(IllegalArgumentException::class.java) {
            view.plan("multi_touch", JSONObject().put("fingers", JSONArray().put(first)), null)
        }
    }

    @Test fun shortScrollAdaptsButFlingLongPressAndExplicitTimesKeepTheirMeaning() {
        val scroll = JSONObject().put("dy", 20)
        assertEquals(140L, view.plan("scroll", scroll, null).duration)
        assertEquals(120L, view.plan("fling", scroll, null).duration)
        assertEquals(510L, view.plan("scroll", scroll.put("duration_ms", 510), null).duration)
        assertEquals(48L, view.plan("tap", at(12.0, 10.0), null).duration)
        assertEquals(650L, view.plan("long_press", at(12.0, 10.0), null).duration)
    }

    @Test fun aCrossPacketStrokeEndsOnReleaseExpiryOrRevocation() {
        val state = StrokeCursor()
        val start = Point(10.0, 20.0)
        state.bind(1)
        state.drag(start, 20L, true, anchor = true)
        assertTrue(state.drawing(1, 900L))
        state.drag(start, 950L, true)
        assertTrue(state.drawing(1, 951L))
        assertFalse(state.drawing(1, 1370L))
        assertTrue(state.release())
        assertFalse(state.release())
        state.drag(start, 3000L, true)
        state.invalidate()
        assertFalse(state.drawing(1, 3001L))
        state.bind(1)
        assertNull(state.point)
        state.drag(start, 3100L, true)
        assertFalse(state.drawing(2, 3101L))
        state.bind(2)
        assertNull(state.point)
        state.drag(start, 4200L, false)
        assertFalse(state.drawing(2, 4201L))
        assertTrue(state.release())
    }
}
