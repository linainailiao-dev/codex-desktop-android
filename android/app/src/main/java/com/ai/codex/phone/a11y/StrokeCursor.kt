package com.ai.codex.phone.a11y

import java.util.concurrent.atomic.AtomicLong

/** The action worker owns coordinates. Any thread may revoke their generation. */
internal class StrokeCursor {
    private val generation = AtomicLong()
    private var bound = -1L
    private var window = -1L
    private var until = 0L
    private var canRelease = false
    var point: SkydiveTouch.Point? = null
        private set

    fun invalidate() { generation.incrementAndGet() }

    fun bind(epoch: Long) {
        val revision = generation.get()
        if (epoch == window && revision == bound) return
        window = epoch
        bound = revision
        point = null
        until = 0L
        canRelease = false
    }

    fun drawing(epoch: Long, now: Long): Boolean =
        epoch > 0 && epoch == window && bound == generation.get() && now < until

    fun release(): Boolean {
        val completed = canRelease && bound == generation.get()
        canRelease = false
        until = 0L
        return completed
    }

    fun move(to: SkydiveTouch.Point) {
        point = to
        until = 0L
        canRelease = false
    }

    fun drag(to: SkydiveTouch.Point, now: Long, keep: Boolean, anchor: Boolean = false) {
        point = to
        canRelease = true
        // A pure anchor has not placed any finger on the device yet.
        until = when {
            !keep -> 0L
            anchor -> now + 12_000L
            else -> now + HOLD_MS
        }
    }

    companion object { const val HOLD_MS = 420L }
}
