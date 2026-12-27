package com.ai.codex.nativechat.files;

import android.os.Debug;
import com.ai.codex.nativechat.BackgroundProbe;
import io.github.rosemoe.sora.lang.styling.Styles;
import io.github.rosemoe.sora.text.Content;
import android.text.Spanned;
import android.text.style.ClickableSpan;
import android.view.View;
import com.ai.codex.nativechat.markdown.MarkdownRenderer;
import com.ai.codex.nativechat.timeline.MessageProjection;
import com.ai.codex.nativechat.timeline.Timeline;
import com.ai.codex.nativechat.timeline.Timeline.Kind;
import com.ai.codex.nativechat.timeline.Timeline.Row;
import com.ai.codex.nativechat.transport.EventLines;
import com.ai.codex.nativechat.transport.Protocol;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Standalone ART benchmark. No network, user files, Android views, or persistent state. */
public final class Workloads {
    private static volatile long sink;
    private static int warmup, samples;
    private interface Batch { long run() throws Exception; }

    private static void measure(String name, int repeat, Batch job) throws Exception {
        long expected = job.run();
        for (int sample = -warmup; sample < samples; sample++) {
            long allocated = bytes(), cpu = Debug.threadCpuTimeNanos(), start = System.nanoTime();
            for (int i = 0; i < repeat; i++) {
                sink = job.run();
                if (sink != expected) throw new AssertionError(name + " changed during replay");
            }
            long nanos = System.nanoTime() - start, active = Debug.threadCpuTimeNanos() - cpu;
            long growth = bytes() - allocated;
            if (sample >= 0) System.out.println("result," + name + "," + sample + "," + repeat
                    + "," + nanos + "," + active + "," + growth + "," + expected);
        }
    }

    private static long bytes() { return Long.parseLong(Debug.getRuntimeStat("art.gc.bytes-allocated")); }

    private static Batch stream(int base, int frames, boolean command, boolean expand) {
        String prefix = command ? "$ cat Demo.java\n" : "";
        String seed = "文本0123456789".repeat(base / 12);
        var expected = new StringBuilder(prefix).append(seed);
        String[] chunks = new String[frames];
        for (int i = 0; i < frames; i++) {
            chunks[i] = "新增" + i + "🙂序列\n";
            expected.append(chunks[i]);
        }
        String initial = prefix + seed;
        String finished = expected.toString();
        int limit = command ? Integer.MAX_VALUE : 24000;
        String preview = Protocol.limit(finished, limit);
        Kind kind = command ? Kind.TOOL : Kind.ASSISTANT;
        var item = Protocol.object("type", "commandExecution", "id", "msg", "command", "cat Demo.java");
        return () -> {
            var timeline = new Timeline();
            if (command) timeline.item("t", item, false);
            timeline.delta("t/msg", kind, seed);
            List<Row> rows = timeline.snapshot();
            var ui = new MessageProjection();
            var visible = ui.project(rows, Set.of());
            if (command && expand) ui.project(rows, Set.of(visible.get(0).key()));
            StringBuilder view = new StringBuilder();
            if (!command || expand) view.append(Variant.preview(rows.get(0), limit));
            Row first = rows.get(0);
            long fingerprint = 1;
            for (String chunk : chunks) {
                timeline.delta("t/msg", kind, chunk);
                var next = timeline.snapshot();
                var change = ui.updateTail(rows, next);
                if (change == MessageProjection.Change.REBUILD) throw new AssertionError("full rebind");
                if (!command || expand) Variant.update(view, rows.get(0), next.get(0), limit);
                fingerprint = fingerprint * 31 + view.length() + change.ordinal();
                rows = next;
            }
            // Include one full copy for tapping the live row. Verify that an old frame is still valid.
            if (!rows.get(0).text().equals(finished) || !first.text().equals(initial)
                    || (!command || expand) && !preview.contentEquals(view))
                throw new AssertionError("stream snapshot mismatch " + base);
            return fingerprint + finished.hashCode();
        };
    }

    private static Batch events(int count) {
        var text = new StringBuilder();
        for (int i = 0; i < count; i++) text.append("event: response.output_text.delta\r\n")
                .append("data: {\"type\":\"response.output_text.delta\",\"output_index\":0,\"delta\":\"你好🙂 ")
                .append(i).append("\"}\r\n\r\n");
        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
        return () -> {
            var input = new EventLines(new ByteArrayInputStream(bytes), 8 * 1024 * 1024);
            long sum = 0;
            int seen = 0;
            for (String line; (line = input.next()) != null; seen++) sum = sum * 31 + line.hashCode();
            if (seen != count * 3) throw new AssertionError("dropped frame");
            return sum;
        };
    }

