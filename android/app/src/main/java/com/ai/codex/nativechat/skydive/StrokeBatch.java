package com.ai.codex.nativechat.skydive;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** Packet boundaries and pen boundaries are independent. Owned by the command receiver. */
final class StrokeBatch {
    record Step(String id, String kind, JSONObject command, long capture, long queued, long batch) { }

    // One short gap for neighboring packets, with a fixed upper bound even under continuous input.
    static final long GAP_MS = 12;
    static final long LIMIT_MS = 32;
    static final int MAX_STEPS = 384;
    private long opened = -1;
    private boolean dragging;

    private static boolean finished(JSONObject command) {
        return command.has("path") || command.has("points") || command.has("to") || command.has("end");
    }

    void append(Step step) {
        String kind = step.kind();
        if (kind.equals("drag")) dragging = !finished(step.command());
        else if (kind.equals("move") && dragging) dragging = !finished(step.command());
        else dragging = false;
        if (!dragging) opened = -1;
        else if (opened < 0) opened = step.queued();
    }

    long remaining(long now) {
        return opened < 0 ? 0 : Math.max(0, Math.min(GAP_MS, LIMIT_MS - (now - opened)));
    }

    // A timer can publish a partial path while the pen remains down for the next packet.
    void published() { opened = -1; }
    void reset() { opened = -1; dragging = false; }

    private static boolean follows(Step previous, Step next) {
        if (!(previous.kind().equals("drag") || previous.kind().equals("move")) || finished(previous.command()))
            return false;
        var command = next.command();
        return (next.kind().equals("drag") || next.kind().equals("move"))
                && !command.has("from") && !command.has("start") && !command.has("path") && !command.has("points");
    }

    /** Merge only while the worker is busy with an earlier operation. Taking a batch seals it. */
    static final class Waiting {
        private final long generation, window;
        private ArrayList<Step> steps;

        Waiting(List<Step> first, long generation, long window) {
            this.generation = generation;
            this.window = window;
            steps = new ArrayList<>(first);
        }

        synchronized boolean append(List<Step> more, long generation, long window) {
            if (steps == null || more.isEmpty() || this.generation != generation || this.window != window ||
                    steps.size() + more.size() > MAX_STEPS || !follows(steps.get(steps.size() - 1), more.get(0)))
                return false;
            steps.addAll(more);
            return true;
        }

        synchronized List<Step> take() {
            if (steps == null) throw new IllegalStateException("batch already taken");
            var claimed = steps;
            steps = null;
            return claimed;
        }
    }

    /** Exclusive end of the current stroke. Never concatenate two self-contained paths. */
    static int end(List<Step> items, int start) {
        int end = start + 1;
        while (end < items.size() && follows(items.get(end - 1), items.get(end))) end++;
        return end;
    }

    static boolean keepDown(List<Step> items, int end) {
        return end == items.size() && !finished(items.get(end - 1).command());
    }
}
