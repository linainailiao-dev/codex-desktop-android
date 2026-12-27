package com.ai.codex.phone.a11y

import com.ai.codex.phone.a11y.SkydiveTouch.Point
import java.util.PriorityQueue
import kotlin.math.hypot
import kotlin.math.roundToLong

/** Bounded polyline in the negotiated video coordinate space. No screen contents are retained. */
internal object StrokePath {
    private const val MAX_POINTS = 256
    private const val TOLERANCE = 0.45 // video pixels

    private class Split(val left: Int, val right: Int, val at: Int, val error: Double)

    // Keep endpoints and spend the remaining point budget on the largest bends first.
    // Distance is measured to a finite segment, so returning along the same line is a bend.
    fun reduce(points: List<Point>): List<Point> {
        if (points.size <= 2) return points
        val splits = PriorityQueue<Split>(compareByDescending<Split> { it.error }.thenBy { it.at })
        val kept = BooleanArray(points.size)
        kept[0] = true
        kept[points.lastIndex] = true
        fun inspect(left: Int, right: Int) {
            if (right - left < 2) return
            val a = points[left]
            val dx = points[right].x - a.x
            val dy = points[right].y - a.y
            val squared = dx * dx + dy * dy
            var error = if (squared == 0.0) 0.0 else TOLERANCE * TOLERANCE
            var at = -1
            for (i in left + 1 until right) {
                val x = points[i].x - a.x
                val y = points[i].y - a.y
                val t = if (squared == 0.0) 0.0 else ((x * dx + y * dy) / squared).coerceIn(0.0, 1.0)
                val ex = x - t * dx
                val ey = y - t * dy
                val distance = ex * ex + ey * ey
                if (distance > error) { at = i; error = distance }
            }
            if (at >= 0) splits.add(Split(left, right, at, error))
        }
        inspect(0, points.lastIndex)
        var count = 2
        while (count < MAX_POINTS && splits.isNotEmpty()) {
            val split = splits.remove()
            kept[split.at] = true
            count++
            inspect(split.left, split.at)
            inspect(split.at, split.right)
        }
        if (count == points.size) return points
        return ArrayList<Point>(count).apply {
            for (i in points.indices) if (kept[i]) add(points[i])
        }
    }

    // Density varies with packetization. A repeated sample must not add a fixed gesture delay.
    fun duration(path: List<Point>, pixels: Int, requested: Long, estimated: Boolean): Long {
        if (!estimated && requested > 0L) return requested.coerceIn(40L, 1800L)
        var distance = 0.0
        for (i in 1 until path.size) {
            val a = path[i - 1]
            val b = path[i]
            distance += hypot(b.x - a.x, b.y - a.y)
        }
        return maxOf(requested, (distance * 950.0 / pixels).roundToLong()).coerceIn(40L, 1800L)
    }
}