    private static Batch file(int rows, int count, boolean fragment) {
        var text = new StringBuilder();
        var list = new ArrayList<ChatFiles.Spot>();
        for (int i = 1; i <= rows; i++) {
            if (i > 1) text.append('\n');
            if (i % 3 == 0) text.append("    return commonValue;");
            else text.append("    int a").append(i).append(" = ").append(i).append("; // 文件");
        }
        for (int i = 0; i < count; i++) {
            int line = rows - 5 - i * 9;
            if (fragment) list.add(new ChatFiles.Spot(0, 0, "a" + line + " = " + line + ";", 0, true));
            else list.add(new ChatFiles.Spot(line, line + 1, "return commonValue;", 0));
        }
        String input = text.toString();
        var targets = List.copyOf(list);
        return () -> Variant.document(input, targets);
    }

    private static volatile Styles syntax;

    private static Batch highlight(boolean document) {
        var code = new StringBuilder();
        int rows = document ? 6000 : 200;
        for (int i = 0; i < rows; i++) {
            code.append("        private final String message").append(i)
                    .append(" = format(\"列🙂\", ").append(i).append("); // 已完成\n");
        }
        String input = code.toString();
        var content = new Content(input);
        if (!document) return () -> {
            long[] digest = {13};
            ViewerSyntax.ranges(input, 0, input.length(), "java",
                    (a, b, color) -> digest[0] = digest[0] * 31 + (a * 17L + b * 5L + color));
            return digest[0];
        };
        var reader = ViewerSyntax.highlight(content, "java").getSpans().read();
        long digest = 1;
        for (int line = 0; line < content.getLineCount(); line++) {
            reader.moveToLine(line);
            for (int i = 0; i < reader.getSpanCount(); i++) {
                var span = reader.getSpanAt(i);
                digest = digest * 31 + span.getColumn() * 7L + span.getStyle();
            }
        }
        long reference = digest;
        return () -> {
            syntax = ViewerSyntax.highlight(content, "java");
            if (syntax == null) throw new AssertionError("missing spans");
            return reference;
        };
    }

    private static volatile CharSequence rendered;

    private static Batch format(boolean mixed) {
        var renderer = new MarkdownRenderer(0xff123456, (uri, agent) -> new ClickableSpan() {
            @Override public void onClick(View v) { }
        });
        var message = new StringBuilder();
        if (mixed) message.append("# 进度\n");
        for (int i = 0; i < 480; i++) {
            if (mixed && i % 40 == 0) message.append("- **完成** [地址](https://example.org/test) \u0060命令\u0060\n");
            message.append("正在处理第 ").append(i).append(" 行内容。这是普通中文消息、英文 abc 和表情 🙂\n");
        }
        if (mixed) message.append("~~~java\nString value = \"消息\";\n~~~\n");
        String text = message.toString();
        CharSequence output = renderer.render(text, true);
        long digest = output.toString().hashCode();
        if (output instanceof Spanned spans) {
            for (var style : spans.getSpans(0, spans.length(), Object.class)) {
                digest = digest * 31 + spans.getSpanStart(style);
                digest = digest * 31 + spans.getSpanEnd(style);
                digest = digest * 31 + style.getClass().getName().hashCode();
            }
        }
        long expected = digest;
        return () -> {
            rendered = renderer.render(text, true);
            return expected + rendered.length();
        };
    }

    // Called through the boot class path LongSupplier interface in two adjacent ART class loaders.
    public static java.util.function.LongSupplier languageJob(int index) {
        Batch batch = switch (index) {
            case 0 -> stream(120, 96, false, false);
            case 1 -> stream(19992, 192, false, false);
            case 2 -> stream(98304, 192, false, false);
            case 3 -> stream(12288, 192, true, false);
            case 4 -> stream(12288, 192, true, true);
            case 5 -> events(1200);
            default -> throw new IllegalArgumentException();
        };
        return () -> {
            try { return batch.run(); }
            catch (Exception e) { throw new IllegalStateException(e); }
        };
    }

    public static void main(String[] args) throws Exception {
        warmup = Integer.parseInt(args[0]);
        samples = Integer.parseInt(args[1]);
        measure("chat-short", 12, stream(120, 96, false, false));
        measure("chat-medium", 2, stream(19992, 192, false, false));
        measure("chat-long", 1, stream(98304, 192, false, false));
        measure("command-closed", 3, stream(12288, 192, true, false));
        measure("command-open", 3, stream(12288, 192, true, true));
        measure("events-1200", 2, events(1200));
        if (args.length > 2 && args[2].equals("language")) return;
        var background = new BackgroundProbe(64);
        measure("hidden-turn", 1, background::run);
        System.out.println("publication-requests," + background.requests);
        measure("md-plain", 4, format(false));
        measure("md-mixed", 4, format(true));
        measure("file-plain", 2, file(30000, 0, false));
        measure("file-moved", 1, file(30000, 96, false));
        measure("file-fragments", 1, file(30000, 48, true));
        measure("syntax-java", 1, highlight(true));
        measure("syntax-terminal", 32, highlight(false));
        measure("mark-32", Variant.markRepeats(256), () -> Variant.mark(17, 48));
        measure("mark-12000", Variant.markRepeats(2), () -> Variant.mark(17, 12016));
        measure("mark-60000", Variant.markRepeats(1), () -> Variant.mark(17, 60016));
    }
}
