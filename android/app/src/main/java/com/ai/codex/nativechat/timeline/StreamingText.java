package com.ai.codex.nativechat.timeline;

import java.util.Arrays;

/**
 * Engine-thread writer. Only the suffix after size is writable. A published
 * prefix is immutable, including when another thread reads it during a resize.
 * Each item owns a fresh writer, and no snapshot links to an older snapshot.
 */
final class StreamingText {
    private final Object stream = new Object();
    private final int capacity;
    private char[] data;
    private int size;

    StreamingText(String initial, int limit) {
        capacity = limit + 1; // A truncated item may also carry its ellipsis.
        data = new char[Math.max(64, initial.length())];
        append(initial);
    }

    int length() { return size; }

    void append(String value) {
        int next = size + value.length();
        if (next > data.length) data = Arrays.copyOf(data, Math.max(next, Math.min(capacity, data.length * 2)));
        value.getChars(0, value.length(), data, size);
        size = next;
    }

    Snapshot snapshot() { return new Snapshot(stream, data, size); }

    @Override public String toString() { return new String(data, 0, size); }

    static boolean samePrefix(CharSequence a, CharSequence b, int length) {
        if (length < 0 || a.length() < length || b.length() < length) return false;
        if (a == b || a instanceof Snapshot x && b instanceof Snapshot y && x.stream == y.stream) return true;
        if (a instanceof String x && b instanceof String y) return x.regionMatches(0, y, 0, length);
        for (int i = 0; i < length; i++) if (a.charAt(i) != b.charAt(i)) return false;
        return true;
    }

    static final class Snapshot implements CharSequence {
        private final Object stream;
        private final char[] data;
        private final int size;

        private Snapshot(Object stream, char[] data, int size) {
            this.stream = stream;
            this.data = data;
            this.size = size;
        }

        @Override public int length() { return size; }

        @Override public char charAt(int index) {
            if (index < 0 || index >= size) throw new IndexOutOfBoundsException();
            return data[index];
        }

        @Override public String subSequence(int start, int end) {
            if (start < 0 || start > end || end > size) throw new IndexOutOfBoundsException();
            return new String(data, start, end - start);
        }

        @Override public String toString() { return new String(data, 0, size); }

        @Override public boolean equals(Object other) {
            return this == other || other instanceof Snapshot s && size == s.size && samePrefix(this, s, size);
        }

        @Override public int hashCode() {
            int result = 0;
            for (int i = 0; i < size; i++) result = 31 * result + data[i];
            return result;
        }
    }
}
