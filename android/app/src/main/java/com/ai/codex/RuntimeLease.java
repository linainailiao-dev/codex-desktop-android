package com.ai.codex;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;

/**
 * The desktop service reaps same-UID helpers at shutdown. Hold exclusive
 * ownership through that cleanup, including when Android recreates a service.
 * Both frontends use the same private files directory and different processes.
 */
public final class RuntimeLease implements AutoCloseable {
    private static RuntimeLease active;
    private final FileChannel channel;
    private final FileLock lock;

    private RuntimeLease(FileChannel channel, FileLock lock) {
        this.channel = channel;
        this.lock = lock;
    }

    public static synchronized RuntimeLease acquire(File files) throws IOException {
        // Closing even a second descriptor for this inode could release POSIX locks.
        if (active != null) return null;
        FileChannel channel = FileChannel.open(new File(files, ".codex-runtime.lock").toPath(),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            FileLock lock = channel.tryLock();
            if (lock == null) return null;
            active = new RuntimeLease(channel, lock);
            return active;
        } finally {
            if (active == null) channel.close();
        }
    }

    @Override public void close() {
        synchronized (RuntimeLease.class) {
            if (active != this) return;
            try { lock.release(); } catch (IOException ignored) { }
            try { channel.close(); } catch (IOException ignored) { }
            active = null;
        }
    }
}
