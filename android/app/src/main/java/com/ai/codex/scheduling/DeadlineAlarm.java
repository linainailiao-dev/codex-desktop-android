package com.ai.codex.scheduling;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * A single one-shot alarm, owned by the same serial executor that consumes it.
 * Earlier deadlines preempt later ones. A stream postponing a deadline does not
 * cancel and allocate a new task for each token; the earlier wake rechecks it.
 */
public final class DeadlineAlarm {
    private final ScheduledExecutorService executor;
    private final LongSupplier now;
    private final Runnable check;
    private ScheduledFuture<?> task;
    private long due = Long.MAX_VALUE;

    public DeadlineAlarm(ScheduledExecutorService executor, LongSupplier now, Runnable check) {
        this.executor = executor;
        this.now = now;
        this.check = check;
    }

    public void arm(long next) {
        if (next == Long.MAX_VALUE) {
            cancel();
            return;
        }
        if (next >= due) return;
        cancel();
        due = next;
        task = executor.schedule(this::fire, Math.max(0L, next - now.getAsLong()), TimeUnit.MILLISECONDS);
    }

    private void fire() {
        task = null;
        due = Long.MAX_VALUE;
        check.run();
    }

    public void cancel() {
        if (task != null) task.cancel(false);
        task = null;
        due = Long.MAX_VALUE;
    }
}
