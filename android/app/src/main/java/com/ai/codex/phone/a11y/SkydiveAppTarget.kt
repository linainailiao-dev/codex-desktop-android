package com.ai.codex.phone.a11y

import com.ai.codex.phone.AppEntry

/** Only resolve a direct instruction at the beginning of a user-authored task.
 * No fuzzy search and no remote disclosure of the installed app list. */
internal object SkydiveAppTarget {
    private val open = Regex(
        """^\s*(?:(?:麻烦|请|帮我|先|给我|帮忙)\s*){0,4}(?:(?:打开|启动|进入|切换到|切到|运行)(?:一下)?|(?:open|launch)\s+)\s*""",
        RegexOption.IGNORE_CASE)
    private val nextStep = Regex("""^(?:然后|接着|并且|并|之后|再|新建|创建|搜索|查找|点击|进入|打开|画一|写一|添加|帮我|并在|看一下|找一下|帮|去|给我|在里面|在里边|[，。！、,;；:：\s])""")
    private val quotes = mapOf('「' to '」', '“' to '”', '"' to '"', '《' to '》', '『' to '』')
    private fun tail(task: String): String? {
        val match = open.find(task) ?: return null
        return task.substring(match.value.length).trimStart().takeIf { it.isNotEmpty() }
    }

    fun candidate(task: String) = tail(task) != null

    fun resolve(task: String, apps: List<AppEntry>): AppEntry? {
        val raw = tail(task) ?: return null
        val close = quotes[raw[0]]
        fun match(name: String): Boolean {
            if (name.isBlank()) return false
            if (close != null) return raw.substring(1).substringBefore(close, "").equals(name, true)
            return raw.startsWith(name, true) && (name.length == raw.length ||
                nextStep.containsMatchIn(raw.substring(name.length)))
        }
        val possible = apps.mapNotNull { app ->
            when {
                match(app.packageName) -> app to app.packageName.length
                match(app.label) -> app to app.label.length
                else -> null
            }
        }
        if (possible.isEmpty() && (match("笔记") || match("小米笔记") || match("便签"))) {
            return apps.singleOrNull { it.packageName == "com.miui.notes" }
        }
        val longest = possible.maxOfOrNull { it.second } ?: return null
        return possible.filter { it.second == longest }.map { it.first }.distinctBy { it.packageName }.singleOrNull()
    }
}
