package com.ai.codex.phone.a11y

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.ai.codex.phone.SafetyRules
import com.ai.codex.phone.SensitiveWords

/** Local privacy checks only. Video is independent of the number of labelled controls. */
internal object SkydiveGuard {
    // Android's focused task and the editor actually hosting input can have different
    // package names in the MIUI launcher. Keep both identities in the local receipt.
    data class Page(val pkg: String, val id: Int, val sensitive: Boolean,
                    val task: String = pkg, val editor: String = "")
    enum class Hold(val label: String) {
        OWN("请切到目标应用"), SYSTEM("系统保护页已暂停"), DENIED("当前应用在禁止名单"),
        PASSWORD("密码或验证码页已暂停"), MULTIPLE("请全屏打开一个应用"),
        OVERLAY("请收起系统面板或浮窗"), NO_WINDOW("等待前台窗口"),
        READING("窗口未就绪，正在重读"), COMPLEX("页面检查超时，正在重试"),
        EXPIRED("窗口检查超时，正在重读"), IDENTITY("前台与窗口不一致"), EDITOR("等待搜索框就绪"),
        TRANSITION("正在切换窗口"), ROOT("Root 窗口读取失败"), ACCESS("无障碍窗口读取失败")
    }
    data class Result(val page: Page?, val hold: Hold? = null)
    fun held(reason: Hold) = Result(null, reason)

    private val authorizationApps = setOf(
        "me.weishu.kernelsu", "com.topjohnwu.magisk", "me.bmax.apatch",
        "moe.shizuku.privileged.api", "com.sukisu.ultra"
    )

    fun restriction(pkg: String, denied: List<String>): Hold? = when {
        pkg.isBlank() -> Hold.READING
        pkg == SafetyRules.OWN_PACKAGE -> Hold.OWN
        pkg in denied -> Hold.DENIED
        pkg in authorizationApps || SafetyRules.isSystemPackage(pkg) ||
            pkg in ProtectedPages.packages || pkg in ProtectedPages.settingsPackages -> Hold.SYSTEM
        else -> null
    }

    private const val HOME = "com.miui.home"
    private val searchProviders = setOf("com.android.quicksearchbox", "com.miui.quicksearchbox",
        "com.miui.search", "com.miui.misearch", "com.xiaomi.search", "com.xiaomi.misearch",
        "com.miui.personalassistant", "com.mi.android.globalminusscreen", "com.google.android.googlequicksearchbox")

