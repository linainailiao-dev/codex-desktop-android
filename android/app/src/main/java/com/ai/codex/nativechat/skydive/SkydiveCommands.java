package com.ai.codex.nativechat.skydive;

import com.ai.codex.nativechat.skydive.StrokeBatch.Step;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import com.ai.codex.phone.a11y.SkydiveDevice;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;
import static com.ai.codex.nativechat.transport.Protocol.*;

/** The main thread orders incoming packets. Only one worker may submit physical actions. */
public final class SkydiveCommands {
    public interface Host {
        long window();
        void interaction(long window);
        boolean review(String prompt, BooleanSupplier live);
        void send(String event);
        void end(String reason);
        void report(String status);
        void cancelReview();
        void action(String label, String outcome, int count, long millis);
    }

    private final StrokeBatch stroke = new StrokeBatch();
    private final ThreadPoolExecutor actions = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(64), r -> new Thread(r, "live-touch"), new ThreadPoolExecutor.AbortPolicy());
    private final HashSet<String> processed = new HashSet<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable finishStroke = this::flush;
    private final ArrayList<Step> pending = new ArrayList<>();
    private final Host host;
    private final SkydiveDevice device;
    private final boolean touch;
    private volatile boolean typing;

    public boolean typingEnabled() { return touch && typing; }
    public void typingEnabled(boolean value) { typing = touch && value; }
    private volatile long generation, since;
    private volatile boolean closed;
    private long batch, pendingWindow, pendingGeneration;
    private StrokeBatch.Waiting waiting;
    private final Object delayLock = new Object();
    private long skipPacket = -1; // Only touched by the serial action worker.

    public SkydiveCommands(Host host, SkydiveDevice device, boolean touch, boolean typing) {
        this.host = host;
        this.device = device;
        this.touch = touch;
        this.typing = typing;
        since = System.currentTimeMillis();
    }

    public static String typed(String text) {
        return object("type", "input.text.append", "source", "typed", "submission_id", UUID.randomUUID().toString(),
                "event_id", "event_" + UUID.randomUUID().toString().replace("-", ""), "text", text).toString();
    }

    public void invalidate() {
        since = System.currentTimeMillis();
        generation++;
        synchronized (delayLock) { delayLock.notifyAll(); }
        device.cancelStroke();
        stroke.reset();
        flush(); // queued work with the old generation receives a cancellation receipt
        waiting = null;
    }
    public void close() {
        closed = true;
        main.removeCallbacks(finishStroke);
        pending.clear();
        waiting = null;
        stroke.reset();
        device.cancelStroke();
        generation++;
        actions.shutdownNow();
    }

    private BooleanSupplier live(long ticket, long window) {
        return () -> !closed && ticket == generation && window > 0 && host.window() == window;
    }

    /** Try an exact leading app name locally. Never type a search term or upload the app inventory. */
    public void openRequested(String task, BiConsumer<String,String> ready) {
        flush();
        waiting = null;
        long window = host.window();
        BooleanSupplier valid = live(generation, window);
        if (!touch || !valid.getAsBoolean()) { ready.accept("", null); return; }
        try {
            actions.execute(() -> {
                String target = "", error = null;
                long start = SystemClock.elapsedRealtime();
                try {
                    String pkg = device.appForTask(task);
                    if (pkg != null && valid.getAsBoolean()) {
                        target = pkg;
                        error = device.execute("launch_app", object("package", pkg), window, typing, valid,
                                q -> host.review(q, valid));
                    }
                } catch (Exception unavailable) { error = "app_unavailable"; }
                String app = target, outcome = error;
                if (!app.isEmpty()) host.action("打开应用", status(error), 1, SystemClock.elapsedRealtime() - start);
                main.post(() -> { if (!closed) ready.accept(app, outcome); });
            });
        } catch (RejectedExecutionException full) { ready.accept("", "queue_full"); }
    }

    public void accept(JSONObject event) {
        var updates = array(event, "updates");
        if (closed || updates.length() == 0) return;
        if (updates.length() > 1024) { host.end("动作批次超出限制，已停止。"); return; }
        long packet = ++batch, now = SystemClock.elapsedRealtime();
        for (int i = 0; i < updates.length(); i++) {
            var item = updates.optJSONObject(i);
            if (item == null) continue;
            String op = str(item, "op");
            if (!op.isEmpty() && !op.equalsIgnoreCase("ready")) continue;
            var cmd = item.optJSONObject("command");
            if (cmd == null) continue;
            String id = str(item, "command_id");
            if (id.isEmpty()) id = str(item, "id");
            if (id.isBlank() || id.length() > 192) continue;
            if (processed.size() >= 12000) { host.end("本次操控已达到动作上限。"); return; }
            if (!processed.add(id)) continue;
            String kind = str(cmd, "type").strip().toLowerCase(Locale.ROOT);
            if (kind.startsWith("computer.")) kind = kind.substring(9);
            if (kind.equals("hangup") || kind.equals("stop") || kind.equals("confirm.cancel")) {
                host.cancelReview();
                invalidate();
            }
            long screen = host.window();
            if (screen != pendingWindow || pendingGeneration != generation) {
                if (!pending.isEmpty()) flush();
                stroke.reset();
            } else if (pending.size() >= StrokeBatch.MAX_STEPS) flush();
            if (pending.isEmpty()) { pendingWindow = screen; pendingGeneration = generation; }
            long capture = item.isNull("input_video_capture_ntp_ms") ? 0 : item.optLong("input_video_capture_ntp_ms", -1);
            var step = new Step(id, kind, cmd, capture, now, packet);
            pending.add(step);
            stroke.append(step);
        }
        if (pending.isEmpty()) return;
        main.removeCallbacks(finishStroke);
        long left = stroke.remaining(SystemClock.elapsedRealtime());
        if (left > 0) main.postDelayed(finishStroke, left);
        else flush();
    }

    private void flush() {
        main.removeCallbacks(finishStroke);
        stroke.published();
        if (pending.isEmpty() || closed) return;
        long ticket = pendingGeneration, screen = pendingWindow;
        if (waiting != null && waiting.append(pending, ticket, screen)) {
            pending.clear();
            return;
        }
        var next = new StrokeBatch.Waiting(pending, ticket, screen);
        waiting = next;
        pending.clear();
        try { actions.execute(() -> run(next.take(), ticket, screen)); }
        catch (RejectedExecutionException full) {
            waiting = null;
            if (!closed) {
                acknowledge(next.take(), "queue_full");
                host.report("动作过密，已跳过新批次");
            }
        }
    }

    private void pause(long ms, long ticket) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + Math.min(3000, Math.max(0, ms));
        synchronized (delayLock) {
            while (!closed && ticket == generation) {
                long left = deadline - SystemClock.elapsedRealtime();
                if (left <= 0) return;
                delayLock.wait(left);
            }
        }
    }

    private boolean current(Step item) {
        if (SystemClock.elapsedRealtime() - item.queued() > 12000) return false;
        long capture = item.capture();
        if (capture == 0) return true;
        if (capture >= 3_000_000_000_000L) capture -= 2_208_988_800_000L;
        long now = System.currentTimeMillis();
        return capture >= since - 150 && capture >= now - 12000 && capture <= now + 2500;
    }

    private static String label(String kind) {
        return switch (kind) {
            case "click", "tap" -> "点按";
            case "drag" -> "拖动";
            case "pinch" -> "双指缩放";
            case "scroll", "fling" -> "滚动";
            case "text", "type" -> "文字输入";
            case "launch_app", "open_app" -> "打开应用";
            case "press", "key", "enter" -> "按键";
            case "move" -> "移动指针";
            case "release" -> "抬指";
            case "long_press" -> "长按";
            case "multi_touch", "multitouch" -> "多指手势";
            default -> "其他动作";
        };
    }

    public static String status(String error) {
        if (error == null) return "已完成";
        return switch (error) {
            case "app_unavailable" -> "应用未找到或存在同名";
            case "blocked" -> "目标应用受保护";
            case "view_only" -> "仅看屏，未允许触控";
            case "typing_disabled" -> "文字输入已关闭";
            case "user_declined" -> "未获同意";
            case "stale_frame", "cancelled" -> "画面已变化";
            case "unsupported_key", "unsupported_command" -> "不支持此操作";
            case "no_contact" -> "没有待结束的触点";
            case "input_rejected" -> "系统未确认操作";
            case "invalid_path" -> "笔画坐标无效";
            case "queue_full" -> "动作队列已满";
            default -> "操作未完成";
        };
    }

    private void acknowledge(List<Step> items, String error) {
        if (closed || items.isEmpty()) return;
        JSONArray results = new JSONArray();
        for (var item : items) results.put(object("command_id", item.id(), "timestamp", (double) System.currentTimeMillis(),
                "status", error == null ? "succeeded" : "failed", "code", error));
        host.send(object("type", "computer.command.results", "event_id", UUID.randomUUID().toString(),
                "results", results).toString());
    }

    private void run(List<Step> items, long ticket, long screen) {
        BooleanSupplier live = live(ticket, screen);
        for (int i = 0; i < items.size() && !closed;) {
            var step = items.get(i);
            String kind = step.kind();
            JSONObject cmd = step.command();
            int end = i + 1;
            if (kind.equals("drag") || kind.equals("move") && device.continuesStroke(screen)) {
                end = StrokeBatch.end(items, i);
                var parts = new JSONArray();
                for (int j = i; j < end; j++) parts.put(items.get(j).command());
                cmd = object("segments", parts, "continueStroke", StrokeBatch.keepDown(items, end));
            }
            List<Step> group = items.subList(i, end);
            i = end;
            String error;
            long start = SystemClock.elapsedRealtime();
            try {
                if (kind.equals("hangup")) { acknowledge(group, null); host.end("Skydive 服务端请求结束本次会话。"); return; }
                else if (kind.equals("confirm.cancel") || kind.equals("stop") || kind.equals("wait")) error = null;
                else if (step.batch() == skipPacket || !live.getAsBoolean()) error = "cancelled";
                else if (!group.stream().allMatch(this::current)) error = "stale_frame";
                else if (kind.equals("sleep")) {
                    pause(cmd.optLong("ms", 0), ticket);
                    error = live.getAsBoolean() ? null : "cancelled";
                } else if (!touch) error = "view_only";
                else if (kind.equals("confirm"))
                    error = host.review("服务请求确认 · 允许继续？", live) && live.getAsBoolean() ? null : "user_declined";
                else {
                    boolean text = kind.equals("text") || kind.equals("type") || kind.equals("enter") ||
                            (kind.equals("key") || kind.equals("press")) &&
                            cmd.optString("key", cmd.optString("name")).matches("(?i)enter|return");
                    BooleanSupplier permitted = () -> live.getAsBoolean() && (!text || typing);
                    if (text && !typing) error = "typing_disabled";
                    else {
                        boolean physical = !kind.equals("move") || cmd.has("segments");
                        if (physical) host.interaction(screen);
                        error = device.execute(kind, cmd, screen, typing, permitted, q -> host.review(q, permitted));
                        if (physical && error == null) host.interaction(screen);
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt(); return;
            } catch (Exception invalid) { error = kind.equals("drag") ? "invalid_path" : "input_failed"; }
            acknowledge(group, error);
            if (kind.equals("stop")) {
                host.action("服务端停止当前动作", "共享仍连接", 1, 0);
                host.report("动作已停，可继续任务");
            }
            if (step.batch() == skipPacket) continue;
            if (error != null) {
                device.cancelStroke();
                skipPacket = group.get(group.size()-1).batch();
                if (ticket == generation) host.report(status(error));
            } else if (kind.equals("pinch")) host.report("双指缩放已执行");
            if (error != null || !(kind.equals("move") || kind.equals("wait") || kind.equals("sleep") ||
                    kind.equals("release") || kind.equals("stop"))) {
                host.action(label(kind), status(error), group.size(), SystemClock.elapsedRealtime() - start);
            }
        }
    }
}
