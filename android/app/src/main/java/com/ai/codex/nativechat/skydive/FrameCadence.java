package com.ai.codex.nativechat.skydive;

/**
 * The texture thread owns frame times. The input worker can request a brief high-rate interval.
 * This object holds only timing and authorization identifiers, never a video buffer.
 */
final class FrameCadence {
    static final int CAPTURE_FPS = 30;
    static final long ACTIVE_MS = 900;
    private volatile long activeUntil;
    private long epoch = -1, last;
    private long pending = -1;

    void interaction(long now) { activeUntil = now + ACTIVE_MS; }

    /**
     * Zero admits the frame. A positive result is the delay before checking for a missing
     * final update. A frame from a newly authorized page never waits behind the previous page.
     */
    long delay(long window, long now) {
        if (window < 1) throw new IllegalArgumentException("unauthorized frame");
        long period = now < activeUntil ? 1000 / CAPTURE_FPS : 1000 / 15;
        long wait = last + period - now;
        if (epoch == window && wait > 1) {
            pending = window;
            return wait;
        }
        last = now;
        epoch = window;
        pending = -1;
        return 0;
    }

    boolean takePending(long window) {
        long ticket = pending;
        pending = -1;
        return ticket > 0 && ticket == window;
    }

    // Only while waiting for the first transmitted frame after a transition.
    static int receiptDelay(int attempt) {
        return switch (attempt) {
            case 0 -> 48;
            case 1 -> 112;
            case 2 -> 240;
            case 3 -> 440;
            default -> -1;
        };
    }
}
