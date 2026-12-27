package com.ai.codex.nativechat.skydive;

/**
 * Tracks the page awaiting a fresh outbound frame, even if the last page never finished sending.
 * Main-thread writer. Input and RTC threads only read the confirmed epoch.
 */
public final class FrameReceipt {
    private long target = -1;
    private long baseline;
    private volatile long ready = -1;

    public long ready() { return ready; }
    public long target() { return target; }

    public boolean track(long epoch, long frames) {
        if (target == epoch) return false;
        ready = -1;
        target = epoch;
        baseline = frames;
        return true;
    }

    public boolean matches(long visible, long observed, long captured, long frames, long bytes) {
        return visible > 0 && target == visible && observed == visible && captured == visible &&
                frames > baseline && bytes > 0;
    }

    /** Publish only after the service also verifies the encoded dimensions. */
    public void confirm(long visible) {
        if (visible > 0 && target == visible) ready = visible;
    }
}
