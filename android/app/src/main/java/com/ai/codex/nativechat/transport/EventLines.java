package com.ai.codex.nativechat.transport;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

/** Streaming UTF-8 lines for server-sent events. Bound UTF-16 length before growing a line. */
public final class EventLines {
    public static final class TooLong extends IOException { }
    private final Reader input;
    private final int limit;
    private final char[] block = new char[16384];
    private int offset, end;

    public EventLines(InputStream input, int limit) {
        this.input = new InputStreamReader(input, StandardCharsets.UTF_8);
        this.limit = limit;
    }

    /** Most lines fit inside the current block. A split line is joined once across reads. */
    public String next() throws IOException {
        StringBuilder partial = null;
        int length = 0;
        while (true) {
            if (offset == end) {
                int n = input.read(block);
                if (n == -1) return length == 0 ? null : partial.toString();
                offset = 0;
                end = n;
            }
            int start = offset;
            while (offset < end && block[offset] != '\n' && block[offset] != '\r') ++offset;
            int count = offset - start;
            if (count > limit - length) throw new TooLong();
            length += count;
            // A CR at a block boundary is consumed even if the LF arrives later.
            while (offset < end && block[offset] == '\r') ++offset;
            boolean done = offset < end && block[offset] == '\n';
            if (done) {
                ++offset;
                if (partial == null) return count == 0 ? "" : new String(block, start, count);
            }
            if (count > 0) {
                if (partial == null) partial = new StringBuilder(count);
                partial.append(block, start, count);
            }
            if (done) return partial.toString();
        }
    }
}
