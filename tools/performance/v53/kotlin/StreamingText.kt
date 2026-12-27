package com.ai.codex.nativechat.timeline

/** Benchmark variant only. Called by the same Java timeline and consumer code. */
class StreamingText(initial: String, limit: Int) {
    private val capacity = limit + 1
    private val stream = Any()
    private var data = CharArray(maxOf(64, initial.length))
    private var size = 0

    init { append(initial) }

    fun length() = size
    fun append(value: String) {
        val next = size + value.length
        if (next > data.size) data = data.copyOf(maxOf(next, minOf(capacity, data.size * 2)))
        value.toCharArray(data, size, 0, value.length)
        size = next
    }
    fun snapshot() = Snapshot(stream, data, size)
    override fun toString() = String(data, 0, size)

    companion object {
        @JvmStatic fun samePrefix(a: CharSequence, b: CharSequence, length: Int): Boolean {
            if (length < 0 || a.length < length || b.length < length) return false
            if (a === b || a is Snapshot && b is Snapshot && a.stream === b.stream) return true
            if (a is String && b is String) return a.regionMatches(0, b, 0, length)
            for (i in 0 until length) if (a[i] != b[i]) return false
            return true
        }
    }

    class Snapshot(val stream: Any, private val data: CharArray, override val length: Int) : CharSequence {
        override fun get(index: Int): Char {
            if (index !in 0 until length) throw IndexOutOfBoundsException()
            return data[index]
        }
        override fun subSequence(startIndex: Int, endIndex: Int): String {
            if (startIndex < 0 || startIndex > endIndex || endIndex > length) throw IndexOutOfBoundsException()
            return String(data, startIndex, endIndex - startIndex)
        }
        override fun toString() = String(data, 0, length)
        override fun equals(other: Any?): Boolean = this === other ||
            other is Snapshot && length == other.length && samePrefix(this, other, length)
        override fun hashCode(): Int {
            var result = 0
            for (i in 0 until length) result = 31 * result + data[i].code
            return result
        }
    }
}
