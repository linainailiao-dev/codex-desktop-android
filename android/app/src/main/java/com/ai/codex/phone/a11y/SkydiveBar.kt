package com.ai.codex.phone.a11y

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.LinearLayout
import android.widget.TextView
import java.util.function.Consumer
import kotlin.math.roundToInt

/** Visible while sharing. Keep only public status and actions here. Reject injected approvals. */
class SkydiveBar(context: Context, private val action: Consumer<String>) {
    private val a11y = PhoneA11yService.instance
    private val ui = a11y?.overlayWindowContext() ?: context.applicationContext
    private val wm = ui.getSystemService(WindowManager::class.java)
    private fun dp(n: Int) = (ui.resources.displayMetrics.density * n).roundToInt()
    private val box = LinearLayout(ui).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(9), dp(2), dp(4), dp(2))
        background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(0xf51c2028.toInt()) }
        elevation = dp(5).toFloat()
    }
    private val params = LayoutParams(minOf(dp(310), ui.resources.displayMetrics.widthPixels - dp(12)), dp(50),
        if (a11y != null) LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else LayoutParams.TYPE_APPLICATION_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START
        x = dp(12); y = dp(28)
        title = "Skydive"
    }
    private fun label(width: Int, color: Int) = TextView(ui).apply {
        textSize = if (width == 0) 12f else 14f
        gravity = if (width == 0) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER
        maxLines = if (width == 0) 2 else 1
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(color)
        filterTouchesWhenObscured = true
        box.addView(this, LinearLayout.LayoutParams(dp(width), -1, if (width == 0) 1f else 0f))
    }
    private val status = label(0, Color.WHITE)
    private val toggle = label(51, 0xff9cdbff.toInt())
    private val reject = label(49, 0xffffc371.toInt())
    private val end = label(49, 0xffff908e.toInt())
    private var asking = false
    private var paused = false
    private var arm = 0L
    private var attached = false

    init {
        var sx = 0
        var sy = 0
        var x = 0f
        var y = 0f
        status.contentDescription = "拖动悬浮条"
        status.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = params.x; sy = params.y; x = event.rawX; y = event.rawY }
                MotionEvent.ACTION_MOVE -> if (attached && !InjectGuard.active()) {
                    val bounds = wm.currentWindowMetrics.bounds
                    params.x = (sx + event.rawX - x).roundToInt().coerceIn(0, maxOf(0, bounds.width() - box.width))
                    params.y = (sy + event.rawY - y).roundToInt().coerceIn(0, maxOf(0, bounds.height() - box.height - dp(48)))
                    runCatching { wm.updateViewLayout(box, params) }
                }
            }
            true
        }
        // Guard the entire contact, including a DOWN during a previous command or before a prompt opened.
        var admitted = false
        var atDown = -1L
        toggle.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                atDown = arm
                admitted = !InjectGuard.active() && SystemClock.uptimeMillis() >= arm &&
                    e.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) == 0
            }
            false
        }
        toggle.setOnClickListener {
            if (!asking && !paused) action.accept("pause")
            else if (admitted && atDown == arm && !InjectGuard.active() && SystemClock.uptimeMillis() >= arm)
                action.accept(if (asking) "allow" else "resume")
            admitted = false
        }
        reject.text = "拒绝"
        reject.setOnClickListener { action.accept("deny") }
        end.text = "结束"
        end.setOnClickListener { action.accept("stop") }
        render("正在启动", false, null)
    }
    // Resolve the actual accessibility window, not a package-wide or title-based exemption.
    @Suppress("DEPRECATION")
    fun windowId(): Int {
        if (!attached || !box.isAttachedToWindow) return -1
        return runCatching {
            val info = box.createAccessibilityNodeInfo() ?: return -1
            try { info.windowId } finally { if (android.os.Build.VERSION.SDK_INT < 33) info.recycle() }
        }.getOrDefault(-1)
    }

    fun show() {
        wm.addView(box, params)
        attached = true
    }
    fun render(message: String, hold: Boolean, question: String?) {
        if (paused != hold || asking != (question != null)) arm = SystemClock.uptimeMillis() + 450
        paused = hold
        asking = question != null
        val line = question ?: message
        if (status.text.toString() != line) status.text = line
        val choice = if (asking) "同意" else if (hold) "继续" else "暂停"
        if (toggle.text.toString() != choice) toggle.text = choice
        reject.visibility = if (asking) View.VISIBLE else View.GONE
    }
    fun hide() {
        if (attached) runCatching { wm.removeViewImmediate(box) }
        attached = false
    }
}
