package com.ai.codex.nativechat.usage;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class UsageImportTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void bulkWritesPreserveTheOrderOfRowsAndCompletionMarkers() {
        var totals = new ArrayList<Integer>();
        var markers = new ArrayList<Integer>();
        var sizes = new ArrayList<Integer>();
        var batch = new UsageImport(new HashMap<>(), (rows, files) -> {
            sizes.add(rows.size() + files.size());
            for (var row : rows) totals.add(Integer.parseInt(row.turn()));
            for (var file : files) markers.add(totals.size());
        });
        for (int i = 0; i < 71; i++)
            batch.accept(new TokenUsage.Result("thread", Integer.toString(i), 100, 2, null,
                    TokenUsage.Context.EMPTY, Map.of()));
        batch.scanned("thread", 2000, 31);
        assertTrue(batch.finish());
        assertEquals(List.of(32, 32, 8), sizes);
        assertEquals(List.of(71), markers);
        assertTrue(batch.current("thread", 2000, 31));
        assertFalse(batch.current("thread", 2020, 31));
        for (int i = 0; i < totals.size(); ++i) assertEquals(i, totals.get(i).intValue());
    }

    @Test public void aWriteFailurePreventsLaterFilesFromBeingMarkedComplete() {
        var commits = new AtomicInteger();
        var batch = new UsageImport(new HashMap<>(), (rows, files) -> {
            commits.incrementAndGet();
            throw new IllegalStateException("disk full");
        });
        assertThrows(IllegalStateException.class, () -> {
            for (int i = 0; i < 80; i++) batch.scanned("thread" + i, 42, 1);
        });
        batch.scanned("after-failure", 42, 2);
        assertFalse(batch.finish());
        assertEquals(1, commits.get());
    }

    @Test public void envelopeDetectionHonorsWindowOffsetsAndRejectsNestedToolOutput() {
        String prefix = "ignored";
        for (String text : List.of("{\"type\":\"task_started\"}",
                "{\"type\" : \"event_msg\",\"payload\":{\"type\" : \"task_started\"}}",
                "{\"timestamp\":\"2026\",\"type\":\"event_msg\",\"payload\":{\"type\":\"task_started\"}}")) {
            var bytes = (prefix + text).getBytes(StandardCharsets.UTF_8);
            assertEquals("task_started", RolloutEvent.type(bytes, prefix.length(), bytes.length - prefix.length()));
            for (int n = 0; n <= bytes.length; n++) RolloutEvent.type(bytes, 0, n);
        }
        var other = "{\"type\":\"response_item\",\"payload\":{\"type\":\"task_complete\"}}".getBytes(StandardCharsets.UTF_8);
        assertNull(RolloutEvent.type(other, 0, other.length));
    }

    @Test public void shortBlocksLargeOutputAndTruncatedFinalRecordCannotMarkPartialLogComplete() throws IOException {
        var root = temporary.newFolder("sessions");
        var file = root.toPath().resolve("rollout-test-00000000-1111-2222-3333-000000000000.jsonl");
        String prefix = "{\"type\":\"response_item\",\"data\":\"";
        String output = prefix + "x".repeat(131058 - prefix.length()) + "\"}\n";
        String start = "{\"type\":\"event_msg\",\"payload\":{\"type\":\"task_started\",\"turn_id\":\"t\",\"started_at\":100}}\n";
        String end = "{\"type\":\"event_msg\",\"payload\":{\"type\":\"task_complete\",\"turn_id\":\"t\",\"completed_at\":103}}\n";
        Files.writeString(file, output + start + end + "{\"type\":");
        var results = new ArrayList<TokenUsage.Result>();
        var index = new HashMap<String,UsageImport.Stamp>();
        var batch = new UsageImport(index, (rows, files) -> results.addAll(rows));
        assertFalse(UsageHistory.scan(temporary.getRoot(), batch));
        assertTrue(batch.finish());
        assertTrue(index.isEmpty());
        assertEquals(1, results.size());
        assertEquals(3000, results.get(0).duration());
        Files.writeString(file, output + start + end);
        assertTrue(UsageHistory.scan(temporary.getRoot(), batch));
        assertTrue(batch.finish());
        assertEquals(1, index.size());
    }

    @Test public void numberAndDurationFormattingRemainCompatible() {
        for (long n : new long[]{Long.MIN_VALUE, -1000000, -1, 0, 1, 999, 1000, 100000, 120304005, Long.MAX_VALUE})
            assertEquals(String.format(Locale.US, "%,d", n), TokenUsage.number(n));
        for (int ms = 1000; ms < 60000; ms += 25)
            assertEquals(String.format(Locale.US, "%.1f 秒", ms / 1000.0), TokenUsage.durationText(ms));
        assertEquals("59 分 59 秒", TokenUsage.durationText(3_599_999));
        assertEquals("1 小时 0 分 0 秒", TokenUsage.durationText(3_600_000));
    }
}
