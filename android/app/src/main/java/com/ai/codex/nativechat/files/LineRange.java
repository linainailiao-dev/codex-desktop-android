package com.ai.codex.nativechat.files;

/** One-based inclusive source range. The editor requests zero-based rows. */
record LineRange(int first, int last) {
    static final LineRange EMPTY = new LineRange(0, 0);

    boolean contains(int row) {
        return first > 0 && row >= first - 1 && row < last;
    }
}
