package com.ai.codex.nativechat.transport;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class EventLinesTest {
    private static EventLines lines(String s, int block, int limit) {
        return new EventLines(new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8)) {
            @Override public int read(byte[] b, int off, int len) { return super.read(b, off, Math.min(len, block)); }
            @Override public int available() { return 0; }
        }, limit);
    }

    @Test public void lineSplitsDoNotCorruptUtf8CrLfOrFinalEvent() throws IOException {
        for (int n : new int[]{1, 2, 3, 4, 11, 256, 16384, 65536}) {
            String longData = "data: " + "消息🙂".repeat(5000);
            var input = lines("event: response.output\r\n" + longData + "\r\n\r\n: ping\r\n字\r符\n最后", n, 30000);
            assertEquals("event: response.output", input.next());
            assertEquals(longData, input.next());
            assertEquals("", input.next());
            assertEquals(": ping", input.next());
            assertEquals("字符", input.next());
            assertEquals("最后", input.next());
            assertNull(input.next());
        }
    }

    @Test public void rejectsOversizedLinesBeforeCopyingTheExtraData() throws IOException {
        for (int limit : new int[]{8, 16383, 16384, 16385}) {
            String s = "x".repeat(limit);
            var input = lines(s + "\r\n" + s + "!\n", 1024, limit);
            assertEquals(s, input.next());
            assertThrows(EventLines.TooLong.class, input::next);
        }
    }
}
