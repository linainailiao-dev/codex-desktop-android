package com.ai.codex.nativechat;

import com.ai.codex.nativechat.provider.ProviderProfiles;
import com.ai.codex.nativechat.skydive.FrameReceipt;
import com.ai.codex.nativechat.skydive.SkydiveCommands;
import com.ai.codex.nativechat.skydive.SkydiveEffort;
import com.ai.codex.nativechat.skydive.SkydiveLink;
import com.ai.codex.nativechat.skydive.SkydiveOptions;
import com.ai.codex.nativechat.skydive.SkydivePeer;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import com.ai.codex.R;
import com.ai.codex.phone.AppEntry;
import com.ai.codex.phone.a11y.SkydiveBar;
import com.ai.codex.phone.a11y.SkydiveDevice;
import java.lang.ref.WeakReference;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import static com.ai.codex.nativechat.transport.Protocol.*;

/** A single explicitly started share. No persisted projection grant, transcript or background reconnect. */
public final class SkydiveService extends Service implements SkydivePeer.Sink, SkydiveCommands.Host {
    private static final String CHANNEL = "codex-live-control";
    private static final int NOTICE = 6317;
    record Status(boolean active, boolean paused, boolean verified, boolean root, boolean voice, boolean touch,
                  long frames, long bytes, String message) {}
    private record Launch(String token, ProviderProfiles.Entry profile, Intent permission, boolean root,
                          boolean voice, boolean touch, boolean typing, String task, SkydiveOptions options,
                          WeakReference<Activity> from) {}
    private static Launch pending;
    private static volatile SkydiveService live;
    private static Status idle(String why) { return new Status(false, false, false, false, false, false, 0, 0, why); }
    private static volatile Status state = idle("尚未共享屏幕");
    static Status status() { return state; }
    static SkydiveOptions.Quality activeQuality() {
        if (live != null) return live.quality;
        return pending != null ? pending.options().quality() : null;
    }
    static SkydiveOptions.Size lastEncodedSize() { return live != null ? live.lastEncoded : null; }
    static boolean changingSize() { return live != null && live.resizing; }
    static boolean canResize() {
        return Build.VERSION.SDK_INT >= 31 && live != null && live.confirmed && !live.ended &&
                !live.resizing && !live.offline && live.peer != null;
    }
    static void changeQuality(SkydiveOptions.Quality next) {
        if (canResize()) live.resize(next);
    }
    static SkydiveEffort requestedEffort() {
        if (live != null && live.link != null) return live.link.requested;
        return pending != null ? pending.options().effort() : null;
    }
    static SkydiveOptions.Speed requestedSpeed() {
        if (live != null && live.link != null) return live.link.speed;
        return pending == null ? null : pending.options().speed();
    }
    static SkydiveOptions.Speed reportedSpeed() {
        return live != null && live.link != null ? live.link.reportedSpeed() : null;
    }
    static SkydiveEffort reportedEffort() {
        return live != null && live.link != null ? live.link.reported() : null;
    }
    // Main-thread, memory-only diagnostics. Never keep prompts, application names,
    // coordinates, screen content, server payloads or typed values.
    private static final java.util.ArrayDeque<String> recent = new java.util.ArrayDeque<>();
    static String recentActions() { return String.join("\n", recent); }
    static boolean typingEnabled() {
        return live != null && live.commands != null ? live.commands.typingEnabled()
                : pending != null && pending.touch() && pending.typing();
    }
    static void typingEnabled(boolean value) {
        if (live == null || live.commands == null || !live.touch || live.ended) return;
        live.commands.typingEnabled(value);
        live.log(value ? "已允许文字输入" : "已关闭文字输入");
    }
    private void log(String event) {
        if (recent.size() == 40) recent.removeFirst();
        recent.addLast((SystemClock.elapsedRealtime() - started) / 1000 + " 秒  ·  " + event);
    }
    @Override public void action(String label, String outcome, int count, long millis) {
        main.post(() -> {
            if (!ended) log(label + (count > 1 ? " × " + count : "") + "  ·  " + outcome + "  ·  " + millis + " ms");
        });
    }

