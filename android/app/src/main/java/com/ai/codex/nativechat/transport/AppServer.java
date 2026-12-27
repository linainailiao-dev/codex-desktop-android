package com.ai.codex.nativechat.transport;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** A single local Codex app-server. No shell, TCP port, or on-disk transcript. */
public final class AppServer implements AutoCloseable {
    public static final int MAX_FRAME = 12 * 1024 * 1024;
    private final Process process;
    private final ArrayBlockingQueue<byte[]> writes = new ArrayBlockingQueue<>(32);
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean failed = new AtomicBoolean();
    private final Consumer<String> receive;
    private final Runnable onFailure;
    private Thread writer;

    public AppServer(Process process, Consumer<String> receive, Runnable onFailure) {
        this.process = process;
        this.receive = receive;
        this.onFailure = onFailure;
    }

    public void start() {
        writer = new Thread(this::writeLoop, "native-codex-input");
        writer.start();
        new Thread(this::readLoop, "native-codex-output").start();
        new Thread(() -> {
            // Never mix CLI diagnostics with protocol frames or write secrets to logcat.
            try (InputStream stream = process.getErrorStream()) {
                byte[] buffer = new byte[8192];
                while (stream.read(buffer) != -1) { }
            } catch (IOException ignored) { }
        }, "native-codex-errors").start();
    }

    public void send(String line) {
        byte[] frame = (line + "\n").getBytes(StandardCharsets.UTF_8);
        if (closed.get() || frame.length > MAX_FRAME || !writes.offer(frame)) {
            Arrays.fill(frame, (byte) 0);
            fail();
        }
    }

    private void writeLoop() {
        try (OutputStream input = process.getOutputStream()) {
            while (!closed.get()) {
                byte[] frame = writes.take();
                try {
                    input.write(frame);
                    input.flush();
                } finally { Arrays.fill(frame, (byte) 0); }
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        } catch (IOException error) { fail(); }
    }

    /** Decode whole UTF-8 lines, including when a character straddles two pipe reads. */
    public static void readFrames(InputStream input, int limit, Consumer<String> receive) throws IOException {
        byte[] bytes = new byte[32768];
        ByteArrayOutputStream partial = new ByteArrayOutputStream(1024);
        for (int size; (size = input.read(bytes)) != -1;) {
            int start = 0;
            while (start < size) {
                int end = start;
                while (end < size && bytes[end] != '\n') end++;
                int count = end - start;
                if (count > limit - partial.size()) throw new IOException("Oversized app-server frame");
                if (end == size) {
                    partial.write(bytes, start, count);
                } else if (partial.size() != 0) {
                    partial.write(bytes, start, count);
                    receive.accept(partial.toString("UTF-8"));
                    if (partial.size() > 65536) partial = new ByteArrayOutputStream(1024);
                    else partial.reset();
                } else if (count != 0) {
                    receive.accept(new String(bytes, start, count, StandardCharsets.UTF_8));
                }
                start = end + 1;
            }
        }
        if (partial.size() != 0) throw new IOException("Incomplete app-server frame");
    }

    private void readLoop() {
        try (InputStream output = process.getInputStream()) {
            readFrames(output, MAX_FRAME, line -> { if (!closed.get()) receive.accept(line); });
        } catch (IOException | RuntimeException badFrame) {
            // The UI reports a closed transport. Never log raw frames.
        } finally { fail(); }
    }

    private void fail() {
        if (!closed.get() && failed.compareAndSet(false, true)) onFailure.run();
    }

    /** Called off the UI thread. Keep the runtime lease until waitFor confirms exit. */
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        if (writer != null) writer.interrupt();
        for (byte[] pending; (pending = writes.poll()) != null;) Arrays.fill(pending, (byte) 0);
        boolean interrupted = false;
        try {
            // Writer closes stdin on interrupt, allowing Codex to shut down its tools.
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroy();
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly();
        } catch (InterruptedException e) {
            interrupted = true;
            process.destroyForcibly();
        }
        for (;;) {
            try { process.waitFor(); break; }
            catch (InterruptedException e) { interrupted = true; }
        }
        for (Closeable pipe : new Closeable[] { process.getInputStream(), process.getErrorStream(),
                process.getOutputStream() }) {
            try { pipe.close(); } catch (IOException ignored) { }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
