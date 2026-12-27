package com.ai.codex.nativechat.skydive;

import java.nio.ByteBuffer;

/** Inspect a fixed grid inside the picture, excluding system bars. Retains no frame data. */
final class FrameLuma {
    // Eight source samples per grid interval are sufficient for the GPU preview.
    static final int WIDTH = 24 * 8, HEIGHT = 40 * 8;
    private FrameLuma() {}

    static boolean dark(ByteBuffer y, int stride, int width, int height) {
        if (width < 1 || height < 1 || stride < width || (long) stride * (height - 1) + width > y.remaining())
            throw new IllegalArgumentException("Invalid Y plane");
        int offset = y.position();
        for (int row = 7; row < 37; row++) {
            int base = offset + row * height / 40 * stride;
            for (int col = 1; col < 24; col++)
                if ((y.get(base + col * width / 24) & 255) > 20) return false;
        }
        return true;
    }
}
