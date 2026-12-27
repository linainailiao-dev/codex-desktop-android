package com.ai.codex.phone.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import com.ai.codex.phone.AppEntry
import android.graphics.Path
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import com.ai.codex.phone.PhoneControl
import com.ai.codex.phone.background.PrivilegedChannel
import com.ai.codex.phone.background.Proto
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import org.json.JSONObject

/** One owner for physical input, the selected root pipe and a revocable video permission. */
class SkydiveDevice(context: Context, useRoot: Boolean, initialWidth: Int, initialHeight: Int,
                     private val stop: Consumer<String>, private val checkSoon: Runnable) {
    companion object {
        @Volatile private var owner: SkydiveDevice? = null
        internal fun inUse() = owner != null
        internal fun abort(reason: String) { owner?.let { it.revoke(); it.stop.accept(reason) } }
        internal fun windowChanged(id: Int = -1) {
            val current = owner ?: return
            if (id < 0 || id != current.barWindowId) {
                current.revoke()
                current.checkSoon.run()
            }
        }
        @JvmStatic fun accessibilityReady() = PhoneA11yService.instance != null
        @JvmStatic fun rootReady(context: Context) = PhoneControl.get(context).background.streamingRoot() != null
        @JvmStatic fun requestRoot(context: Context, active: BooleanSupplier): Boolean {
            val phone = PhoneControl.get(context)
            if (!phone.isEnabled() || inUse() || phone.busyForStreaming()) return false
            return phone.background.prepareRoot { active.asBoolean && phone.isEnabled() && !inUse() }["ok"] == true
        }

        @JvmStatic fun unavailable(context: Context, root: Boolean): String? {
            val phone = PhoneControl.get(context)
            return when {
                !phone.isEnabled() -> "请先启用手机操控"
                phone.isLocked() -> "请先解锁手机"
                phone.busyForStreaming() -> "请先结束正在进行的手机操控任务"
                root && !rootReady(context) -> "Root 通道已断开，请重新授权"
                !accessibilityReady() && !root -> "请授权 Root 或开启无障碍服务"
                !accessibilityReady() && Build.VERSION.SDK_INT < 34 -> "Android 14 以下需要无障碍服务保护敏感页面"
                !accessibilityReady() && !Settings.canDrawOverlays(context) -> "请允许显示悬浮窗，以便随时暂停或停止"
                else -> null
            }
        }
    }

    fun interface Review { fun ask(question: String): Boolean }
    private val app = context.applicationContext
    private val phone = PhoneControl.get(app)
    private val main = Handler(Looper.getMainLooper())
    private val service = PhoneA11yService.instance
    private val root: PrivilegedChannel? = if (useRoot) requireNotNull(phone.background.streamingRoot()) else null
    private val display = requireNotNull(app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY))
    private val rotation = display.rotation
    @Suppress("DEPRECATION")
    private val size = Point().also { display.getRealSize(it) }
    @Volatile private var geometry = SkydiveTouch(initialWidth, initialHeight)

    /** A different encoder size invalidates the old cursor, pen and all pending coordinates. */
    fun updateVideoSize(width: Int, height: Int): Boolean {
        require(width > 0 && height > 0)
        if (geometry.w == width && geometry.h == height) return false
        revoke()
        geometry = SkydiveTouch(width, height)
        return true
    }
    private val epoch = AtomicLong(1L)
    private data class Grant(val page: SkydiveGuard.Page, val epoch: Long, val until: Long)
    @Volatile private var grant: Grant? = null
    @Volatile var barWindowId: Int = -1
    @Volatile private var held = SkydiveGuard.Hold.NO_WINDOW
    fun holdMessage(): String = if (grant != null && visibleEpoch() < 0)
        SkydiveGuard.Hold.READING.label else held.label
    private val pointer = StrokeCursor()
    fun continuesStroke(window: Long) = pointer.drawing(window, SystemClock.uptimeMillis())
    private val heldPen = java.util.concurrent.atomic.AtomicReference<String?>()
    private fun lift(cancel: Boolean) {
        val channel = root ?: return
        val pen = heldPen.getAndSet(null) ?: return
        val end = Runnable {
            runCatching {
                channel.execute(Bundle().apply {
                    putString(Proto.OP, Proto.OP_LIVE_SCREEN)
                    putString("action", "endStroke")
                    putString("pen", pen)
                    putBoolean("cancel", cancel)
                })
            }
        }
        if (cancel) Thread(end, "stroke-cancel").start() else end.run()
    }
    fun cancelStroke() {
        pointer.invalidate()
        lift(true)
    }
    private val approved = mutableSetOf<String>()
    private var taskApproved = false
    private val controlPrefs = app.getSharedPreferences("skydive-controls", Context.MODE_PRIVATE)
    @Volatile private var failuresSince = 0L

    fun acquire(): Boolean = synchronized(Companion) {
        if (owner != null || unavailable(app, root != null) != null ||
            root != null && !phone.background.streamingRootCurrent(root)) false
        else { owner = this; true }
    }
    fun release() = synchronized(Companion) {
        revoke()
        if (owner === this) owner = null
    }
    fun revoke() { epoch.incrementAndGet(); grant = null; held = SkydiveGuard.Hold.TRANSITION; cancelStroke() }
    fun visibleEpoch(): Long {
        val g = grant ?: return -1L
        return if (owner === this && g.epoch == epoch.get() && SystemClock.elapsedRealtime() < g.until) g.epoch else -1L
    }
    fun haltReason(): String? = when {
        owner !== this || !phone.isEnabled() -> "手机操控已关闭"
        phone.isLocked() -> "屏幕已关闭或锁定"
        !display.isValid || display.rotation != rotation -> "屏幕方向已变化，请重新开启共享"
        root != null && !phone.background.streamingRootCurrent(root) -> "Root 已断开，未重放任何操作"
        service != null && service !== PhoneA11yService.instance -> "无障碍服务已断开"
        service == null && !Settings.canDrawOverlays(app) -> "悬浮窗权限已关闭"
        failuresSince > 0L && SystemClock.elapsedRealtime() - failuresSince > 45000L ->
            "窗口读取持续失败，已结束共享。请检查 Root 或无障碍连接"
        else -> null
    }

    private fun packet(action: String, page: SkydiveGuard.Page? = null) = Bundle().apply {
        putString(Proto.OP, Proto.OP_LIVE_SCREEN)
        putString("action", action)
        putInt("barWindow", barWindowId)
        putInt("width", size.x); putInt("height", size.y); putInt("rotation", rotation)
        putLong("expires", SystemClock.elapsedRealtime() + if (page == null) 2600L else 1100L)
        putStringArrayList("denied", ArrayList(phone.policies().denyPackages))
        if (page != null) {
            putString(Proto.PKG, page.pkg)
            putString("taskPackage", page.task)
            putString("editor", page.editor)
            putInt("window", page.id)
            putBoolean("localGuard", service != null)
            putBoolean("confirmed", page.sensitive)
        }
    }

    private fun inspect(): SkydiveGuard.Result {
        val deny = phone.policies().denyPackages
        if (service != null) return SkydiveGuard.inspect(app, service.windows, size.x, size.y, deny,
            barWindowId, { service.rootInActiveWindow })
        val result = requireNotNull(root).execute(packet("inspect"))
        check(result.getBoolean(Proto.OK))
        val pkg = result.getString(Proto.PKG) ?: return SkydiveGuard.held(
            SkydiveGuard.Hold.entries.firstOrNull { it.name == result.getString("hold") } ?: SkydiveGuard.Hold.READING)
        SkydiveGuard.restriction(pkg, deny)?.let { return SkydiveGuard.held(it) }
        val task = result.getString("taskPackage") ?: return SkydiveGuard.held(SkydiveGuard.Hold.IDENTITY)
        val editor = result.getString("editor").orEmpty()
        SkydiveGuard.restriction(task, deny)?.let { return SkydiveGuard.held(it) }
        if (editor.isNotBlank()) SkydiveGuard.restriction(editor, deny)?.let { return SkydiveGuard.held(it) }
        return SkydiveGuard.Result(SkydiveGuard.Page(pkg, result.getInt("window"),
            result.getBoolean("sensitive"), task, editor))
    }

    /** The video callback reads only a short-lived receipt. Never do window IPC on WebRTC's texture thread. */
    @Synchronized fun refresh(): Boolean {
        var version = epoch.get()
        val result = try { inspect().also { failuresSince = 0L } }
        catch (_: Exception) {
            if (failuresSince == 0L) failuresSince = SystemClock.elapsedRealtime()
            SkydiveGuard.held(if (service == null) SkydiveGuard.Hold.ROOT else SkydiveGuard.Hold.ACCESS)
        }
        if (version != epoch.get()) return false
        val page = result.page
        if (page == null || owner !== this || phone.isLocked()) {
            if (grant != null) revoke()
            held = result.hold ?: SkydiveGuard.Hold.TRANSITION
            return false
        }
        val before = grant
        if (before != null && (before.page.pkg != page.pkg || before.page.id != page.id ||
                before.page.task != page.task || before.page.editor != page.editor)) {
            if (!epoch.compareAndSet(version, version + 1)) return false
            cancelStroke()
            version++
        }
        grant = Grant(page, version, SystemClock.elapsedRealtime() + 1150L)
        return visibleEpoch() == version
    }

    private fun onMain(valid: BooleanSupplier, duration: Long, action: (Consumer<Boolean>) -> Unit): Boolean {
        val finished = CountDownLatch(1)
        val live = AtomicBoolean(true)
        val success = AtomicBoolean()
        val complete = Consumer<Boolean> { ok -> success.set(ok); finished.countDown() }
        val deadline = SystemClock.elapsedRealtime() + 300L
        main.post {
            if (!live.get() || SystemClock.elapsedRealtime() > deadline || !valid.asBoolean) complete.accept(false)
            else try { action(complete) } catch (_: Exception) { complete.accept(false) }
        }
        return try { finished.await(duration + 900L, TimeUnit.MILLISECONDS) && success.get() }
        finally { live.set(false) }
    }

    private fun touch(motion: SkydiveTouch.Motion, page: SkydiveGuard.Page, valid: BooleanSupplier,
                      draw: Boolean, keep: Boolean, scroll: Boolean, viewport: SkydiveTouch): Boolean {
        // Map from a single, immutable video coordinate space for all fingers in a gesture.
        fun px(x: Double) = (x * size.x / viewport.w).toFloat().coerceAtMost(size.x - 1f)
        fun py(y: Double) = (y * size.y / viewport.h).toFloat().coerceAtMost(size.y - 1f)
        val paths = motion.paths
        if (root != null) {
            val previous = if (draw) heldPen.get() else null
            val pen = if (draw) previous ?: java.util.UUID.randomUUID().toString() else null
            val req = packet("touch", page).apply {
                if (pen != null) {
                    putString("pen", pen)
                    putBoolean("keepDown", keep)
                    putBoolean("resumePen", previous != null)
                }
                putBoolean("scroll", scroll)
                putLong("duration", motion.duration)
                putIntArray("counts", IntArray(paths.size) { paths[it].size })
                putFloatArray("points", motion.coordinates(size.x, size.y, viewport))
            }
            if (pen != null) heldPen.set(pen)
            val sent = root.execute(req) {
                check(valid.asBoolean)
                InjectGuard.mark(motion.duration + 650)
            }.getBoolean("sent")
            if (pen != null && !sent) cancelStroke()
            else if (pen != null && !keep) heldPen.compareAndSet(pen, null)
            return sent
        }
        val a11y = service ?: return false
        if (paths.size > GestureDescription.getMaxStrokeCount()) return false
        val builder = GestureDescription.Builder()
        for (stroke in paths) {
            val path = Path()
            stroke.forEachIndexed { i, p ->
                if (i == 0) path.moveTo(px(p.x), py(p.y)) else path.lineTo(px(p.x), py(p.y))
            }
            builder.addStroke(GestureDescription.StrokeDescription(path, 0, motion.duration))
        }
        val gesture = builder.build()
        return onMain(valid, motion.duration) { done ->
            InjectGuard.mark(motion.duration)
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(description: GestureDescription) { done.accept(true) }
                override fun onCancelled(description: GestureDescription) { done.accept(false) }
            }
            if (!a11y.dispatchGesture(gesture, callback, main)) done.accept(false)
        }
    }

    private fun key(name: String, page: SkydiveGuard.Page, valid: BooleanSupplier): Boolean {
        val code = when (name) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            else -> return false
        }
        if (root != null) return root.execute(packet(name, page)) {
            check(valid.asBoolean); InjectGuard.mark(200)
        }.getBoolean("sent")
        return onMain(valid, 0L) { done ->
            InjectGuard.mark(0)
            done.accept(service?.performGlobalAction(code) == true)
        }
    }

    private fun write(value: String?, page: SkydiveGuard.Page, valid: BooleanSupplier): Boolean {
        if (service != null) {
            return SkydiveGuard.inspect(app, service.windows, size.x, size.y, phone.policies().denyPackages,
                barWindowId, { service.rootInActiveWindow }, value, value == null) {
                it == page && valid.asBoolean
            }.page != null
        }
        val req = packet(if (value == null) "enter" else "text", page)
        if (value != null) req.putString("text", value)
        return root?.execute(req) { check(valid.asBoolean) }?.getBoolean("sent") == true
    }

    /** Local routing is offered only for explicit typed requests, never for arbitrary screen content. */
    fun appForTask(text: String): String? {
        if (!SkydiveAppTarget.candidate(text)) return null
        return SkydiveAppTarget.resolve(text, phone.system().apps())?.packageName
    }

    fun isTargetVisible(pkg: String): Boolean {
        val current = grant ?: return false
        return current.page.pkg == pkg && visibleEpoch() == current.epoch
    }

    // Resolve only installed launcher entries. No remote intent, URI, component or extras.
    private fun launchTarget(cmd: JSONObject): AppEntry? {
        val name = sequenceOf("package", "app", "name").map { cmd.optString(it).trim() }
            .firstOrNull { it.length in 1..180 } ?: return null
        val apps = phone.system().apps()
        return apps.singleOrNull { it.packageName == name }
            ?: apps.singleOrNull { it.label.equals(name, ignoreCase = true) }
    }

    private fun launcherIntent(entry: AppEntry): Intent? {
        val pkg = entry.packageName
        val pm = app.packageManager
        val intent = pm.getLaunchIntentForPackage(pkg) ?: return null
        val actual = pm.resolveActivity(intent, 0)?.activityInfo ?: return null
        if (actual.packageName != pkg || actual.applicationInfo.uid != entry.identity.uid ||
            !actual.exported || !actual.enabled || intent.component?.packageName != pkg) return null
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    }

    // Only a direct user-authored request may start an app from the still-visible sharing
    // screen. If confirmation is needed, use the usual reviewed path after a fresh frame.
    fun hasLaunchRequest(task: String) = SkydiveAppTarget.candidate(task)
    fun initialTarget(task: String): AppEntry? = SkydiveAppTarget.resolve(task, phone.system().apps())
    fun openFromPanel(activity: android.app.Activity, entry: AppEntry): Boolean {
        val pkg = entry.packageName
        val policy = phone.policies()
        if (owner !== this || phone.isLocked() || !phone.isEnabled() || activity.isFinishing || activity.isDestroyed ||
            SkydiveGuard.restriction(pkg, policy.denyPackages) != null) return false
        val trusted = policy.alwaysAllowEnabled && pkg in policy.alwaysAllowPackages
        if (policy.confirmMode != com.ai.codex.phone.ConfirmMode.ALWAYS &&
            (policy.confirmMode == com.ai.codex.phone.ConfirmMode.TASK || pkg in policy.confirmEveryWritePackages ||
                !trusted && controlPrefs.getBoolean("reviewFirst", false))) return false
        val intent = launcherIntent(entry) ?: return false
        return runCatching { activity.startActivity(intent); revoke(); checkSoon.run(); true }.getOrDefault(false)
    }

    private fun launch(entry: AppEntry, valid: BooleanSupplier): Boolean {
        val pkg = entry.packageName
        val intent = launcherIntent(entry) ?: return false
        if (grant?.page?.pkg == pkg && valid.asBoolean) return true
        val started = onMain(valid, 0) { done ->
            if (SkydiveGuard.restriction(pkg, phone.policies().denyPackages) != null) done.accept(false)
            else {
                (service ?: app).startActivity(intent)
                revoke()
                checkSoon.run()
                done.accept(true)
            }
        }
        if (!started) return false
        // A background start can be silently ignored by Android. Wait for a fresh receipt.
        val deadline = SystemClock.elapsedRealtime() + 3800L
        while (owner === this && SystemClock.elapsedRealtime() < deadline) {
            val seen = grant
            if (seen != null && seen.page.pkg == pkg && visibleEpoch() == seen.epoch) return true
            Thread.sleep(80L)
        }
        return false
    }

    /** Called by one serial worker. Every queued action carries its original window generation. */
    fun execute(raw: String, cmd: JSONObject, version: Long, keyboard: Boolean,
                valid: BooleanSupplier, review: Review): String? {
        val viewport = geometry
        val fresh = BooleanSupplier {
            version > 0 && viewport === geometry && visibleEpoch() == version && valid.asBoolean
        }
        if (!fresh.asBoolean) return "stale_frame"
        pointer.bind(version)
        val cursor = pointer.point
        val kind = when (raw) {
            "gesture" -> cmd.optString("name", cmd.optString("gesture")).lowercase()
            "press", "key" -> when (cmd.optString("key", cmd.optString("name")).lowercase()) {
                "back", "escape", "esc", "alt+left" -> "back"
                "home", "win", "meta" -> "home"
                "enter", "return" -> "enter"
                "alt+tab", "recents" -> "recents"
                else -> return "unsupported_key"
            }
            else -> raw
        }
        val continuation = continuesStroke(version)
        val drawing = kind == "drag" || kind == "move" && continuation
        val first = cmd.optJSONArray("segments")?.optJSONObject(0) ?: cmd
        val explicit = first.has("from") || first.has("start") || first.has("path") || first.has("points")
        if (!drawing || !continuation || explicit) lift(false)
        if (kind == "move" && !drawing) {
            // A grouped continuation that expired during planning cannot become a new contact.
            if (cmd.has("segments")) return "no_contact"
            pointer.move(viewport.target(cmd, cursor))
            return null
        }
        if (kind == "release") return if (pointer.release()) null else "no_contact"
        val keep = drawing && cmd.optBoolean("continueStroke")
        pointer.release()
        val target = if (kind == "launch_app" || kind == "open_app")
            launchTarget(cmd) ?: return "app_unavailable" else null
        val writing = kind == "text" || kind == "type" || kind == "enter"
        if (writing && !keyboard) return "typing_disabled"
        val content = if (writing && kind != "enter") cmd.getString("text") else null
        if (content != null && content.length !in 1..2048) return "invalid_text"
        val motion = when (kind) {
            "drag", "move" -> viewport.plan("drag", cmd, cursor)
            "click", "tap", "long_press", "pinch", "fling", "scroll", "multi_touch", "multitouch" ->
                viewport.plan(kind, cmd, cursor)
            "back", "home", "recents", "enter", "text", "type", "launch_app", "open_app" -> null
            else -> return "unsupported_command"
        }
        if (drawing && motion != null && motion.paths.isEmpty()) {
            if (!keep) lift(false)
            pointer.drag(motion.cursor, SystemClock.uptimeMillis(), keep, anchor = true)
            return null
        }
        // The existing receipt covers planning. Revalidate once, immediately before dispatch,
        // including after any user interaction. Do not scan the UI twice for every point.
        if (!fresh.asBoolean) return "stale_frame"
        val page = grant?.page ?: return "blocked"
        val policy = phone.policies()
        val destination = target?.packageName ?: page.pkg
        if (SkydiveGuard.restriction(destination, policy.denyPackages) != null ||
            SkydiveGuard.restriction(page.task, policy.denyPackages) != null ||
            page.editor.isNotEmpty() && SkydiveGuard.restriction(page.editor, policy.denyPackages) != null)
            return "blocked"
        val trusted = policy.alwaysAllowEnabled && destination in policy.alwaysAllowPackages
        val taskMode = policy.confirmMode == com.ai.codex.phone.ConfirmMode.TASK
        if (!taskMode) taskApproved = false
        val waived = policy.confirmMode == com.ai.codex.phone.ConfirmMode.ALWAYS || taskMode && taskApproved
        val ask = !waived && (taskMode || writing || page.sensitive || page.pkg in policy.confirmEveryWritePackages ||
            page.task in policy.confirmEveryWritePackages || page.editor in policy.confirmEveryWritePackages ||
            destination in policy.confirmEveryWritePackages ||
            (!trusted && controlPrefs.getBoolean("reviewFirst", false) && destination !in approved))
        if (ask) {
            val verb = motion?.label ?: when (kind) {
                "launch_app", "open_app" -> "打开应用"
                "enter" -> "回车提交"
                "back" -> "返回"
                "home" -> "回到桌面"
                "recents" -> "打开最近任务"
                else -> "替换输入框内容（" + content?.length + " 字符）"
            }
            val question = if (taskMode) "本次共享免确认？" + verb else verb + " · " + destination
            if (!review.ask(question)) return "user_declined"
            if (taskMode) taskApproved = true
            approved.add(destination)
        }
        if (!fresh.asBoolean || !refresh() || grant?.page != page || !fresh.asBoolean || haltReason() != null)
            return "stale_frame"
        val sent = when {
            motion != null -> touch(motion, page, fresh, drawing, keep, kind == "scroll", viewport).also { sent ->
                if (sent && drawing) pointer.drag(motion.cursor, SystemClock.uptimeMillis(), keep)
                else if (sent) pointer.move(motion.cursor)
            }
            target != null -> launch(target, fresh)
            writing -> write(content, page, fresh)
            else -> key(kind, page, fresh)
        }
        return if (sent) null else "input_rejected"
    }
}
