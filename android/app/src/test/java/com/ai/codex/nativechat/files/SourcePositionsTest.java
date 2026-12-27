package com.ai.codex.nativechat.files;

import static org.junit.Assert.*;

import com.ai.codex.nativechat.files.ChatFiles.Spot;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.Test;

public class SourcePositionsTest {
    private static Spot spot(int first, int last) { return new Spot(first, last, "", 0); }
    private static Spot fragment(String literal) { return new Spot(0, 0, literal, 0, true); }

    @Test public void plainLinesClampAndRetainRequestOrderIncludingTrailingEmptyLine() throws Exception {
        var r = SourcePositions.resolve("a\nb\n", List.of(spot(3, 7), spot(1, 1), spot(3, 3), spot(4, 5)));
        assertEquals(List.of(spot(3, 3), spot(1, 1)), r.spots());
        assertTrue(r.missing());
        assertFalse(r.moved());
        assertEquals(List.of(spot(1, 1)), SourcePositions.resolve("", List.of(spot(1, 1))).spots());
    }

    @Test public void anchorsAreExactStrippedLinesAndTiesDoNotPickAnArbitraryHit() throws Exception {
        String source = "x\n\u3000目标🙂 \t\nx\n 目标🙂\n目标🙂!\n";
        var result = SourcePositions.resolve(source, List.of(
                new Spot(3, 3, "目标🙂", 0), new Spot(4, 5, "目标🙂", 0),
                new Spot(0, 1, "目标🙂", 0), new Spot(6, 8, "目标🙂", 1)));
        assertEquals(List.of(spot(4, 5), spot(3, 5)), result.spots());
        assertTrue(result.moved());
        assertTrue(result.missing());
    }

    @Test public void zeroStartRequiresExactlyOneOccurrenceEvenWhenOffsetExcludesAHigherHit() throws Exception {
        var result = SourcePositions.resolve("common\nother\ncommon\nunique", List.of(
                new Spot(0, 1, "common", 1), new Spot(0, 1, "unique", 1), new Spot(3, 4, "missing", 0)));
        assertEquals(List.of(spot(3, 4)), result.spots());
        assertTrue(result.missing());
        assertFalse(result.moved());
    }

    @Test public void fragmentSearchCountsOverlapsAndMapsLineStartsBodiesAndSeparators() throws Exception {
        String source = "aaaa\n前🙂开头\n最后\n";
        var result = SourcePositions.resolve(source, List.of(
                fragment("aaa"), fragment("🙂开"), fragment("最后"), fragment("\n前"), fragment("未出现")));
        assertEquals(List.of(spot(2, 2), spot(3, 3), spot(1, 1)), result.spots());
        assertFalse(result.missing());
        assertFalse(result.moved());
    }

    @Test public void sparseCheckpointsAndMixedAnchorsAgreeAtBlockEdgesAndEndOfFile() throws Exception {
        var source = new StringBuilder();
        for (int i = 1; i <= 7200; i++) source.append("row-").append(i).append("中文🙂").append('\n');
        source.append("last");
        var targets = new ArrayList<Spot>();
        var expected = new ArrayList<Spot>();
        for (int i : new int[] {1, 2, 63, 64, 65, 66, 127, 128, 129, 130, 4096, 7199, 7200}) {
            targets.add(fragment("row-" + i + "中文"));
            expected.add(spot(i, i));
        }
        targets.add(fragment("last"));
        expected.add(spot(7201, 7201));
        assertEquals(expected, SourcePositions.resolve(source.toString(), targets).spots());
        targets.add(new Spot(1, 1, "row-1中文🙂", 0));
        assertEquals(expected, SourcePositions.resolve(source.toString(), targets).spots());
    }

    @Test public void manyLiteralsMatchIndependentExactSearchEvenWithCollisionsAndSharedPrefixes() throws Exception {
        var random = new Random(4802);
        for (int pass = 0; pass < 45; pass++) {
            var source = new StringBuilder();
            for (int i = 0; i < 960; i++) source.append(i).append("行🙂 value ").append(random.nextInt(90)).append('\n');
            source.append("aaaa");
            String text = source.toString();
            var targets = new ArrayList<Spot>();
            for (int i = 0; i < 96; i++) {
                int from = random.nextInt(text.length() - 70);
                String literal = text.substring(from, from + 3 + random.nextInt(64));
                targets.add(fragment(i % 7 == 0 ? literal + "不存在" : literal));
            }
            targets.add(fragment("aaa"));
            targets.add(fragment("aaaa"));
            targets.add(fragment(text.substring(0, 24)));
            targets.add(targets.get(3));
            var search = new FragmentSearch(text, targets);
            for (var item : targets) {
                String s = item.anchor();
                int first = text.indexOf(s);
                if (first < 0 || text.indexOf(s, first + 1) >= 0) assertTrue(search.uniqueIndex(s) < 0);
                else assertEquals(first, search.uniqueIndex(s));
            }
        }
    }

    @Test public void nearestRepeatedLineMatchesNaiveSelectionIncludingInvalidOffsets() throws Exception {
        var random = new Random(8246);
        for (int pass = 0; pass < 150; pass++) {
            StringBuilder s = new StringBuilder();
            var hits = new ArrayList<Integer>();
            for (int i = 1; i <= 90; i++) {
                if (random.nextInt(5) == 0) { hits.add(i); s.append("  token "); }
                s.append('\n');
            }
            int expected = random.nextInt(110), offset = random.nextInt(10);
            int best = -1, distance = Integer.MAX_VALUE;
            boolean tie = false;
            for (int line : hits) {
                int start = line - offset;
                if (start < 1) continue;
                int diff = Math.abs(expected - start);
                if (diff == distance) tie = true;
                if (diff < distance) { distance = diff; best = start; tie = false; }
            }
            if (tie || expected == 0 && hits.size() != 1) best = -1;
            var r = SourcePositions.resolve(s.toString(), List.of(new Spot(expected, expected, "token", offset)));
            assertEquals(best < 1, r.missing());
            assertEquals(best < 1 ? List.of() : List.of(spot(best, best)), r.spots());
        }
    }

    @Test public void respectsBoundsAndCancellationDoesNotClearTheInterruptFlag() throws Exception {
        SourcePositions.resolve("a".repeat(120000), List.of());
        SourcePositions.resolve("\n".repeat(119999), List.of());
        assertThrows(IOException.class, () -> SourcePositions.resolve("a".repeat(120001), List.of()));
        assertThrows(IOException.class, () -> SourcePositions.resolve("\n".repeat(120000), List.of()));
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedIOException.class, () -> SourcePositions.resolve("file", List.of()));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test public void rangeIsInclusiveInFileCoordinatesAndZeroBasedInTheRenderer() {
        assertFalse(LineRange.EMPTY.contains(0));
        var single = new LineRange(1, 1);
        assertTrue(single.contains(0));
        assertFalse(single.contains(1));
        var large = new LineRange(37, 120000);
        assertFalse(large.contains(35));
        assertTrue(large.contains(36));
        assertTrue(large.contains(119999));
        assertFalse(large.contains(120000));
    }
}
