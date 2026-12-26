package com.ai.codex.nativechat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.regex.Pattern;
import org.json.JSONObject;
import static com.ai.codex.nativechat.Protocol.str;

/** Index only the CLI's counters and timing metadata, off the UI and app-server queues. */
final class UsageHistory {
    interface Index {
        boolean current(String id, long size, long modified);
        void accept(TokenUsage.Result result);
        void scanned(String id, long size, long modified);
    }
    private static final Pattern FILE = Pattern.compile("rollout-.*-([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})[.]jsonl");
    private static final Pattern TYPE = Pattern.compile("\"type\"\\s*:\\s*\"([a-z_]+)\"");
    private final TokenUsage usage;
    private String turn = "";
    private long began;
    private boolean partial;

    static boolean scan(File home, Index index) {
        boolean ok = true;
        byte[] block = new byte[65536], line = new byte[65536];
        for (String name : new String[]{"sessions", "archived_sessions"}) {
            Path root = home.toPath().resolve(name);
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) continue;
            try (var paths = Files.walk(root, 5)) {
                var it = paths.iterator();
                while (it.hasNext()) {
                    Path file = it.next();
                    var match = FILE.matcher(file.getFileName().toString());
                    if (!match.matches() || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                    String thread = match.group(1);
                    try {
                        long size = Files.size(file), modified = Files.getLastModifiedTime(file).toMillis();
                        if (index.current(thread, size, modified)) continue;
                        var scan = new UsageHistory(thread, index);
                        scan.read(file, block, line);
                        if (scan.partial) ok = false;
                        else if (size == Files.size(file) && modified == Files.getLastModifiedTime(file).toMillis())
                            index.scanned(thread, size, modified);
                    } catch (IOException | RuntimeException ignored) { ok = false; }
                }
            } catch (IOException | RuntimeException ignored) { ok = false; }
        }
        return ok;
    }

    private UsageHistory(String id, Index index) {
        usage = new TokenUsage(new TokenUsage.Archive() {
            @Override public void save(TokenUsage.Result result) { index.accept(result); }
        });
        usage.thread(id, false);
    }

    // Image data and tool output may occupy megabytes on a single line. Never materialize those lines.
    private void read(Path file, byte[] block, byte[] line) throws IOException {
        try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            int length = 0;
            for (int n; (n = stream.read(block)) >= 0;) {
                int offset = 0;
                while (offset < n) {
                    int end = offset;
                    while (end < n && block[end] != '\n') end++;
                    int count = Math.min(end - offset, line.length - length);
                    if (count > 0) System.arraycopy(block, offset, line, length, count);
                    length += count;
                    if (end < n) {
                        if (length > 0) parse(line, length);
                        length = 0;
                    }
                    offset = end + 1;
                }
            }
            if (length != 0) partial = true; // The CLI may still be appending this record.
        }
    }

    private void parse(byte[] line, int size) {
        var head = new String(line, 0, Math.min(360, size), StandardCharsets.UTF_8);
        var fields = TYPE.matcher(head);
        if (!fields.find()) return;
        String type = fields.group(1);
        if (type.equals("event_msg") && fields.find()) type = fields.group(1);
        if (!type.equals("task_started") && !type.equals("turn_context") && !type.equals("token_count")
                && !type.equals("task_complete") && !type.equals("turn_aborted") && !type.equals("model_reroute")) return;
        if (size == line.length) {
            if (type.equals("task_complete") && !turn.isEmpty()) {
                int start = head.indexOf("\"timestamp\":\"");
                if (start >= 0) {
                    start += 13;
                    int end = head.indexOf('"', start);
                    if (end > start) finish(-1, timestamp(head.substring(start, end)));
                }
            } else partial = true;
            return;
        }
        try {
            var event = new JSONObject(new String(line, 0, size, StandardCharsets.UTF_8));
            var payload = event.optJSONObject("payload");
            if (payload == null) return;
            String id = str(payload, "turn_id");
            switch (type) {
                case "task_started" -> {
                    if (id.isEmpty() || id.length() > 144) return;
                    turn = id;
                    began = payload.optLong("started_at", 0) * 1000;
                    if (began <= 0) began = timestamp(str(event, "timestamp"));
                    usage.begin(turn, "", began);
                }
                case "turn_context" -> {
                    if (!turn.isEmpty() && (id.isEmpty() || turn.equals(id))) usage.model(str(payload, "model"));
                }
                case "model_reroute" -> usage.model(str(payload, "to_model"));
                case "token_count" -> {
                    if (!turn.isEmpty()) usage.update(turn, payload.optJSONObject("info"), true);
                }
                case "task_complete", "turn_aborted" -> {
                    if (turn.isEmpty() || !id.isEmpty() && !turn.equals(id)) return;
                    long end = payload.optLong("completed_at", 0) * 1000;
                    finish(payload.optLong("duration_ms", -1), end > 0 ? end : timestamp(str(event, "timestamp")));
                }
            }
        } catch (Exception invalid) { partial = true; }
    }

    private void finish(long duration, long end) {
        if (end > 0) usage.finish(duration < 0 && began > 0 && end >= began ? end - began : duration, end);
        turn = "";
    }

    private static long timestamp(String value) {
        try { return Instant.parse(value).toEpochMilli(); }
        catch (RuntimeException ignored) { return 0; }
    }
}
