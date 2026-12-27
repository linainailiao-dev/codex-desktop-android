package com.ai.codex.nativechat.files;

import com.ai.codex.nativechat.files.ChatFiles.Spot;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.CharBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;

/** Resolves edit locations against the LF-normalized text before allocating an editor document. */
final class SourcePositions {
    private static final int LIMIT = 120_000;
    record Result(List<Spot> spots, boolean moved, boolean missing) { }

    private final String text;
    // Line anchors need direct lookups. Literal fragments need at most one lookup per target.
    private static final int BLOCK_LINES = 64;
    private final int stride;
    private int[] starts;
    private int lines, entries;

    private SourcePositions(String text, int stride) throws IOException {
        this.text = text;
        this.stride = stride;
        if (stride > 0) starts = new int[Math.min(4096, Math.min(LIMIT, text.length()) / stride + 1)];
        int end;
        for (int start = 0; ; start = end + 1) {
            if ((lines & 1023) == 0) checkCancelled();
            end = text.indexOf('\n', start);
            if (lines == LIMIT || (end < 0 ? text.length() : end) - start > LIMIT)
                throw new IOException("文件行数或单行过长，请使用其他应用查看。");
            if (stride > 0 && lines == entries * stride) {
                if (entries == starts.length) starts = Arrays.copyOf(starts, Math.min(LIMIT, entries * 2));
                starts[entries++] = start;
            }
            lines++;
            if (end < 0) break;
        }
    }

    static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    static Result resolve(String text, List<Spot> targets) throws IOException {
        int stride = 0;
        for (var spot : targets) {
            if (spot.anchor().isEmpty()) continue;
            if (!spot.fragment()) { stride = 1; break; }
            stride = BLOCK_LINES;
        }
        return new SourcePositions(text, stride).locate(targets);
    }

    private int lineAt(int index) {
        int slot = Arrays.binarySearch(starts, 0, entries, index);
        if (slot < 0) slot = -slot - 2;
        int line = slot * stride + 1;
        if (stride == 1) return line;
        for (int start = starts[slot]; start < index; line++) {
            int end = text.indexOf('\n', start);
            if (end < 0 || end >= index) break;
            start = end + 1;
        }
        return line;
    }

    // Reuse a read-only lookup window. Only immutable anchor buffers are ever put into the map.
    private CharBuffer trimmed(CharBuffer window, int line) {
        int from = starts[line - 1], to = line == lines ? text.length() : starts[line] - 1;
        while (from < to && Character.isWhitespace(text.charAt(from))) from++;
        while (to > from && Character.isWhitespace(text.charAt(to - 1))) to--;
        window.limit(to);
        window.position(from);
        return window;
    }

    private Result locate(List<Spot> targets) throws IOException {
        if (targets.isEmpty()) return new Result(List.of(), false, false);
        var wanted = new HashMap<CharBuffer, Hits>();
        CharBuffer window = CharBuffer.wrap(text);
        for (var spot : targets) {
            if (spot.fragment() || spot.anchor().isEmpty()) continue;
            int expected = spot.first() + spot.offset();
            var key = CharBuffer.wrap(spot.anchor());
            if (spot.first() <= 0 || expected < 1 || expected > lines || !trimmed(window, expected).equals(key))
                wanted.computeIfAbsent(key, unused -> new Hits());
        }
        if (!wanted.isEmpty()) for (int line = 1; line <= lines; line++) {
            if ((line & 1023) == 0) checkCancelled();
            var hits = wanted.get(trimmed(window, line));
            if (hits != null) hits.add(line);
        }
        var fragments = new FragmentSearch(text, targets);
        var positions = new LinkedHashSet<Spot>();
        boolean moved = false, missing = false;
        for (var spot : targets) {
            checkCancelled();
            int first = spot.first();
            if (spot.fragment()) {
                // An unnumbered replacement must have precisely one occurrence, including overlaps.
                int index = fragments.uniqueIndex(spot.anchor());
                if (index < 0) continue;
                first = lineAt(index);
            } else if (!wanted.isEmpty() && !spot.anchor().isEmpty()) {
                var hits = wanted.get(CharBuffer.wrap(spot.anchor()));
                if (hits != null) {
                    int best = hits.nearest(first, spot.offset());
                    if (best < 1) { missing = true; continue; }
                    moved |= first > 0 && first != best;
                    first = best;
                }
            }
            if (first < 1 || first > lines) { missing = true; continue; }
            int last = Math.min(lines, first + spot.last() - spot.first());
            positions.add(new Spot(first, Math.max(first, last), "", 0));
        }
        return new Result(List.copyOf(positions), moved, missing);
    }

    /** Lines arrive in ascending order. Only the two neighbors can be closest. */
    private static final class Hits {
        private int[] rows = new int[4];
        private int size;
        void add(int line) {
            if (size == rows.length) rows = Arrays.copyOf(rows, size * 2);
            rows[size++] = line;
        }
        int nearest(int first, int offset) {
            if (size == 0) return -1;
            if (first == 0) return size == 1 ? rows[0] - offset : -1;
            int expected = first + offset;
            int slot = Arrays.binarySearch(rows, 0, size, expected);
            if (slot >= 0) return first;
            int right = -slot - 1;
            if (right == size) return rows[size - 1] - offset;
            if (right == 0 || rows[right - 1] <= offset) return rows[right] - offset;
            int before = expected - rows[right - 1], after = rows[right] - expected;
            if (before == after) return -1;
            return rows[before < after ? right - 1 : right] - offset;
        }
    }
}
