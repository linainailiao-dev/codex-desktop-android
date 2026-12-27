package com.ai.codex.nativechat;

import java.lang.management.ManagementFactory;

final class Metrics {
    private static final com.sun.management.ThreadMXBean MX =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final long THREAD = Thread.currentThread().getId();
    static {
        if (!MX.isThreadAllocatedMemorySupported() || !MX.isCurrentThreadCpuTimeSupported())
            throw new IllegalStateException("HotSpot thread metrics unavailable");
        MX.setThreadAllocatedMemoryEnabled(true);
        MX.setThreadCpuTimeEnabled(true);
    }
    static long cpu() { return MX.getCurrentThreadCpuTime(); }
    static long allocated() { return MX.getThreadAllocatedBytes(THREAD); }
}
