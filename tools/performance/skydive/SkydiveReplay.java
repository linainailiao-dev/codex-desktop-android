package com.ai.codex.nativechat.skydive;

import static com.ai.codex.nativechat.transport.Protocol.object;
import com.ai.codex.phone.a11y.SkydiveTouch;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONObject;

/** Test-only virtual main loop and passive device. Never injects input or reads a screen. */
public final class SkydiveReplay implements SkydiveCommands.Host {
    private static final long START = 10_000;
    private static final Object MONITOR = new Object();
    private static final Set<String> receipts = new HashSet<>();
    private static volatile Throwable failure;

    public static final class SystemClock {
        static volatile long now;
        public static long elapsedRealtime() { return now; }
    }

    public static final class Looper {
        public static Looper getMainLooper() { return new Looper(); }
    }

    public static final class Handler {
        private static Runnable scheduled;
        private static long at;
        public Handler(Looper ignored) { }
        public void post(Runnable callback) { callback.run(); }
        public void postDelayed(Runnable callback, long delay) {
            if (scheduled != null) throw new AssertionError("two pending timers");
            scheduled = callback;
            at = SystemClock.now + delay;
        }
        public void removeCallbacks(Runnable callback) {
            if (callback == scheduled) scheduled = null;
        }
        static void fire() {
            if (scheduled == null) return;
            SystemClock.now = at;
            var f = scheduled;
            scheduled = null;
            f.run();
        }
    }

    public static final class SkydiveDevice {
        final SkydiveTouch geometry = new SkydiveTouch(480, 1056);
        SkydiveTouch.Point cursor;
        volatile boolean open;
        volatile long duration;
        volatile int points;
        volatile int paths;
        public void cancelStroke() { open = false; }
        public boolean continuesStroke(long epoch) { return epoch == 7 && open; }
        public String appForTask(String task) { return null; }
        public String execute(String kind, JSONObject command, long epoch, boolean keyboard,
                              BooleanSupplier permitted, Predicate<String> review) {
            if (epoch != 7 || !permitted.getAsBoolean()) return "blocked";
            if (kind.equals("release")) { open = false; return null; }
            if (kind.equals("move") && !command.has("segments")) {
                cursor = geometry.target(command, cursor);
                return null;
            }
            var plan = geometry.plan(kind.equals("move") ? "drag" : kind, command, cursor);
            cursor = plan.getCursor();
            duration += plan.getDuration();
            for (var line : plan.getPaths()) points += line.size();
            paths += plan.getPaths().size();
            open = command.optBoolean("continueStroke");
            return null;
        }
    }

    @Override public long window() { return 7; }
    public void interaction(long epoch) { }
    @Override public boolean review(String label, BooleanSupplier valid) { return false; }
    @Override public void report(String status) { }
    @Override public void cancelReview() { }
    @Override public void action(String label, String status, int n, long ms) { }
    @Override public void end(String message) { failure = new AssertionError(message); }
    @Override public void send(String message) {
        synchronized (MONITOR) {
            try {
                var results = new JSONObject(message).getJSONArray("results");
                for (int i = 0; i < results.length(); i++) {
                    var item = results.getJSONObject(i);
                    if (!"succeeded".equals(item.getString("status")) || !receipts.add(item.getString("command_id")))
                        throw new AssertionError("duplicate or failed receipt " + item);
                }
            } catch (Throwable e) { failure = e; }
            MONITOR.notifyAll();
        }
    }

    private static void await(int count) throws Exception {
        synchronized (MONITOR) {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (receipts.size() < count && failure == null) {
                if (System.nanoTime() > until) throw new AssertionError("receipt timeout");
                MONITOR.wait(100);
            }
            if (failure != null) throw new AssertionError(failure);
            if (receipts.size() != count) throw new AssertionError("receipt count");
        }
    }

    private static JSONObject packet(int id, JSONObject command) {
        return object("updates", new JSONArray().put(object("command_id", "c" + id, "command", command)));
    }

    private static JSONObject line(int count, int duration) throws Exception {
        var path = new JSONArray();
        for (int i = 0; i < count; ++i) path.put(object("x", 10 + 360.0 * i / (count - 1), "y", 100));
        var drag = object("type", "drag", "path", path);
        if (duration > 0) drag.put("duration_ms", duration);
        return drag;
    }

    private static void run(String name, JSONObject cmd, boolean stream, boolean split) throws Exception {
        SystemClock.now = START;
        receipts.clear();
        var device = new SkydiveDevice();
        var receiver = new SkydiveCommands(new SkydiveReplay(), device, true, false);
        try {
            int n = 1;
            receiver.accept(packet(1, cmd));
            long first = -1;
            if (stream) {
                // Replay all 21 packets, including those arriving after the first flush.
                for (int i = 1; i <= 20; i++) {
                    long next = START + i * 10L;
                    if (Handler.scheduled != null && Handler.at <= next) {
                        Handler.fire();
                        await(n);
                        if (first < 0) first = SystemClock.now - START;
                    }
                    SystemClock.now = next;
                    receiver.accept(packet(++n, object("type", "move", "x", 100 + i, "y", 100)));
                }
            }
            Handler.fire();
            await(n);
            if (first < 0) first = SystemClock.now - START;
            if (stream) {
                if (device.cursor.getX() != 120 || device.cursor.getY() != 100) throw new AssertionError("endpoint");
                SystemClock.now = START + 220L;
                receiver.accept(packet(++n, object("type", "release")));
                Handler.fire();
                await(n);
            }
            if (split) {
                // Sender waits for a receipt before the next packet.
                SystemClock.now += 5;
                receiver.accept(packet(++n, object("type", "move", "x", 210, "y", 150)));
                Handler.fire();
                await(n);
                SystemClock.now += 5;
                receiver.accept(packet(++n, object("type", "release")));
                Handler.fire();
                await(n);
            }
            System.out.println("trace," + name + "," + first + "," + device.duration + "," + device.points
                    + "," + device.paths + "," + receipts.size());
        } finally {
            receiver.close();
        }
    }

    public static void main(String[] args) throws Exception {
        run("tap", object("type", "tap", "x", 30, "y", 60), false, false);
        run("scroll-short", object("type", "scroll", "dy", 20), false, false);
        run("scroll-long", object("type", "scroll", "dy", 820), false, false);
        run("fling", object("type", "fling", "dy", 130), false, false);
        run("long-press", object("type", "long_press", "x", 10, "y", 10), false, false);
        run("pinch", object("type", "pinch", "scale", 1.8), false, false);
        for (int size : new int[] {2, 64, 256, 512, 1024}) run("line-" + size, line(size, 0), false, false);
        run("timed-512", line(512, 180), false, false);
        run("endpoints", object("type", "drag", "from", object("x", 10, "y", 100),
                "to", object("x", 370, "y", 100)), false, false);
        run("anchor", object("type", "drag", "x", 100, "y", 100), false, false);
        run("continuous", object("type", "drag", "x", 100, "y", 100), true, false);
        run("continued", object("type", "drag", "from", object("x", 10, "y", 100),
                "x", 100, "y", 100), false, true);
    }
}
