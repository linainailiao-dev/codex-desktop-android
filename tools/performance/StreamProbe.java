package com.ai.codex.nativechat;

import com.ai.codex.nativechat.transport.EventLines;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/** BPS server-sent event line decoding only, excluding network and JSON generation. */
final class StreamProbe {
    private static final int MAX_EVENT = 8 * 1024 * 1024;
    static ChatWorkloads.Batch prepare(int count) {
        var text = new StringBuilder();
        for (int i = 0; i < count; i++) text.append("event: response.output_text.delta\r\n")
                .append("data: {\"type\":\"response.output_text.delta\",\"output_index\":0,\"delta\":\"你好🙂 ")
                .append(i).append("\"}\r\n\r\n");
        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
        return () -> {
            var stream = new ByteArrayInputStream(bytes);
            var lines = new EventLines(stream, MAX_EVENT);
            long sum = 0;
            int seen = 0;
            try {
                for (String line; (line = lines.next()) != null;) {
                    sum = sum * 31 + line.hashCode();
                    ++seen;
                }
            } catch (Exception invalid) { throw new IllegalStateException(invalid); }
            if (seen != count * 3) throw new AssertionError("dropped frame");
            return sum;
        };
    }
}