    /** Only a preinstalled launcher and its preinstalled search host may share this receipt.
     * Both packages must pass the deny list independently. A label alone is never evidence. */
    fun launcherPair(context: Context, a: String, b: String): Boolean {
        if (!((a == HOME && b in searchProviders) || (b == HOME && a in searchProviders))) return false
        fun systemApp(name: String): Boolean = runCatching {
            val info = context.packageManager.getApplicationInfo(name, 0)
            info.enabled && (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
        }.getOrDefault(false)
        return systemApp(a) && systemApp(b)
    }

    // Android's edge gesture areas can have a screen-sized bounding rectangle even though
    // their region only contains two thin strips. Measure the actual visible area.
    private fun area(region: Region): Long {
        val parts = RegionIterator(region)
        val rect = Rect()
        var sum = 0L
        while (parts.next(rect)) sum += rect.width().toLong() * rect.height()
        return sum
    }

    @Suppress("DEPRECATION")
    fun inspect(context: Context, windows: List<AccessibilityWindowInfo>, width: Int, height: Int, denied: List<String>,
                barId: Int, activeRoot: () -> AccessibilityNodeInfo?,
                text: String? = null, enter: Boolean = false, taskPackage: String? = null,
                allowAction: (Page) -> Boolean = { false }): Result {
        val end = SystemClock.elapsedRealtime() + 650
        var visited = 0
        var sensitive = false
        fun visit(n: AccessibilityNodeInfo, depth: Int): Hold? {
            if (++visited > 2400 || depth > 80 || SystemClock.elapsedRealtime() > end) return Hold.COMPLEX
            if (n.isVisibleToUser || n.isFocused) {
                if (n.isPassword) return Hold.PASSWORD
                if (n.isEditable && SensitiveWords.secretHit(
                        n.hintText?.toString() ?: n.text?.takeIf { n.isShowingHintText }?.toString(),
                        n.contentDescription?.toString(), n.viewIdResourceName) != null) return Hold.PASSWORD
                if (!sensitive && (n.isClickable || n.isLongClickable || n.isEditable)) {
                    sensitive = SafetyRules.sensitiveWord(n.contentDescription?.toString() ?: n.text?.toString(),
                        n.viewIdResourceName) != null
                }
            }
            if (n.childCount > 2400) return Hold.COMPLEX
            for (i in 0 until n.childCount) {
                if (SystemClock.elapsedRealtime() > end) return Hold.COMPLEX
                val child = n.getChild(i) ?: continue
                try { visit(child, depth + 1)?.let { return it } }
                finally { if (Build.VERSION.SDK_INT < 33) child.recycle() }
            }
            return null
        }

        val apps = ArrayList<AccessibilityWindowInfo>()
        val roots = ArrayList<AccessibilityNodeInfo>()
        fun keep(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? = node?.also { roots.add(it) }
        val active by lazy { keep(activeRoot()) }
        try {
            val display = Rect(0, 0, width, height)
            val fullArea = width.toLong() * height
            for (window in windows.sortedByDescending { it.layer }) {
                if (barId >= 0 && window.id == barId && !window.isFocused) continue
                val region = Region()
                window.getRegionInScreen(region)
                if (!region.op(display, Region.Op.INTERSECT)) continue
                when (window.type) {
                    AccessibilityWindowInfo.TYPE_APPLICATION -> apps += window
                    AccessibilityWindowInfo.TYPE_SYSTEM -> {
                        if (window.isFocused || window.isActive || area(region) > fullArea / 8) return held(Hold.OVERLAY)
                    }
                    AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> {
                        if (keep(window.root)?.packageName?.toString() != SafetyRules.OWN_PACKAGE) return held(Hold.OVERLAY)
                    }
                    AccessibilityWindowInfo.TYPE_INPUT_METHOD -> Unit
                    else -> return held(Hold.OVERLAY)
                }
            }
            if (apps.isEmpty()) return held(Hold.NO_WINDOW)
            val front = apps.firstOrNull { it.isFocused } ?: apps.firstOrNull { it.isActive }
                ?: apps.firstOrNull { it.id == active?.windowId } ?: return held(Hold.NO_WINDOW)
            fun resolve(window: AccessibilityWindowInfo): AccessibilityNodeInfo? =
                keep(window.root) ?: active?.takeIf { it.windowId == window.id }

            val root = resolve(front) ?: return held(Hold.READING)
            val pkg = root.packageName?.toString() ?: return held(Hold.READING)
            val task = taskPackage ?: pkg
            restriction(task, denied)?.let { return held(it) }
            restriction(pkg, denied)?.let { return held(it) }
            val owners = linkedSetOf(task, pkg)
            val appRoots = ArrayList<AccessibilityNodeInfo>()
            for (window in apps) {
                val node = if (window === front) root else resolve(window) ?: return held(Hold.READING)
                val owner = node.packageName?.toString() ?: return held(Hold.READING)
                restriction(owner, denied)?.let { return held(it) }
                owners.add(owner)
                appRoots.add(node)
                visit(node, 0)?.let { return held(it) }
            }
            val writing = text != null || enter
            val launcher = HOME in owners || owners.any { it in searchProviders }
            val focus = if (writing || launcher) {
                // Search can be a child window of the launcher. Select the real focused
                // editor, not a trending-query label or the input method's own window.
                (listOf(root) + appRoots.filter { it !== root }).firstNotNullOfOrNull { node ->
                    keep(node.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))?.takeIf {
                        it.isEditable && it.isFocused && it.isEnabled && it.isVisibleToUser &&
                            apps.any { w -> w.id == it.windowId }
                    }
                }
            } else null
            val fieldPkg = focus?.packageName?.toString().orEmpty()
            if (focus != null) {
                restriction(fieldPkg, denied)?.let { return held(it) }
                if (focus.isPassword || SensitiveWords.secretHit(focus.hintText?.toString(),
                        focus.contentDescription?.toString(), focus.viewIdResourceName) != null) return held(Hold.PASSWORD)
                owners.add(fieldPkg)
            }
            if (owners.size > 1) {
                if (owners.size != 2 || !launcherPair(context, owners.first(), owners.last()))
                    return held(if (task != pkg) Hold.IDENTITY else Hold.MULTIPLE)
                if (focus == null || !front.isFocused && !front.isActive) return held(Hold.EDITOR)
            }
            val page = Page(pkg, focus?.windowId ?: front.id, sensitive, task, if (launcher) fieldPkg else "")
            if (writing) {
                val field = focus ?: return held(Hold.EDITOR)
                if (!field.refresh() || !field.isEditable || !field.isFocused || !field.isEnabled ||
                    !field.isVisibleToUser || field.packageName?.toString() != fieldPkg ||
                    field.windowId != page.id) return held(Hold.EDITOR)
                if (field.isPassword || SensitiveWords.secretHit(field.hintText?.toString(),
                        field.contentDescription?.toString(), field.viewIdResourceName) != null) return held(Hold.PASSWORD)
                if (!allowAction(page)) return held(Hold.TRANSITION)
                val ok = if (enter) field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                else field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                })
                if (!ok) return held(Hold.READING)
            }
            return Result(page)
        } finally {
            if (Build.VERSION.SDK_INT < 33) {
                roots.forEach { it.recycle() }
                windows.forEach { it.recycle() }
            }
        }
    }
}
