package com.ai.codex.nativechat.skydive;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import org.junit.Test;

public class FrameLumaTest {
    @Test public void respectsStrideAndOffsetWithoutReadingBarsOrAdvancingTheBuffer() {
        int width = FrameLuma.WIDTH, height = FrameLuma.HEIGHT, stride = width + 16;
        var plane = ByteBuffer.allocate(stride * height + 9);
        plane.position(9);
        for (int i = 0; i < height; i++) plane.put(9 + i * stride + width, (byte) 255);
        plane.put(9 + 32, (byte) 255);
        assertTrue(FrameLuma.dark(plane, stride, width, height));
        int center = 9 + stride * (height / 2) + width / 2;
        plane.put(center, (byte) 20);
        assertTrue(FrameLuma.dark(plane, stride, width, height));
        plane.put(center, (byte) 221);
        assertFalse(FrameLuma.dark(plane, stride, width, height));
        assertEquals(9, plane.position());
        assertThrows(IllegalArgumentException.class, () -> FrameLuma.dark(plane, 0, width, height));
    }
}