    static boolean start(Activity activity, ProviderProfiles.Entry profile, Intent data,
                         boolean root, boolean voice, boolean touch, boolean typing, String task) {
        if (live != null || pending != null || profile.api() || data == null || (task.isBlank() && !voice)) return false;
        var key = UUID.randomUUID().toString();
        pending = new Launch(key, profile, data, root, voice, touch, typing, task,
                SkydiveOptions.read(activity), new WeakReference<>(activity));
        state = new Status(true, false, false, root, voice, touch, 0, 0, "正在启动屏幕共享");
        try {
            activity.startForegroundService(new Intent(activity, SkydiveService.class).setAction("open").putExtra("share", key));
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                if (pending != null && key.equals(pending.token())) {
                    pending = null;
                    state = idle("服务未能及时启动，请重试。");
                }
            }, 9500);
            return true;
        } catch (RuntimeException denied) {
            pending = null;
            state = idle("系统拒绝启动屏幕共享，请在应用前台重试。");
            return false;
        }
    }

    static void profileChanged(String id) {
        var service = live;
        if (service != null && !id.equals(service.profileId)) service.end("账号已切换，已结束屏幕共享。");
        if (pending != null && !id.equals(pending.profile().id())) {
            pending = null;
            state = idle("账号已切换，已取消启动。");
        }
    }
    static void control(String action) {
        if (live != null) live.handle(action);
        else if (pending != null && (action.equals("stop") || action.equals("exit") || action.equals("account"))) {
            pending = null;
            state = idle("已取消共享");
        }
    }
    static boolean canContinue() {
        return live != null && !live.ended && !live.goal.isEmpty() && live.nextInput.isEmpty();
    }
    static boolean type(String task) {
        if (live == null || live.ended || !live.confirmed || live.paused || live.checking || live.offline ||
                task.length() > 4000 || !live.nextInput.isEmpty()) return false;
        boolean resume = canContinue() && (task.isBlank() || task.equals("继续") || task.equals("继续任务"));
        if (!resume && task.isBlank()) return false;
        live.continuing = resume;
        live.nextInput = resume ? live.goal : task;
        live.routedApp = resume ? "" : null;
        live.flush();
        return true;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean queuedCheck = new AtomicBoolean();
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(
            r -> new Thread(r, "live-privacy"));
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) end("屏幕已关闭");
        }
    };
    private String token = "", profileId = "", phase = "正在启动", nextInput = "", note = "";
    private boolean root, voice, touch, registered, media, routing;
    private String routedApp, goal = "", lastBlock = "";
    private boolean continuing, resolving;
    private WeakReference<Activity> initialHost;
    private AppEntry initialApp;
    private long openingAt, offlineSince;
    private volatile boolean ended, paused, confirmed, checking, offline;
    private final FrameReceipt receipt = new FrameReceipt();
    private long started, frames, bytes, noteUntil, waitSince, lastReported;
    private int lastNotice = -1;
    private SkydiveOptions.Size displaySize, sourceSize, lastEncoded;
    private SkydiveOptions.Quality quality;
    private volatile boolean resizing;
    private SkydiveLink link;
    private SkydivePeer peer;
    private SkydiveDevice device;
    private SkydiveBar bar;
    private SkydiveCommands commands;
    private Prompt review;

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String key = intent == null ? null : intent.getStringExtra("share");
        if (live == this && token.equals(key)) {
            handle(intent.getAction());
            return START_NOT_STICKY;
        }
        var launch = pending;
        if (launch == null || !launch.token().equals(key) || !"open".equals(intent.getAction()) || ended || live != null) {
            if (live == null) stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        pending = null;
        token = key;
        profileId = launch.profile().id();
        root = launch.root(); voice = launch.voice(); touch = launch.touch();
        nextInput = launch.task();
        started = SystemClock.elapsedRealtime();
        live = this;
        recent.clear();
        log((root ? "Root" : "无障碍") + (touch ? " · 允许触控" : " · 仅看屏") +
                (launch.typing() ? " · 允许文字输入" : " · 文字输入关闭"));
        try {
            var nm = getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "手机操控 · 共享屏幕", NotificationManager.IMPORTANCE_LOW));
            int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION |
                    (voice ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0);
            startForeground(NOTICE, notification("正在建立实时连接"), types);
            if (Build.VERSION.SDK_INT >= 33)
                registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED);
            else registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
            registered = true;
            String reason = SkydiveDevice.unavailable(this, root);
            if (reason != null) { finish(reason); return START_NOT_STICKY; }
            displaySize = SkydiveOptions.Size.display(this);
            quality = launch.options().quality();
            sourceSize = quality.fit(displaySize);
            device = new SkydiveDevice(this, root, sourceSize.width(), sourceSize.height(), this::end, this::checkSoon);
            if (!device.acquire()) { finish("手机操控通道正忙，请稍后重试。"); return START_NOT_STICKY; }
            bar = new SkydiveBar(this, this::handle);
            bar.show();
            commands = new SkydiveCommands(this, device, touch, launch.typing());
            link = new SkydiveLink(this, launch.profile(), launch.options());
            log("请求速度 · " + link.speed.label + " · " + link.speed.model);
            log("请求思考强度 · " + link.requested.label());
            log("屏幕采集 · " + quality.label + " · " + sourceSize.label());
            peer = new SkydivePeer(this, link, sourceSize, voice, this);
            peer.start(launch.permission());
            watchdog.scheduleWithFixedDelay(this::check, 120, 385, TimeUnit.MILLISECONDS);
            main.post(tick);
            var activity = launch.from().get();
            if (touch && device.hasLaunchRequest(nextInput) && activity instanceof NativeChatActivity) {
                // Resolve only the exact app the user just named. Keep the host in front
                // until the service accepts the session, avoiding a background launch.
                initialHost = launch.from();
                resolving = true;
                String typed = nextInput;
                watchdog.execute(() -> {
                    AppEntry result;
                    try { result = device.initialTarget(typed); }
                    catch (Exception unavailable) { result = null; }
                    final AppEntry entry = result;
                    main.post(() -> {
                        if (ended || initialHost == null) return;
                        initialApp = entry;
                        resolving = false;
                        sync();
                    });
                });
            } else if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
                activity.moveTaskToBack(true);
            }
        } catch (RuntimeException | LinkageError failed) {
            finish("无法创建共享服务或控制悬浮条，请检查屏幕、悬浮窗和麦克风权限。");
        }
        return START_NOT_STICKY;
    }

    private PendingIntent operation(String action) {
        return PendingIntent.getService(this, token.hashCode(), new Intent(this, SkydiveService.class)
                .setAction(action).putExtra("share", token), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
    private Notification notification(String line) {
        var open = PendingIntent.getActivity(this, NOTICE, new Intent(this, NativeChatActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE);
        var builder = new Notification.Builder(this, CHANNEL);
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return builder.setSmallIcon(R.drawable.codex_notification_icon)
                .setContentTitle("Skydive · " + (root ? "Root" : "无障碍") + (voice ? " · 语音" : ""))
                .setContentText(line).setVisibility(Notification.VISIBILITY_PRIVATE).setOngoing(true)
                .setOnlyAlertOnce(true).setShowWhen(false).setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, paused ? "继续" : "暂停",
                        operation(paused ? "resume" : "pause")).build())
                .addAction(new Notification.Action.Builder(null, "停止共享", operation("stop")).build()).build();
    }

    // Revocation is immediate. Only the following window inspection is coalesced, off the UI thread.
    private void checkSoon() {
        if (ended || paused || checking || offline || resizing || !queuedCheck.compareAndSet(false, true)) return;
        try {
            watchdog.schedule(() -> {
                queuedCheck.set(false);
                check();
            }, 32L, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException closed) { queuedCheck.set(false); }
    }

    private void check() {
        if (ended) return;
        try {
            String reason = device.haltReason();
            if (reason == null && voice && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) reason = "麦克风权限已收回";
            if (reason != null) { end(reason); return; }
            if (!paused && !checking && !offline && !resizing) {
                device.refresh();
                main.post(this::sync);
            }
        } catch (Exception failure) { end("无法确认屏幕状态，已停止共享。"); }
    }
    private void startFromPanel() {
        if (!confirmed || initialHost == null || resolving || paused || checking || offline) return;
        Activity activity = initialHost.get();
        AppEntry entry = initialApp;
        initialHost = null;
        initialApp = null;
        if (!(activity instanceof NativeChatActivity host) || !host.sharingPanelFocused()) return;
        if (entry != null && device.openFromPanel(host, entry)) {
            routedApp = entry.getPackageName();
            openingAt = SystemClock.elapsedRealtime();
            log("已请求从前台打开目标应用");
        } else {
            activity.moveTaskToBack(true);
        }
    }

    @Override public void interrupted(boolean missing) {
        main.post(() -> {
            if (ended || offline == missing) return;
            offline = missing;
            offlineSince = missing ? SystemClock.elapsedRealtime() : 0;
            device.revoke();
            commands.invalidate();
            dismiss(false);
            log(missing ? "网络暂时中断，保留当前任务" : "原连接已恢复，等待新画面");
            sync();
            if (!missing) checkSoon();
        });
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (ended) return;
            long now = SystemClock.elapsedRealtime();
            if (offline && now - offlineSince > 20000L) { finish("网络中断超过 20 秒，已结束共享。"); return; }
            if (!confirmed && now - started > 55000) { finish("Skydive 未确认会话，请检查账号权限和网络。"); return; }
            if (media && confirmed && receipt.ready() < 0 && now - waitSince > 30000) {
                finish("已连接，但未检测到视频传输。请检查共享范围并重试。"); return;
            }
            if (media && confirmed && lastReported > 0 && now - lastReported > 20000 && now - waitSince > 20000) {
                finish("无法确认视频传输状态，已停止共享。"); return;
            }
            // A slow guard must still revoke media independently of its worker.
            // Normal updates arrive from the guard, commands and RTC callbacks.
            if (media && (!permitsFrame() || receipt.target() != device.visibleEpoch())) sync();
            main.postDelayed(this, 500L);
        }
    };

    // A change of capture size must not carry any cursor, approval or queued input
    // into the new pixel grid. The same MediaProjection and WebRTC session stay alive.
    private void resize(SkydiveOptions.Quality next) {
        var target = next.fit(displaySize);
        quality = next;
        if (target.equals(sourceSize)) return;
        resizing = true;
        receipt.track(-1, frames);
        commands.invalidate();
        dismiss(false);
        device.revoke();
        lastEncoded = null;
        sourceSize = target;
        sync();
        peer.resize(target, () -> main.post(() -> {
            if (ended || sourceSize != target) return;
            device.updateVideoSize(target.width(), target.height());
            waitSince = SystemClock.elapsedRealtime();
            resizing = false;
            log("切换采集尺寸 · " + next.label + " · " + target.label());
            sync();
            checkSoon();
        }));
    }

    private void sync() {
        if (ended || peer == null) return;
        if (bar != null) device.setBarWindowId(bar.windowId());
        startFromPanel();
        long epoch = confirmed ? frameEpoch() : -1;
        boolean allowed = epoch > 0;
        boolean transition = receipt.track(epoch, frames);
        if (allowed != media) {
            media = allowed;
            waitSince = SystemClock.elapsedRealtime();
            peer.media(media);
            if (!media) { commands.invalidate(); dismiss(false); }
        } else if (media && transition) {
            waitSince = SystemClock.elapsedRealtime();
            commands.invalidate();
            dismiss(false);
            peer.requestSurface(epoch);
        }
        flush();
        refresh();
    }

    @Override public boolean permitsFrame() {
        return !ended && !paused && !checking && !offline && !resizing && device != null && device.visibleEpoch() > 0;
    }
    @Override public long window() {
        long epoch = receipt.ready();
        return confirmed && permitsFrame() && epoch == device.visibleEpoch() &&
                !peer.blackFrame(epoch) ? epoch : -1;
    }

    private void refresh() {
        if (ended) return;
        boolean flowing = window() > 0;
        boolean black = media && peer != null && peer.blackFrame(device.visibleEpoch());
        String line = paused ? "共享已暂停" : offline ? "网络中断，正在恢复" :
                resizing ? "正在调整分辨率" : checking ? "服务正在检查安全性" : !confirmed ? phase :
                !media ? device.holdMessage() : black ? "画面近黑，检查录屏或切换应用" : !flowing ? "等待视频发出" :
                SystemClock.elapsedRealtime() < noteUntil ? note : "正在传输 · " + frames + " 帧";
        state = new Status(true, paused, flowing, root, voice, touch, frames, bytes, line);
        if (bar != null) bar.render((root ? "Root" : "无障碍") + (voice && media ? " · 麦克风" : " · Skydive") +
                "\n" + line, paused, review == null ? null : review.question);
        int kind = paused ? 1 : checking ? 2 : !confirmed ? 3 : !media ? 4 : !flowing ? 5 : 6;
        if ((!media || black) && confirmed && !paused && !checking) kind = 10 + line.hashCode();
        if (confirmed && !paused && !checking && !offline && !resizing && !media) {
            if (!line.equals(lastBlock)) { log("暂缓操作 · " + line); lastBlock = line; }
        } else if (flowing && !lastBlock.isEmpty()) {
            log("画面已恢复");
            lastBlock = "";
        }
        if (kind != lastNotice) {
            lastNotice = kind;
            try { getSystemService(NotificationManager.class).notify(NOTICE, notification(
                    flowing ? "正在共享屏幕" + (touch ? " · 允许触控" : " · 仅看屏") : line)); }
            catch (RuntimeException ignored) { /* The stop bar remains available. */ }
        }
    }

    private void handle(String action) {
        if (ended || action == null) return;
        switch (action) {
            case "stop" -> finish("已手动结束屏幕共享。");
            case "exit" -> finish("已退出 Codex，屏幕共享结束。");
            case "account" -> finish("登录账号或工作区已变化，已结束共享。");
            case "allow", "deny" -> dismiss("allow".equals(action));
            case "pause", "resume" -> {
                boolean next = action.equals("pause");
                if (next == paused) return;
                paused = next;
                device.revoke();
                commands.invalidate();
                dismiss(false);
                if (paused && confirmed) peer.send(object("type", "audio_clear").toString());
                sync();
                if (!paused) checkSoon();
            }
        }
    }
    private void flush() {
        if (ended || routing || initialHost != null || nextInput.isBlank() || window() < 0) return;
        if (openingAt > 0) {
            if (!device.isTargetVisible(routedApp) && SystemClock.elapsedRealtime() - openingAt < 3800L) return;
            log(device.isTargetVisible(routedApp) ? "已确认目标应用在前台" : "未确认启动，保留原指令");
            openingAt = 0;
        }
        if (touch && routedApp == null) {
            routing = true;
            commands.openRequested(nextInput, (pkg, issue) -> {
                if (ended) return;
                routing = false;
                routedApp = issue == null ? pkg : "";
                if ("user_declined".equals(issue) || "blocked".equals(issue)) {
                    nextInput = "";
                    report(SkydiveCommands.status(issue));
                    return;
                }
                // A launch invalidates the desktop frame. Wait for video from the
                // destination before the service receives any follow-up instruction.
                flush();
            });
            return;
        }
        boolean opened = routedApp != null && !routedApp.isEmpty() && device.isTargetVisible(routedApp);
        String context = opened
                ? "（手机端已打开用户指定的应用，请在当前画面继续后续步骤，不要重复搜索应用。）\n" : "";
        if (continuing) {
            context = "请根据当前画面继续上次未完成的任务。先检查进度，不重复已完成的操作。如果已经完成，请说明结果。上次任务如下。\n";
        } else {
            goal = nextInput;
        }
        peer.send(SkydiveCommands.typed(context + nextInput));
        nextInput = "";
        routedApp = null;
        log(continuing ? "已按用户要求继续当前任务" : opened ? "已在目标应用发送指令" : "已发送指令");
        continuing = false;
        report("已发送指令");
    }

    @Override public void progress(String line) { main.post(() -> { phase = line; refresh(); }); }
    @Override public void sent(long count, long total, long observed,
                               SkydiveOptions.Size source, SkydiveOptions.Size encoded) {
        main.post(() -> {
            if (ended || resizing || source != sourceSize) return;
            lastReported = SystemClock.elapsedRealtime();
            long previousFrames = frames;
            if (media && receipt.target() != frameEpoch()) sync();
            frames = count;
            bytes = total;
            long epoch = frameEpoch();
            if (media && receipt.matches(epoch, observed, peer.capturedEpoch(), count, total)) {
                if (encoded != null && count > previousFrames && !encoded.equals(lastEncoded)) {
                    lastEncoded = encoded;
                    log("实际发送尺寸 · " + encoded.label());
                    if (device.updateVideoSize(encoded.width(), encoded.height())) {
                        receipt.track(-1, frames);
                        waitSince = lastReported;
                        commands.invalidate();
                        dismiss(false);
                        checkSoon();
                        refresh();
                        return;
                    }
                }
                receipt.confirm(epoch);
                flush();
            }
            refresh();
        });
    }

    @Override public void interaction(long epoch) {
        if (epoch > 0 && epoch == window()) peer.interaction();
    }

    @Override public boolean needsReceipt(long epoch) {
        return epoch > 0 && receipt.ready() != epoch && frameEpoch() == epoch;
    }

    @Override public long frameEpoch() { return permitsFrame() ? device.visibleEpoch() : -1; }
    @Override public void incoming(String data) {
        try {
            var event = new JSONObject(data);
            main.post(() -> receive(event));
        } catch (org.json.JSONException malformed) { /* Non-event packets cannot execute actions. */ }
    }
    private void receive(JSONObject event) {
        if (ended) return;
        switch (str(event, "type")) {
            case "session.created", "session.updated" -> {
                boolean created = "session.created".equals(str(event, "type"));
                var prior = link.reported();
                var priorSpeed = link.reportedSpeed();
                link.observeSession(event.optJSONObject("session"));
                var level = link.reported();
                if (level != null && (created || level != prior)) log("服务端返回思考强度 · " + level.label());
                var speed = link.reportedSpeed();
                if (speed != null && (created || speed != priorSpeed)) log("服务端返回速度 · " + speed.label + " · " + speed.model);
                if (created) confirmed = true;
                sync();
            }
            case "input.accepted" -> { log("服务已接收指令"); report("服务已接收指令"); }
            case "audio_clear" -> peer.clearPlayback();
            case "computer.commands" -> { if (confirmed) commands.accept(event); }
            case "computer.safety.started" -> { checking = true; sync(); }
            case "computer.safety.finished" -> {
                checking = false;
                String result = str(event, "outcome");
                if (result.equalsIgnoreCase("blocked") || result.equalsIgnoreCase("denied")) {
                    handle("pause");
                    report("服务端安全检查未通过");
                } else sync();
            }
            case "error", "session.error" -> finish("Skydive 服务返回错误，已停止共享。请核对账号权限和可用额度。");
            case "session.closed", "closed" -> finish("服务端已结束本次会话。");
        }
    }
    private static final class Prompt {
        final String question;
        final CountDownLatch wait = new CountDownLatch(1);
        volatile boolean approved;
        Prompt(String question) { this.question = question; }
    }
    @Override public boolean review(String text, BooleanSupplier valid) {
        var prompt = new Prompt(text);
        main.post(() -> {
            if (ended || !valid.getAsBoolean() || review != null) { prompt.wait.countDown(); return; }
            review = prompt;
            refresh();
        });
        try { return prompt.wait.await(20, TimeUnit.SECONDS) && prompt.approved && valid.getAsBoolean(); }
        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); return false; }
        finally { main.post(() -> { if (review == prompt) dismiss(false); }); }
    }
    private void dismiss(boolean allow) {
        if (review == null) return;
        review.approved = allow;
        review.wait.countDown();
        review = null;
        refresh();
    }
    @Override public void cancelReview() { main.post(() -> dismiss(false)); }
    @Override public void send(String value) { if (!ended) peer.send(value); }
    @Override public void report(String value) {
        main.post(() -> { note = value; noteUntil = SystemClock.elapsedRealtime() + 3200; refresh(); });
    }
    @Override public void failed(String reason) { end(reason); }
    @Override public void end(String reason) {
        if (Looper.myLooper() == Looper.getMainLooper()) finish(reason);
        else main.post(() -> finish(reason));
    }
    private void finish(String reason) {
        if (ended) return;
        ended = true;
        main.removeCallbacks(tick);
        dismiss(false);
        if (device != null) device.revoke();
        if (commands != null) commands.close();
        watchdog.shutdownNow();
        if (peer != null) peer.close();
        if (bar != null) bar.hide();
        if (device != null) device.release();
        if (registered) { unregisterReceiver(screenOff); registered = false; }
        if (live == this) {
            live = null;
            log("共享结束 · 已发送 " + frames + " 帧");
            log("结束原因 · " + reason);
            state = new Status(false, false, false, root, false, false, frames, bytes, reason);
            if (!NativeChatActivity.isVisible()) {
                try { android.widget.Toast.makeText(this, reason, android.widget.Toast.LENGTH_LONG).show(); }
                catch (RuntimeException ignored) { /* Also shown on the control page. */ }
            }
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
        goal = nextInput = "";
        initialApp = null;
        initialHost = null;
    }
    @Override public void onTaskRemoved(Intent intent) { finish("已关闭应用。"); }
    @Override public void onDestroy() { finish("共享服务已停止。"); super.onDestroy(); }
}
