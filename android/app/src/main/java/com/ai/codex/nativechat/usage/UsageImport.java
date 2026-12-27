package com.ai.codex.nativechat.usage;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Single scan, bounded transactions. Never hold a database transaction while reading a JSONL file. */
final class UsageImport implements UsageHistory.Index {
    record Stamp(long bytes, long modified) { }
    record Completed(String id, Stamp stamp) { }
    interface Writer { void commit(List<TokenUsage.Result> rows, List<Completed> files); }

    private static final int LIMIT = 32;
    private final Map<String, Stamp> indexed;
    private final Writer writer;
    private final ArrayList<TokenUsage.Result> rows = new ArrayList<>(LIMIT);
    private final ArrayList<Completed> files = new ArrayList<>();
    private boolean failed;

    UsageImport(Map<String, Stamp> indexed, Writer writer) {
        this.indexed = indexed;
        this.writer = writer;
    }

    @Override public boolean current(String id, long size, long modified) {
        Stamp previous = indexed.get(id);
        return failed || (previous != null && previous.bytes() == size && previous.modified() == modified);
    }

    @Override public void accept(TokenUsage.Result result) {
        if (failed) return;
        rows.add(result);
        if (rows.size() + files.size() >= LIMIT) flush();
    }

    @Override public void scanned(String id, long size, long modified) {
        if (failed) return;
        var stamp = new Stamp(size, modified);
        files.add(new Completed(id, stamp));
        indexed.put(id, stamp);
        if (rows.size() + files.size() >= LIMIT) flush();
    }

    boolean finish() {
        if (!failed && (!rows.isEmpty() || !files.isEmpty())) flush();
        return !failed;
    }

    private void flush() {
        try {
            // No later marker may commit if a preceding batch from the same file failed.
            writer.commit(rows, files);
        } catch (RuntimeException unavailable) {
            failed = true;
            throw unavailable;
        } finally {
            rows.clear();
            files.clear();
        }
    }
}
