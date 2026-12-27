package com.ai.codex.nativechat;

import com.ai.codex.scheduling.DeadlineAlarm;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Isolated real-time timer test. Counts Java callbacks, not SoC wakeups or mAh. */
public final class IdleProbe {
    private final AtomicInteger checks = new AtomicInteger();
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1) {
        @Override protected void beforeExecute(Thread thread, Runnable task) {
            checks.incrementAndGet();
        }
    };
    private static long now() { return System.nanoTime() / 1_000_000L; }
    private final ChatSession session = new ChatSession("/test", "/test", p -> p,
            m -> { throw new AssertionError("unexpected RPC"); }, IdleProbe::now);
    private final ChatWorkspace sessions = session.workspace;
    private volatile boolean finished, closing, published;

    private void publish() { published = true; }
    private void finish(String reason) { finished = true; }

    private void arm() {
        // BEGIN_TIMER
        var alarm = new DeadlineAlarm(worker, IdleProbe::now, () -> {
            if (sessions.checkTimeouts() || sessions.checkProgress()) publish();
        });
        alarm.arm(sessions.nextDeadline(true));
        // END_TIMER
    }

    public static void main(String[] args) throws Exception {
        var test = new IdleProbe();
        try {
            test.session.readyForInput();
            long start = now();
            test.arm();
            TimeUnit.MILLISECONDS.sleep(Long.parseLong(args[0]));
            System.out.println(args[1] + "," + (now() - start) + "," + test.checks.get() + ","
                    + test.worker.getQueue().size());
            if (test.finished || test.published) throw new AssertionError("idle state changed");
        } finally { test.worker.shutdownNow(); }
    }
}
