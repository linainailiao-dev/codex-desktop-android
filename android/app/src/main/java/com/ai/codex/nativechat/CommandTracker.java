package com.ai.codex.nativechat;

import com.ai.codex.nativechat.files.ChatFiles;
import com.ai.codex.nativechat.files.CommandFiles;
import com.ai.codex.nativechat.files.ViewerSource;
import com.ai.codex.nativechat.timeline.Timeline;
import com.ai.codex.nativechat.transport.Protocol;

import android.content.Context;
import android.os.FileObserver;
import android.os.SystemClock;
import com.ai.codex.CodexChatFileProvider;
import com.ai.codex.picker.PickerStorage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.json.JSONObject;

/**
 * A script may only name the interpreter. Observe write-close and rename events
 * inside the project during a live command. Never open source contents, execute
 * command text or use a dirty Git tree as evidence of an edit.
 */
final class CommandTracker implements Timeline.Edits {
    private static final int MAX_DIRS = 1024, MAX_ENTRIES = 32000, MAX_FILES = 16;
    private static final Set<String> SKIP = Set.of("build", "target", "node_modules", ".venv", "venv",
            "dist", ".next", ".gradle", ".idea", ".cache", ".cxx", ".kotlin", ".dart_tool", "out",
            "__pycache__", ".pytest_cache", ".mypy_cache", ".hg", ".svn", "vendor", "coverage");
    private static final int DIRECTORY = 0x40000000; // inotify IN_ISDIR
    private final Context app;
    private final Consumer<Runnable> deliver;
    private final ScheduledThreadPoolExecutor io = new ScheduledThreadPoolExecutor(1,
            r -> new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                r.run();
            }, "command-files"));
    private final Map<Timeline, Project> owners = new HashMap<>();
    private record Key(String root, String item) {}
    private final LinkedHashMap<Key,ChatFiles> recent = new LinkedHashMap<>();

    CommandTracker(Context app, Consumer<Runnable> deliver) {
        this.app = app;
        this.deliver = deliver;
        io.setKeepAliveTime(15, TimeUnit.SECONDS);
        io.allowCoreThreadTimeOut(true);
    }

    @Override public ChatFiles links(String cwd, String key, String dir, String command) {
        var named = CommandFiles.parse(cwd, dir, command);
        return ChatFiles.merged(named, recent.getOrDefault(new Key(cwd, key), ChatFiles.NONE));
    }

    @Override public void begin(Timeline owner, String cwd) {
        end(owner);
        if (cwd.isBlank() || !CodexChatFileProvider.visible(cwd)) return;
        Project project = null;
        for (var shared : owners.values()) if (shared.root.equals(cwd)) { project = shared; break; }
        if (project == null) {
            project = new Project(cwd);
            later(project::start, 0);
        }
        owners.put(owner, project);
    }

    @Override public void event(Timeline owner, String key, JSONObject item, boolean done) {
        Project project = owners.get(owner);
        if (project == null || key.isEmpty()) return;
        var id = new Operation(owner, key);
        if (!done) project.started(id, "commandExecution".equals(Protocol.str(item, "type")));
        else project.finished(id, Timeline.succeeded(item));
    }

    @Override public void end(Timeline owner) {
        var project = owners.remove(owner);
        if (project == null) return;
        project.remove(owner);
        if (!owners.containsValue(project)) {
            project.stopped = true;
            later(project::release, 0);
        }
    }

    void reset() {
        for (var owner : List.copyOf(owners.keySet())) end(owner);
    }

    void close() {
        reset();
        io.shutdown();
    }

    private void later(Runnable work, int ms) {
        try { io.schedule(work, ms, TimeUnit.MILLISECONDS); }
        catch (RejectedExecutionException closed) { /* Late inotify callback during engine shutdown. */ }
    }

    private record Operation(Timeline owner, String key) {}
    private static final class Run {
        final Operation id;
        final boolean command;
        final Set<File> files = new java.util.LinkedHashSet<>();
        long until;
        Run(Operation id, boolean command) { this.id = id; this.command = command; }
    }

    private final class Project {
        private final String root;
        // The engine owns the active set. FileObserver callbacks use the same short lock.
        private final Map<Operation,Run> active = new HashMap<>();
        private Run last;
        // Only the directory I/O worker installs or releases observers.
        private final Map<Path,FileObserver> watches = new HashMap<>();
        private volatile boolean stopped;
        private int visited;

        Project(String root) { this.root = root; }

        synchronized void started(Operation id, boolean command) {
            last = null;
            active.putIfAbsent(id, new Run(id, command));
        }

        synchronized void finished(Operation id, boolean success) {
            Run run = active.remove(id);
            if (run == null || !success || !run.command) return;
            if (active.isEmpty()) {
                // Android can enqueue the final close a little later than the CLI exit.
                last = run;
                run.until = SystemClock.elapsedRealtime() + 120;
            }
            later(() -> collect(run), 140);
        }

        synchronized void remove(Timeline owner) {
            active.keySet().removeIf(id -> id.owner() == owner);
        }

        private synchronized Run current() {
            if (active.size() == 1) {
                Run run = active.values().iterator().next();
                return run.command ? run : null;
            }
            if (active.isEmpty() && last != null && SystemClock.elapsedRealtime() <= last.until) return last;
            return null; // Ambiguous parallel commands and structured file edits have no inferred owner.
        }

        private void collect(Run run) {
            List<File> snapshot;
            synchronized (this) { snapshot = List.copyOf(run.files); }
            if (snapshot.isEmpty()) return;
            var paths = new LinkedHashMap<String,List<ChatFiles.Spot>>();
            for (var file : snapshot) {
                try {
                    if (!file.toPath().startsWith(root) || !CommandFiles.source(file.getPath())
                            || !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)
                            || !file.getCanonicalFile().equals(file)) continue;
                    paths.put(file.getPath(), List.of());
                } catch (IOException | RuntimeException gone) { /* Moved before the command exited. */ }
            }
            if (paths.isEmpty()) return;
            var writes = CommandFiles.of(paths);
            deliver.accept(() -> {
                recent.put(new Key(root, run.id.key()), writes);
                while (recent.size() > 128) recent.remove(recent.keySet().iterator().next());
                run.id.owner().observed(run.id.key(), writes);
            });
        }

        void start() {
            try {
                var roots = PickerStorage.paths(app, true);
                var dir = roots.directory(root);
                // Never enumerate shared storage, all projects, or the embedded runtime as one project.
                if (roots.roots().contains(dir) || roots.termux != null && dir.toPath().startsWith(roots.termux.toPath()))
                    return;
                scan(dir.toPath(), null);
            } catch (IOException | RuntimeException denied) { /* Direct destinations remain available. */ }
        }

        private void scan(Path first, Run createdBy) {
            var dirs = new ArrayDeque<Path>();
            dirs.add(first);
            while (!stopped && !dirs.isEmpty() && watches.size() < MAX_DIRS && visited < MAX_ENTRIES) {
                Path folder = dirs.remove();
                if (watches.containsKey(folder)) continue;
                try {
                    File dir = folder.toFile();
                    if (!folder.startsWith(root) || !CodexChatFileProvider.visible(dir.getPath())
                            || !dir.getCanonicalFile().equals(dir)
                            || !Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) continue;
                    var observer = new FileObserver(dir, FileObserver.CREATE | FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO) {
                        @Override public void onEvent(int event, String name) {
                            if (stopped || name == null || name.indexOf('/') >= 0) return;
                            Run run = current();
                            if ((event & DIRECTORY) != 0) {
                                if (include(name)) later(() -> scan(folder.resolve(name), run), 0);
                            } else if (run != null && (event & (CLOSE_WRITE | MOVED_TO)) != 0) {
                                record(run, new File(dir, name));
                            }
                        }
                    };
                    observer.startWatching();
                    watches.put(folder, observer);
                    try (var entries = Files.newDirectoryStream(folder)) {
                        for (var child : entries) {
                            if (stopped || ++visited > MAX_ENTRIES) return;
                            if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                                if (include(child.getFileName().toString())) dirs.addLast(child);
                            } else if (createdBy != null) record(createdBy, child.toFile());
                        }
                    }
                } catch (IOException | RuntimeException gone) { /* An individual directory is optional. */ }
            }
        }

        private boolean include(String name) {
            return !name.startsWith(".attachments-") && !SKIP.contains(name)
                    && CodexChatFileProvider.visible("/" + name);
        }

        private void record(Run run, File file) {
            if (!ViewerSource.supports(file.getName())) return;
            synchronized (this) {
                if (run.files.size() < MAX_FILES) run.files.add(file);
            }
        }

        void release() {
            for (var observer : watches.values()) observer.stopWatching();
            watches.clear();
        }
    }
}
