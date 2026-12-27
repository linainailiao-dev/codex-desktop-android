package com.ai.codex.nativechat.usage;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.FileVisitResult;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;
import java.time.Instant;
import java.util.regex.Pattern;
import org.json.JSONObject;
import static com.ai.codex.nativechat.transport.Protocol.str;

/** Index only the CLI's counters and timing metadata, off the UI and app-server queues. */
final class UsageHistory {
    interface Index {
        boolean current(String id, long size, long modified);
        void accept(TokenUsage.Result result);
        void scanned(String id, long size, long modified);
    }
    private static final Pattern FILE = Pattern.compile("rollout-.*-([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})[.]jsonl");
    private final TokenUsage usage;
    private String turn = "";
    private long began;
    private boolean partial;

    static boolean scan(File home, Index index) {
        var files = new Rollouts(index);
        for (String name : new String[]{"sessions", "archived_sessions"}) {
            Path root = home.toPath().resolve(name);
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) continue;
            try { Files.walkFileTree(root, Set.of(), 5, files); }
            catch (IOException | RuntimeException ignored) { files.complete = false; }
        }
        return files.complete;
    }

    private static final int BLOCK = 65536;

    private static final class Rollouts extends SimpleFileVisitor<Path> {
        final Index index;
        final byte[] block = new byte[BLOCK], line = new byte[BLOCK];
        boolean complete = true;

        Rollouts(Index index) { this.index = index; }

        @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
            if (!attrs.isRegularFile()) return FileVisitResult.CONTINUE;
            var match = FILE.matcher(file.getFileName().toString());
            if (!match.matches()) return FileVisitResult.CONTINUE;
            String thread = match.group(1);
            try {
                long size = attrs.size(), modified = attrs.lastModifiedTime().toMillis();
                if (!index.current(thread, size, modified)) {
                    var scan = new UsageHistory(thread, index);
                    scan.read(file, block, line);
                    var after = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (scan.partial || !after.isRegularFile() || size != after.size()
                            || modified != after.lastModifiedTime().toMillis()) complete = false;
                    else index.scanned(thread, size, modified);
                }
            } catch (IOException | RuntimeException ignored) { complete = false; }
            return FileVisitResult.CONTINUE;
        }

        @Override public FileVisitResult visitFileFailed(Path file, IOException error) {
            complete = false;
            return FileVisitResult.CONTINUE;
        }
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
                    if (length == 0 && end < n) {
                        if (end > offset) parse(block, offset, end - offset);
                    } else {
                        int count = Math.min(end - offset, line.length - length);
                        if (count > 0) System.arraycopy(block, offset, line, length, count);
                        length += count;
                        if (end < n) {
                            if (length > 0) parse(line, 0, length);
                            length = 0;
                        }
                    }
                    offset = end + 1;
                }
            }
            if (length != 0) partial = true; // The CLI may still be appending this record.
        }
    }

    private void parse(byte[] line, int offset, int size) {
        String type = RolloutEvent.type(line, offset, size);
        if (type == null) return;
        if (size == BLOCK) {
            if (type.equals("task_complete") && !turn.isEmpty()) {
                String head = new String(line, offset, Math.min(360, size), StandardCharsets.UTF_8);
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
            var event = new JSONObject(new String(line, offset, size, StandardCharsets.UTF_8));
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
        if (end > 0) usage.record(duration < 0 && began > 0 && end >= began ? end - began : duration, end);
        turn = "";
    }

    private static long timestamp(String value) {
        try { return Instant.parse(value).toEpochMilli(); }
        catch (RuntimeException ignored) { return 0; }
    }
}
