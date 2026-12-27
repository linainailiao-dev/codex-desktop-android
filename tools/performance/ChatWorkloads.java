package com.ai.codex.nativechat;

import com.ai.codex.nativechat.timeline.Timeline;
import com.ai.codex.nativechat.usage.TokenUsage;
import com.ai.codex.nativechat.usage.UsageProbe;
import java.io.File;
import com.ai.codex.picker.DirectoryProbe;
import com.ai.codex.termux.RuntimeProbe;

import static com.ai.codex.nativechat.transport.Protocol.object;

import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import org.json.JSONArray;

/** Compile this identical driver against each build. No credentials, devices or model calls. */
public final class ChatWorkloads {
    private static volatile Object sink;
    private static int warmups, samples;

    interface Batch { long run(); }

    private static void measure(String scenario, int size, int operations, Supplier<Batch> factory) {
        for (int pass = -warmups; pass < samples; pass++) {
            Batch batch = factory.get();
            long bytes = Metrics.allocated();
            long cpu = Metrics.cpu();
            long clock = System.nanoTime();
            long checksum = batch.run();
            long elapsed = System.nanoTime() - clock;
            cpu = Metrics.cpu() - cpu;
            bytes = Metrics.allocated() - bytes;
            if (pass >= 0)
                System.out.printf(Locale.ROOT, "%s,%d,%d,%d,%d,%d,%d,%d%n",
                        scenario, size, pass, operations, elapsed, cpu, bytes, checksum);
        }
    }

    private static Timeline history(int size) {
        Timeline t = new Timeline();
        for (int i = 0; i < size; i++) t.notice("history/" + i, "既有消息 " + i);
        return t;
    }

    private static Batch stream(int size, int count, boolean tool) {
        Timeline t = history(size);
        var kind = tool ? Timeline.Kind.TOOL : Timeline.Kind.ASSISTANT;
        if (tool) t.item("run", object("type", "commandExecution", "id", "a", "command", "ls -la"), false);
        t.delta("run/a", kind, "开始");
        var initial = t.snapshot();
        String original = initial.get(size).text();
        String[] tokens = new String[count];
        for (int i = 0; i < count; i++) tokens[i] = "段 " + i + " · text\n";
        return () -> {
            var last = initial;
            long sum = 0;
            for (String token : tokens) {
                t.delta("run/a", kind, token);
                var next = t.snapshot();
                if (next.equals(last) || next.size() != size + 1) throw new AssertionError("lost delta");
                sum = sum * 31 + next.get(size).text().length();
                last = next;
            }
            if (!original.equals(initial.get(size).text())) throw new AssertionError("mutated snapshot");
            sink = last;
            return sum ^ last.get(size).text().hashCode();
        };
    }

    private static Batch mixed(int size, int count) {
        Timeline t = new Timeline();
        for (int i = 0; i < size; ++i) {
            String turn = "turn" + (i / 8);
            if (i % 8 >= 2 && i % 8 < 6)
                t.item(turn, object("type", "commandExecution", "id", "entry" + i, "command", "cat file.java",
                        "exitCode", 0, "aggregatedOutput", "output " + i), true);
            else t.notice(turn + "/entry" + i, "历史内容 " + i);
        }
        var display = new ProjectionDriver();
        t.delta("now/msg", Timeline.Kind.ASSISTANT, "开始");
        var initial = t.snapshot();
        int expected = display.update(initial).size();
        return () -> {
            var last = initial;
            long sum = 0;
            for (int i = 0; i < count; i++) {
                t.delta("now/msg", Timeline.Kind.ASSISTANT, "添加一行代码 " + i + "\n");
                var rows = t.snapshot();
                if (rows.equals(last)) throw new AssertionError("missed state");
                var next = display.update(rows);
                if (next.size() != expected || next.get(expected - 1) != rows.get(size)) throw new AssertionError("lost row");
                sum = 31 * sum + next.get(expected - 1).text().length();
                last = rows;
                sink = next;
            }
            return sum ^ last.get(size).text().hashCode() ^ expected;
        };
    }

    private static Batch images(int size) {
        Timeline t = new Timeline();
        for (int i = 0; i < size; i++)
            t.item("turn", object("type", "imageView", "id", "img" + i, "path", "/tmp/view-" + i + ".jpg"), true);
        return () -> {
            var rows = t.snapshot();
            if (rows.size() != 1 || rows.get(0).images().size() != size) throw new AssertionError("images");
            sink = rows;
            return rows.get(0).images().hashCode();
        };
    }

    private static Batch rename(int size, int count) {
        var data = new JSONArray();
        for (int i = 0; i < size; i++)
            data.put(object("id", "id" + i, "name", "会话 " + i, "updatedAt", (7919L * i) % size));
        var history = new ThreadHistory((m, p, r) -> r.handle(object("data", data), null),
                new ThreadHistory.Preferences() {}, warning -> { throw new AssertionError(warning); });
        history.fetch(false);
        return () -> {
            long sum = 0;
            for (int i = 0; i < count; i++) {
                int index = (i * 17) % size;
                var rows = history.rows();
                String key = rows.get(index).id();
                var old = rows.get(index).title();
                history.rename(key, "新标题 " + i);
                var next = history.rows();
                if (!rows.get(index).title().equals(old) || !next.get(index).id().equals(key))
                    throw new AssertionError("history");
                sum = sum * 31 + next.get(index).title().hashCode();
                sink = next;
            }
            return sum;
        };
    }

    public static void main(String[] args) {
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE);
        warmups = Integer.parseInt(args[0]);
        samples = Integer.parseInt(args[1]);
        System.out.println("scenario,size,pass,ops,wall_ns,cpu_ns,allocated_bytes,digest");
        for (int n : new int[]{40, 400, 4000, 10000})
            measure("assistant", n, 192, () -> stream(n, 192, false));
        measure("command", 4000, 192, () -> stream(4000, 192, true));
        for (int n : new int[]{40, 400, 4000}) measure("mixed", n, 96, () -> mixed(n, 96));
        for (int n : new int[]{32, 256, 1024}) measure("images", n, 1, () -> images(n));
        for (int n : new int[]{40, 4000}) {
            measure("engine", n, 128, () -> EngineProbe.prepare(n, 128, true, false));
            measure("background", n, 128, () -> EngineProbe.prepare(n, 128, false, false));
        }
        measure("thinking", 40, 256, () -> EngineProbe.prepare(40, 256, true, true));
        measure("bps_lines", 1024, 1024, () -> StreamProbe.prepare(1024));
        for (int n : new int[]{40, 1000, 4000}) measure("directory", n, 1, () -> {
            var batch = DirectoryProbe.prepare(n);
            return batch::getAsLong;
        });
        File fixture = new File(args[2]);
        if (args.length > 3) {
            File assets = new File(args[3]);
            int size = (int) new File(assets, "manifest.json").length();
            measure("startup_identity", size, 1, () -> () -> RuntimeProbe.read(assets));
        }
        measure("usage_scan", 64, 1, () -> () -> UsageProbe.scan(fixture));
        measure("usage_format", 1000, 1000, () -> () -> {
            long sum = 0;
            for (int i = 0; i < 1000; i++)
                sum = sum * 31 + TokenUsage.format(9_776_432L + i * 103, 1000 + i * 54L).hashCode();
            return sum;
        });
        for (int n : new int[]{40, 1000}) measure("rename", n, 64, () -> rename(n, 64));
    }
}
