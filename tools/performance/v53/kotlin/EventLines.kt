package com.ai.codex.nativechat.transport

import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader

/** Benchmark variant of the same bounded UTF-8 server-sent event reader. */
class EventLines(input: InputStream, private val limit: Int) {
    class TooLong : IOException()
    private val reader: Reader = InputStreamReader(input, Charsets.UTF_8)
    private val block = CharArray(16384)
    private var offset = 0
    private var end = 0

    @Throws(IOException::class)
    fun next(): String? {
        var partial: StringBuilder? = null
        var length = 0
        while (true) {
            if (offset == end) {
                val n = reader.read(block)
                if (n == -1) return if (length == 0) null else partial.toString()
                offset = 0
                end = n
            }
            val start = offset
            while (offset < end && block[offset] != '\n' && block[offset] != '\r') ++offset
            val count = offset - start
            if (count > limit - length) throw TooLong()
            length += count
            while (offset < end && block[offset] == '\r') ++offset
            val done = offset < end && block[offset] == '\n'
            if (done) {
                ++offset
                if (partial == null) return if (count == 0) "" else String(block, start, count)
            }
            if (count > 0) {
                if (partial == null) partial = StringBuilder(count)
                partial.append(block, start, count)
            }
            if (done) return partial.toString()
        }
    }
}
