package com.ai.codex.phone.background

import android.annotation.SuppressLint
import android.content.ComponentName
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import com.ai.codex.phone.a11y.SkydiveGuard
import com.ai.codex.phone.a11y.StrokeCursor

/**
 * One local call on an already approved root pipe. No shell input, display selector,
 * arbitrary key codes or pass-through objects from the remote data channel.
 */
internal object SkydiveRoot {
    private const val SCREEN = Display.DEFAULT_DISPLAY

    // The device may need to acknowledge a partial stroke before the next packet arrives.
    // A held contact belongs to exactly one session, window and physical endpoint.
    private class Contact(val id: String, val app: String, val window: Int, val x: Float, val y: Float,
        val down: Long, val end: (Boolean) -> Unit)
    private val penLock = Any()
    private var pen: Contact? = null
    private var timeout: java.util.concurrent.ScheduledFuture<*>? = null
    private val timer by lazy {
        java.util.concurrent.ScheduledThreadPoolExecutor(1, java.util.concurrent.ThreadFactory { task ->
            Thread(task, "pen-lift").apply { isDaemon = true }
        }).apply { removeOnCancelPolicy = true }
    }

    private fun detach(): Contact? {
        timeout?.cancel(false)
        timeout = null
        return pen.also { pen = null }
    }

    private fun lift(id: String, cancel: Boolean) = synchronized(penLock) {
        val old = pen
        if (old != null && old.id == id) {
            detach()
            old.end(cancel)
        }
    }

    private fun resume(id: String, pkg: String, window: Int, x: Float, y: Float): Long? =
        synchronized(penLock) {
            val old = detach() ?: return@synchronized null
            if (old.id == id && old.app == pkg && old.window == window &&
                old.x == x && old.y == y && SystemClock.uptimeMillis() - old.down < 8000L) old.down
            else { old.end(old.app != pkg || old.window != window); null }
        }

