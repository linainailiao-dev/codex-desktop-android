package com.ai.codex.nativechat.usage;

import java.io.File;

/** Force a real parse every time. No SQLite database, user files or scan markers. */
public final class UsageProbe implements UsageHistory.Index {
    private long digest;
    private int events;
    private boolean completed;

    @Override public boolean current(String id, long size, long modified) { return false; }
    @Override public void scanned(String id, long size, long modified) { completed = true; }
    @Override public void accept(TokenUsage.Result row) {
        events++;
        if (row.spent() == null || row.spent().tokens() != 100) throw new AssertionError("token count");
        digest = digest * 31 + row.duration() + row.time() + row.models().hashCode() + row.turn().hashCode();
    }

    public static long scan(File home) {
        var index = new UsageProbe();
        if (!UsageHistory.scan(home, index) || !index.completed || index.events != 64)
            throw new AssertionError("Incomplete usage scan: " + index.events);
        return index.digest;
    }
}
