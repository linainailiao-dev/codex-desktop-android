package com.ai.codex.phone.background

import kotlin.math.hypot
import kotlin.math.roundToLong

/** Relative to ACTION_DOWN, using the same monotonic clock as MotionEvent. */
internal object MotionPacing {
    fun interval(hz: Float): Long =
        if (hz.isFinite() && hz > 0) (1000.0 / hz).roundToLong().coerceIn(8L, 16L) else 16L

    fun next(elapsed: Long, period: Long, duration: Long): Long {
        val tick = (elapsed / period + 1) * period
        return if (tick + period / 2 > duration) duration else tick
    }

    fun phase(elapsed: Long, duration: Long, scroll: Boolean): Float {
        val t = (elapsed.toFloat() / duration).coerceIn(0f, 1f)
        // A short scroll should slow before lift. A deliberate fling retains its release speed.
        return if (scroll) t * (2f - t) else t
    }

    /**
     * Spread time by physical distance, including on curves with uneven source sampling.
     * Preserve corners and exact endpoints, but never replay a backlog of interpolation ticks.
     */
    inline fun draw(points: FloatArray, duration: Long, period: Long, elapsed: () -> Long,
                    move: (Long, Float, Float) -> Unit) {
        val count = points.size / 2
        require(count >= 2 && points.size == count * 2)
        val distance = DoubleArray(count)
        for (i in 1 until count) {
            val j = i * 2
            distance[i] = distance[i - 1] + hypot((points[j] - points[j - 2]).toDouble(),
                (points[j + 1] - points[j - 1]).toDouble())
        }
        val length = distance.last()
        require(length > 0 && length.isFinite())
        var tick = period
        for (i in 1 until count) {
            val j = i * 2
            val a = distance[i - 1] * duration / length
            val b = distance[i] * duration / length
            val end = if (i == count - 1) duration else b.roundToLong()
            val x = points[j - 2]
            val y = points[j - 1]
            while (tick + period / 2 <= end) {
                val now = elapsed()
                if (now > tick || tick < a + period / 2) {
                    tick = maxOf(tick + period, ((now + period - 1) / period) * period)
                    continue
                }
                val t = ((tick - a) / (b - a)).toFloat().coerceIn(0f, 1f)
                move(tick, x + (points[j] - x) * t, y + (points[j + 1] - y) * t)
                tick += period
            }
            // Sending the exact floats is important for identifying a continued Root contact.
            move(end, points[j], points[j + 1])
        }
    }
}