    private fun holdContact(next: Contact) = synchronized(penLock) {
        pen = next
        timeout = timer.schedule({
            synchronized(penLock) {
                if (pen === next) {
                    pen = null
                    timeout = null
                    runCatching { next.end(false) }
                }
            }
        }, StrokeCursor.HOLD_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private fun foreground(): String {
        val manager = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
        val task = Class.forName("android.app.IActivityTaskManager").getMethod("getFocusedRootTaskInfo")
            .invoke(manager) ?: error("no focus")
        require(task.javaClass.getField("displayId").getInt(task) == SCREEN)
        return (task.javaClass.getField("topActivity").get(task) as ComponentName).packageName
    }

    fun perform(context: Context, trees: PrivilegedTreeAccess, request: Bundle): Bundle {
        if (request.getString("action") == "endStroke") {
            lift(requireNotNull(request.getString("pen")), request.getBoolean("cancel"))
            return Bundle().apply { putBoolean(Proto.OK, true); putBoolean("sent", true) }
        }
        val display = requireNotNull(context.getSystemService(DisplayManager::class.java).getDisplay(SCREEN))
        val size = Point()
        @Suppress("DEPRECATION")
        display.getRealSize(size)
        val kind = request.getString("action")
        val read = kind == "inspect"
        val validUntil = request.getLong("expires")
        fun unlocked() = context.getSystemService(PowerManager::class.java).isInteractive &&
            !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        fun current() = SystemClock.elapsedRealtime() <= validUntil && unlocked() &&
            display.rotation == request.getInt("rotation", -1)
        require(request.getInt("width") == size.x && request.getInt("height") == size.y)
        require(validUntil - SystemClock.elapsedRealtime() <= if (read) 2800L else 1200L)
        val response = Bundle().apply { putBoolean(Proto.OK, true) }
        fun hold(reason: SkydiveGuard.Hold) = response.apply { putString("hold", reason.name) }
        if (!current()) return hold(SkydiveGuard.Hold.EXPIRED)
        val pkg = foreground()
        val denied = request.getStringArrayList("denied").orEmpty()
        SkydiveGuard.restriction(pkg, denied)?.let { return hold(it) }
        val expected = request.getString(Proto.PKG)
        val local = request.getBoolean("localGuard")
        val hosted = !read && pkg != expected
        if (!read) {
            if (expected == null || !local && pkg != request.getString("taskPackage"))
                return hold(SkydiveGuard.Hold.TRANSITION)
            SkydiveGuard.restriction(expected, denied)?.let { return hold(it) }
            if (hosted && !SkydiveGuard.launcherPair(context, pkg, expected))
                return hold(SkydiveGuard.Hold.IDENTITY)
        }
        val text = request.getString("text")
        require(text == null || kind == "text" && text.length in 1..2048)
        if (kind == "text") require(text != null)
        fun same(page: SkydiveGuard.Page): Boolean =
            page.task == pkg && page.pkg == expected && page.editor == request.getString("editor", "") &&
            page.id == request.getInt("window", -1) && (!page.sensitive || request.getBoolean("confirmed")) &&
            current() && foreground() == pkg
        if (read || !local || hosted || kind == "text" || kind == "enter") {
            val result = trees.read(this, display, pkg, "unreadable") { access ->
                // On a newly registered UiAutomation the first window list may still be empty.
                var windows = access.windows
                if (read && windows.isEmpty() && current()) {
                    Thread.sleep(55)
                    windows = access.windows
                }
                SkydiveGuard.inspect(context, windows, size.x, size.y, denied, request.getInt("barWindow", -1),
                    { access.rootInActiveWindow }, text, kind == "enter", pkg, ::same)
            }
            val page = result.page ?: return hold(result.hold ?: SkydiveGuard.Hold.READING)
            if (read) {
                if (!current()) return hold(SkydiveGuard.Hold.EXPIRED)
                if (page.task != pkg || foreground() != pkg) return hold(SkydiveGuard.Hold.TRANSITION)
                response.putString(Proto.PKG, page.pkg)
                response.putString("taskPackage", pkg)
                response.putString("editor", page.editor)
                response.putInt("window", page.id)
                response.putBoolean("sensitive", page.sensitive)
                return response
            }
            if (kind == "text" || kind == "enter") return response.apply { putBoolean("sent", true) }
            if (!same(page)) return response
        }
        val send = Sender(context)
        when (kind) {
            "back", "home", "recents" -> {
                val key = when (kind) {
                    "back" -> KeyEvent.KEYCODE_BACK
                    "home" -> KeyEvent.KEYCODE_HOME
                    else -> KeyEvent.KEYCODE_APP_SWITCH
                }
                require(current() && foreground() == pkg)
                val now = SystemClock.uptimeMillis()
                send.key(now, key, KeyEvent.ACTION_DOWN)
                send.key(now, key, KeyEvent.ACTION_UP)
            }
            "touch" -> {
                val duration = request.getLong("duration")
                val counts = requireNotNull(request.getIntArray("counts"))
                val points = requireNotNull(request.getFloatArray("points"))
                val limit = if (counts.size == 1) 256 else 64
                require(duration in 40L..1800L && counts.size in 1..10 && counts.all { it in 1..limit })
                require(points.size == 2 * counts.sum())
                for (i in points.indices step 2) {
                    require(points[i] >= 0 && points[i] < size.x && points[i + 1] >= 0 && points[i + 1] < size.y)
                }
                val cadence = MotionPacing.interval(display.refreshRate)
                require(current() && foreground() == pkg)
                val rotation = display.rotation
                val active = { unlocked() && display.rotation == rotation }
                val id = request.getString("pen")
                if (id != null) {
                    require(id.length == 36 && counts.size == 1 && counts[0] >= 2)
                    if (!send.draw(points, duration, id, pkg, request.getInt("window", -1),
                            request.getBoolean("keepDown"), request.getBoolean("resumePen"), cadence, active))
                        return response
                } else send.stroke(counts, points, duration, cadence, request.getBoolean("scroll"), active)
            }
            else -> error("unsupported")
        }
        return response.apply { putBoolean("sent", true) }
    }

    @SuppressLint("BlockedPrivateApi")
    private class Sender(context: Context) {
        private val manager = context.getSystemService(InputManager::class.java)
        private val inject = InputManager::class.java.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        private val display = InputEvent::class.java.getDeclaredMethod("setDisplayId", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }

        private fun send(event: InputEvent) {
            display.invoke(event, SCREEN)
            // WAIT_FOR_RESULT. A missing receipt never triggers a second attempt.
            check(inject.invoke(manager, event, 1) == true)
        }

        fun key(time: Long, key: Int, action: Int) = send(KeyEvent(time, SystemClock.uptimeMillis(),
            action, key, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD))

        // Deliver every corner in order, even when a busy InputManager delayed one sample.
        // A short line gets intermediate points as well, like a real moving finger.
        fun draw(path: FloatArray, duration: Long, id: String, pkg: String,
                 window: Int, keepDown: Boolean, mustResume: Boolean, cadence: Long, active: () -> Boolean): Boolean {
            val properties = arrayOf(MotionEvent.PointerProperties().apply {
                this.id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            })
            val coords = arrayOf(MotionEvent.PointerCoords().apply { pressure = 1f; size = .04f })
            val existing = resume(id, pkg, window, path[0], path[1])
            if (mustResume && existing == null) return false
            val segmentStart = SystemClock.uptimeMillis()
            val down = existing ?: segmentStart
            fun point(kind: Int, x: Float, y: Float) {
                coords[0].x = x
                coords[0].y = y
                val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), kind, 1, properties, coords,
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                try { send(e) } finally { e.recycle() }
            }
            var finished = false
            try {
                check(active())
                if (existing == null) point(MotionEvent.ACTION_DOWN, path[0], path[1])
                var checked = segmentStart
                MotionPacing.draw(path, duration, cadence, { SystemClock.uptimeMillis() - segmentStart }) { at, x, y ->
                    val wait = segmentStart + at - SystemClock.uptimeMillis()
                    if (wait > 0) Thread.sleep(wait)
                    val now = SystemClock.uptimeMillis()
                    check(now - segmentStart <= duration + 550)
                    if (now - checked >= 75) {
                        check(active() && foreground() == pkg)
                        checked = now
                    }
                    point(MotionEvent.ACTION_MOVE, x, y)
                }
                val lastX = path[path.size - 2]
                val lastY = path.last()
                check(active() && foreground() == pkg)
                if (keepDown) holdContact(Contact(id, pkg, window, lastX, lastY, down) { cancel ->
                    val valid = !cancel && runCatching { active() && foreground() == pkg }.getOrDefault(false)
                    point(if (valid) MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL, lastX, lastY)
                }) else point(MotionEvent.ACTION_UP, lastX, lastY)
                finished = true
                return true
            } finally {
                if (!finished) runCatching { point(MotionEvent.ACTION_CANCEL, coords[0].x, coords[0].y) }
            }
        }

        fun stroke(counts: IntArray, points: FloatArray, duration: Long, cadence: Long, scroll: Boolean,
                   active: () -> Boolean) {
            val down = SystemClock.uptimeMillis()
            val properties = Array(counts.size) { index ->
                MotionEvent.PointerProperties().apply { id = index; toolType = MotionEvent.TOOL_TYPE_FINGER }
            }
            val coords = Array(counts.size) { MotionEvent.PointerCoords().apply { pressure = 1f; size = .04f } }
            var fingers = 0
            fun emit(action: Int, phase: Float) {
                var offset = 0
                for (index in 0 until fingers) {
                    val last = counts[index] - 1
                    val t = phase * last
                    val p = offset + 2 * t.toInt()
                    val q = if (t.toInt() == last) p else p + 2
                    val fraction = t - t.toInt()
                    coords[index].x = points[p] + (points[q] - points[p]) * fraction
                    coords[index].y = points[p + 1] + (points[q + 1] - points[p + 1]) * fraction
                    offset += 2 * counts[index]
                }
                val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, fingers, properties, coords,
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                try { send(e) } finally { e.recycle() }
            }
            fun pointer(kind: Int) = kind or ((fingers - 1) shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            try {
                while (fingers < counts.size) {
                    fingers++
                    emit(if (fingers == 1) MotionEvent.ACTION_DOWN else pointer(MotionEvent.ACTION_POINTER_DOWN), 0f)
                }
                val moving = counts.any { it > 1 }
                val period = if (moving) cadence else 60L
                while (true) {
                    val elapsed = SystemClock.uptimeMillis() - down
                    if (elapsed >= duration) break
                    val deadline = MotionPacing.next(elapsed, period, duration)
                    Thread.sleep(deadline - elapsed)
                    check(active())
                    val now = SystemClock.uptimeMillis() - down
                    check(now <= duration + 550)
                    if (moving) emit(MotionEvent.ACTION_MOVE, MotionPacing.phase(now, duration, scroll))
                }
                check(active())
                while (fingers > 0) {
                    emit(if (fingers == 1) MotionEvent.ACTION_UP else pointer(MotionEvent.ACTION_POINTER_UP), 1f)
                    fingers--
                }
            } finally { if (fingers > 0) runCatching { emit(MotionEvent.ACTION_CANCEL, 0f) } }
        }
    }
}
