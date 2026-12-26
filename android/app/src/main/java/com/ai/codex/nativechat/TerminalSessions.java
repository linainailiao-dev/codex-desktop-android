package com.ai.codex.nativechat;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import com.ai.codex.InputStreams;
import com.ai.codex.termux.TermuxRuntime;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;

/** Service-owned Termux PTYs. No model credentials, project shell commands or output on disk. */
final class TerminalSessions {
    private final ArrayList<Shell> sessions = new ArrayList<>();
    private final HashMap<String, Shell> selected = new HashMap<>();
    private int counter;
    private Context app;
    private TermuxRuntime runtime;

    void prepare(Context context, TermuxRuntime runtime) {
        this.app = context.getApplicationContext();
        this.runtime = runtime;
    }

    boolean ready() { return runtime != null; }

    boolean running() { return sessions.stream().anyMatch(s -> !s.ended); }

    List<Shell> list(String cwd) {
        var result = new ArrayList<Shell>();
        for (var session : sessions) if (session.cwd.equals(cwd)) result.add(session);
        return result;
    }

    Shell current(String cwd) { return selected.get(cwd); }
    void select(Shell shell) { selected.put(shell.cwd, shell); }

    Shell create(String cwd, int rows, int cols) {
        var shell = new Shell(++counter, cwd, app, runtime, rows, cols);
        sessions.add(shell);
        select(shell);
        return shell;
    }

    void close(Shell shell) {
        sessions.remove(shell);
        shell.stop();
        selected.remove(shell.cwd, shell);
        if (current(shell.cwd) == null) {
            var rest = list(shell.cwd);
            if (!rest.isEmpty()) select(rest.get(rest.size() - 1));
        }
    }

    void shutdown() {
        runtime = null;
        for (var shell : sessions) shell.stop();
        sessions.clear();
        selected.clear();
    }

    static final class Shell {
        record Chunk(long next, byte[] bytes, boolean skipped) { }
        final int number;
        final String cwd;
        private final Handler main = new Handler(Looper.getMainLooper());
        private final byte[] history = new byte[512 * 1024];
        private final ArrayBlockingQueue<byte[]> commands = new ArrayBlockingQueue<>(256);
        private volatile Process process;
        private volatile boolean stopped;
        volatile boolean ended;
        private long total;
        private Runnable listener;
        private boolean posted;

        Shell(int number, String cwd, Context app, TermuxRuntime runtime, int rows, int cols) {
            this.number = number;
            this.cwd = cwd;
            new Thread(() -> run(app, runtime, rows, cols), "workbench-pty-" + number).start();
        }

        private void run(Context app, TermuxRuntime runtime, int rows, int cols) {
            Thread writer = null;
            try {
                String script;
                try (var stream = app.getAssets().open("codex-tools/terminal.py")) {
                    script = new String(InputStreams.readAllBytes(stream), StandardCharsets.UTF_8);
                }
                String python = runtime.prefix + "/bin/python3";
                var builder = new ProcessBuilder("/system/bin/linker64", python, "-I", "-B", "-c", script, "--host-pty");
                builder.directory(new File(cwd));
                builder.redirectErrorStream(true);
                var env = builder.environment();
                env.clear();
                env.putAll(runtime.environment());
                env.put("TERM", "xterm-256color");
                env.put("COLORTERM", "truecolor");
                env.put("TERMUX_EXEC__PROC_SELF_EXE", python);
                if (stopped) return;
                Process child = process = builder.start();
                if (stopped) return;
                var out = new DataOutputStream(child.getOutputStream());
                // tools/termux/terminal.py expects initial rows and columns, then framed input.
                out.writeShort(rows);
                out.writeShort(cols);
                out.flush();
                writer = new Thread(() -> write(child, out), "workbench-keys-" + number);
                writer.start();
                try (var in = child.getInputStream()) {
                    byte[] buf = new byte[16384];
                    for (int n; !stopped && (n = in.read(buf)) >= 0;) append(buf, n);
                }
                int code = child.waitFor();
                note("终端已退出 · " + code);
            } catch (Exception unavailable) {
                note("终端连接失败，请检查项目目录或重新打开终端。");
            } finally {
                ended = true;
                if (writer != null) writer.interrupt();
                if (process != null) process.destroy();
                commands.clear();
                signal();
            }
        }

        private void note(String message) {
            byte[] text = ("\r\n[" + message + "]\r\n").getBytes(StandardCharsets.UTF_8);
            if (!stopped) append(text, text.length);
        }

        private void write(Process child, DataOutputStream out) {
            try (out) {
                while (!stopped && !ended) {
                    out.write(commands.take());
                    out.flush();
                }
            } catch (InterruptedException done) {
                Thread.currentThread().interrupt();
            } catch (IOException broken) { child.destroy(); }
        }

        boolean input(byte[] bytes) {
            if (ended || stopped || bytes.length > 256 * 1024) return false;
            int needed = (bytes.length + 32767) / 32768;
            if (commands.remainingCapacity() < needed) return false;
            for (int offset = 0; offset < bytes.length; offset += 32768) {
                int n = Math.min(32768, bytes.length - offset);
                commands.offer(ByteBuffer.allocate(n + 5).put((byte) 0).putInt(n).put(bytes, offset, n).array());
            }
            return true;
        }

        void resize(int rows, int cols) {
            if (ended || stopped) return;
            commands.offer(ByteBuffer.allocate(9).put((byte) 1).putInt(4)
                    .putShort((short) rows).putShort((short) cols).array());
        }

        private synchronized void append(byte[] buf, int n) {
            int start = (int)(total % history.length);
            int head = Math.min(n, history.length - start);
            System.arraycopy(buf, 0, history, start, head);
            if (head < n) System.arraycopy(buf, head, history, 0, n - head);
            total += n;
            signal();
        }

        synchronized Chunk read(long from) {
            long start = Math.max(from, total - history.length);
            if (start >= total) return null;
            int count = (int)Math.min(32768, total - start);
            int index = (int)(start % history.length);
            int head = Math.min(count, history.length - index);
            var chunk = new byte[count];
            System.arraycopy(history, index, chunk, 0, head);
            if (head < count) System.arraycopy(history, 0, chunk, head, count - head);
            return new Chunk(start + count, chunk, start != from);
        }

        synchronized void listen(Runnable next) { listener = next; }
        synchronized void detach(Runnable old) { if (listener == old) listener = null; }

        private synchronized void signal() {
            if (posted || listener == null) return;
            posted = true;
            main.postDelayed(() -> {
                Runnable next;
                synchronized (this) { posted = false; next = listener; }
                if (next != null) next.run();
            }, 24);
        }

        private void stop() {
            stopped = true;
            commands.clear();
            synchronized (this) { listener = null; Arrays.fill(history, (byte) 0); }
            var child = process;
            if (child != null) new Thread(child::destroy, "workbench-close").start();
        }
    }
}
