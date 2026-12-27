package com.ai.codex.phone.a11y

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot
import kotlin.math.roundToLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Positions are pixels of the negotiated video, including when the encoder scales a tall display. */
internal class SkydiveTouch(val w: Int, val h: Int) {
    data class Point(val x: Double, val y: Double)
    data class Motion(val paths: List<List<Point>>, val duration: Long, val label: String, val cursor: Point) {
        // All fingers share the same source geometry. No boxed Float lists on the IPC path.
        fun coordinates(width: Int, height: Int, viewport: SkydiveTouch): FloatArray {
            val result = FloatArray(2 * paths.sumOf { it.size })
            var index = 0
            for (track in paths) for (i in track.indices) {
                val p = track[i]
                result[index++] = (p.x * width / viewport.w).toFloat().coerceAtMost(width - 1f)
                result[index++] = (p.y * height / viewport.h).toFloat().coerceAtMost(height - 1f)
            }
            return result
        }
    }

    private fun at(x: Double, y: Double): Point {
        require(x >= 0 && y >= 0 && x < w && y < h)
        return Point(x, y)
    }

    private fun axis(value: Any?, origin: Double?, fallback: Double? = origin): Double {
        val n = when (value) {
            null, JSONObject.NULL -> requireNotNull(fallback)
            is Number -> value.toDouble()
            is JSONObject -> {
                require(value.has("absolute") xor value.has("relative"))
                if (value.has("absolute")) value.getDouble("absolute")
                else requireNotNull(origin) + value.getDouble("relative")
            }
            else -> error("coordinate")
        }
        require(n.isFinite())
        return n
    }

    fun target(cmd: JSONObject, cursor: Point?): Point = at(
        axis(cmd.opt("x"), cursor?.x), axis(cmd.opt("y"), cursor?.y)
    )

    private fun pinch(c: Point, cmd: JSONObject): List<List<Point>> {
        val factor = cmd.getDouble("scale")
        require(factor in 0.08..12.0 && abs(factor - 1) > 0.005)
        // Use the axis with more room and shrink both radii by the same factor near an edge.
        val roomX = min(c.x, w - 1 - c.x)
        val roomY = min(c.y, h - 1 - c.y)
        val room = max(roomX, roomY) * .90
        val span = if (cmd.has("span")) cmd.getDouble("span") else min(w,h) * .36
        require(span.isFinite() && span > 0)
        val start = min(span / 2, room / max(1.0, factor))
        val end = start * factor
        require(min(start, end) >= 4.0)
        fun point(radius: Double) =
            if (roomX >= roomY) at(c.x + radius, c.y) else at(c.x, c.y + radius)
        return listOf(listOf(point(-start), point(-end)), listOf(point(start), point(end)))
    }

    private fun tracks(cmd: JSONObject): List<List<Point>> {
        val group = cmd.getJSONArray("fingers")
        require(group.length() in 2..10)
        return List(group.length()) { i ->
            val samples = group.optJSONArray(i) ?: group.getJSONObject(i).getJSONArray("points")
            require(samples.length() in 1..64)
            List(samples.length()) { j -> target(samples.getJSONObject(j), null) }
        }
    }

    /** Convert an ordered drag stream to one pen-down path. Coordinates stay in video
     * pixels until dispatch. A relative step is relative to the preceding point. */
    private fun drag(cmd: JSONObject, cursor: Point?): Motion {
        val segments = cmd.optJSONArray("segments") ?: JSONArray().put(cmd)
        require(segments.length() in 1..384)
        val path = ArrayList<Point>()
        var duration = 0L
        var estimated = false
        fun append(p: Point) {
            if (p != path.lastOrNull()) path.add(p)
            require(path.size <= 1024)
        }
        fun sample(point: Any) {
            val prev = path.lastOrNull()
            when (point) {
                is JSONObject -> {
                    require(point.has("x") || point.has("y"))
                    append(target(point, prev))
                }
                is JSONArray -> {
                    require(point.length() == 2)
                    append(at(axis(point.get(0), prev?.x), axis(point.get(1), prev?.y)))
                }
                else -> error("invalid point")
            }
        }
        for (i in 0 until segments.length()) {
            val part = segments.getJSONObject(i)
            val from = part.optJSONObject("from") ?: part.optJSONObject("start")
            val points = part.optJSONArray("path") ?: part.optJSONArray("points")
            if (i == 0) {
                if (from != null) append(target(from, cursor))
                else if (cursor != null && points == null) append(cursor)
            } else require(from == null)
            val before = path.size
            if (points != null) {
                require(points.length() in 1..1024)
                for (j in 0 until points.length()) sample(points.get(j))
            }
            val end = part.optJSONObject("to") ?: part.optJSONObject("end")
            when {
                end != null -> sample(end)
                part.has("x") || part.has("y") -> sample(part)
            }
            if (part.has("duration_ms")) {
                duration += part.getLong("duration_ms").also { require(it in 0L..6000L) }
            } else if (path.size > before) estimated = true
        }
        require(path.isNotEmpty())
        // A zero-distance drag can be the first anchor. Never inject a tap for it.
        if (path.size == 1) return Motion(emptyList(), 0L, "笔画起点", path.first())
        val line = StrokePath.reduce(path)
        duration = StrokePath.duration(line, max(w, h), duration, estimated)
        return Motion(listOf(line), duration, if (line.size > 2) "连续笔画" else "拖动", line.last())
    }

    fun plan(kind: String, cmd: JSONObject, cursor: Point?): Motion {
        fun duration(normal: Int) = cmd.optLong("duration_ms", normal.toLong()).also { require(it in 40L..1800L) }
        if (kind == "multi_touch" || kind == "multitouch") {
            val paths = tracks(cmd)
            return Motion(paths, duration(380), "多指手势", paths[0].last())
        }
        if (kind == "drag") return drag(cmd, cursor)
        val start = cursor ?: Point(w / 2.0, h / 2.0)
        val p = target(cmd, if (kind == "pinch" || kind == "scroll" || kind == "fling") start else cursor)
        return when (kind) {
            "click", "tap", "long_press" -> {
                val button = cmd.optString("button", "left").lowercase()
                require(button in listOf("", "left", "primary", "right", "secondary"))
                val hold = kind == "long_press" || button == "right" || button == "secondary"
                val ms = if (hold) cmd.optLong("ms", 650).also { require(it in 450L..1800L) } else 48L
                Motion(listOf(listOf(p)), ms, if (hold) "长按" else "点按", p)
            }
            "pinch" -> Motion(pinch(p, cmd), duration(440), "双指缩放", p)
            "scroll", "fling" -> {
                val dx = axis(cmd.opt("dx"), 0.0)
                val dy = axis(cmd.opt("dy"), 0.0)
                require(abs(dx) + abs(dy) > .5)
                // A positive scroll delta moves the content up. Keep swipes away from system edges.
                val q = at((p.x - dx).coerceIn(w * .05, w * .95), (p.y - dy).coerceIn(h * .06, h * .94))
                require(abs(p.x - q.x) + abs(p.y - q.y) >= 1)
                val travel = hypot(p.x - q.x, p.y - q.y) / max(w, h)
                val ms = if (kind == "fling") 120 else (115 + travel * 430).roundToLong().toInt().coerceIn(140, 340)
                Motion(listOf(listOf(p, q)), duration(ms), "滑动", p)
            }
            else -> error("unsupported")
        }
    }
}
