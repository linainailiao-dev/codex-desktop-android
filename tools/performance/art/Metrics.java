package com.ai.codex.nativechat;

import android.os.Debug;

final class Metrics {
    static long cpu() { return Debug.threadCpuTimeNanos(); }
    // ART exposes process-wide allocation, including measurement overhead.
    static long allocated() { return Long.parseLong(Debug.getRuntimeStat("art.gc.bytes-allocated")); }
}
