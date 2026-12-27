package com.ai.codex.nativechat;

import com.ai.codex.nativechat.provider.ProviderDiscovery;
import com.ai.codex.nativechat.provider.ProviderProfiles;
import com.ai.codex.nativechat.provider.ProviderSecrets;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import com.ai.codex.R;
import java.util.function.Consumer;

/** Same-process, non-exported service keeps a turn alive through rotation and app switching. */
public final class NativeChatService extends Service implements NativeEngine.Output {
    private static volatile NativeChatService active;
    /** Return to the client that owns the phone task without starting the other frontend. */
    public static Class<? extends android.app.Activity> currentActivity() {
        return active == null ? com.ai.codex.CodexDesktopActivity.class : NativeChatActivity.class;
    }
    static final String OPEN = "com.ai.codex.nativechat.OPEN";
    private static final String EXIT = "com.ai.codex.nativechat.EXIT";
    private static final String CHANNEL = "native-chat";
    private static final int NOTIFICATION = 6021;

    interface Listener {
        void render(ChatSession.State state, String error, boolean closing);
        void exited();
    }
    final class Local extends Binder {
        NativeChatService service() { return NativeChatService.this; }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Local binder = new Local();
    private Listener listener;
    private NativeEngine engine;
    final TerminalSessions terminals = new TerminalSessions();
    private ChatSession.State state;
    // Saved only in the local service so rotation and task switches never serialize every draft into a Bundle.
    final java.util.Map<String, ChatScreen.Draft> drafts = new java.util.HashMap<>();
    private PowerManager.WakeLock wake;
    private String error = "", lastStatus = "";
    private boolean closing, destroyed;
    private final Runnable releaseIdle = () -> {
        if (listener == null && (state == null || !state.anyWorking())) exit();
    };

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "原生 Codex", NotificationManager.IMPORTANCE_LOW));
        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Codex:native-chat");
        wake.setReferenceCounted(false);
    }

    @Override public IBinder onBind(Intent intent) { return binder; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null || !OPEN.equals(intent.getAction())) {
            if (intent != null && EXIT.equals(intent.getAction())) exit();
            if (engine == null) stopSelfResult(id);
            return START_NOT_STICKY;
        }
        if (engine == null) {
            closing = false;
            error = "";
            state = null;
            engine = new NativeEngine(this, this);
            startForeground(NOTIFICATION, notification("正在连接本地后端"));
            engine.start();
            refresh();
        }
        return START_NOT_STICKY;
    }

    private Notification notification(String text) {
        lastStatus = text;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, NativeChatActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 0, new Intent(this, NativeChatService.class)
                .setAction(EXIT), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.codex_notification_icon)
                .setContentTitle("原生 Codex").setContentText(text).setContentIntent(open)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
                .setOngoing(true).setShowWhen(false)
                .addAction(new Notification.Action.Builder(null, "安全退出", stop).build()).build();
    }

    void attach(Listener next) {
        main.removeCallbacks(releaseIdle);
        listener = next;
        refresh();
    }

    void visible(Listener owner, boolean shown) {
        if (listener == owner && engine != null && !closing) engine.visible(shown);
    }

    void detach(Listener prior) {
        if (listener != prior) return;
        visible(prior, false);
        listener = null;
        main.postDelayed(releaseIdle, 5000);
    }

    void act(long selection, Consumer<ChatSession> action) {
        if (engine != null && !closing) engine.act(selection, action);
    }

    void batch(long selection, ChatSession.BatchAction action, java.util.List<ChatSession.ThreadInfo> items,
               ChatSession.BatchReply reply) {
        if (engine != null && !closing) engine.batch(selection, action, items, reply);
        else reply.complete(false, "当前连接不可用，请稍后重试");
    }

    void profile(long selection, ProviderProfiles.Action action, ProviderProfiles.Entry item,
                 ProviderSecrets input, Consumer<String> reply) {
        if (engine != null && !closing) engine.profile(selection, action, item, input, reply);
        else reply.accept("请重新连接后重试");
    }

    void discoverBps(ProviderProfiles.Entry old, ProviderSecrets input, Consumer<ProviderDiscovery.Result> reply) {
        if (engine != null && !closing) engine.discoverBps(old, input, reply);
        else reply.accept(new ProviderDiscovery.Result(java.util.List.of(), "请重新连接后重试"));
    }

    void discover(ProviderProfiles.Entry old, String endpoint, ProviderSecrets input, boolean manifest,
                  Consumer<ProviderDiscovery.Result> reply) {
        if (engine != null && !closing) engine.discover(old, endpoint, input, manifest, reply);
        else reply.accept(new ProviderDiscovery.Result(java.util.List.of(), "请重新连接后重试"));
    }

    void exit() {
        if (closing) return;
        closing = true;
        terminals.shutdown();
        refresh();
        if (engine == null) ended("");
        else engine.close();
    }

    @Override public void opening(com.ai.codex.termux.TermuxRuntime runtime) {
        if (!destroyed && !closing) {
            active = this;
            terminals.prepare(this, runtime);
        }
    }

    @Override public void changed(ChatSession.State next) {
        if (destroyed || closing) return;
        int count = next.activeCount(), waiting = next.waitingCount();
        boolean working = count > 0;
        boolean needsCpu = count > waiting;
        // An offscreen task may keep running for longer than one wake period with no visible changes.
        if (needsCpu && !wake.isHeld()) wake.acquire(30 * 60 * 1000L);
        if (!needsCpu && wake.isHeld()) wake.release();
        if (next.equals(state)) return;
        active = this;
        state = next;
        String text = waiting > 0 ? count + " 个任务中有 " + waiting + " 个待确认"
                : count > 1 || (working && !state.working()) ? count + " 个任务正在执行"
                : !state.retry().isEmpty() ? state.retry() : working ? "任务正在执行"
                : state.ready() ? "本地后端已连接" : "正在连接会话";
        if (!lastStatus.equals(text)) getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(text));
        refresh();
        if (!working && listener == null) {
            main.removeCallbacks(releaseIdle);
            main.postDelayed(releaseIdle, 5000);
        }
    }

    private void refresh() {
        if (listener != null) listener.render(state, error, closing);
    }

    @Override public void ended(String reason) {
        if (active == this) active = null;
        if (destroyed) return;
        main.removeCallbacks(releaseIdle);
        if (wake.isHeld()) wake.release();
        terminals.shutdown();
        engine = null;
        state = null;
        error = reason;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        if (closing || error.isEmpty()) {
            if (listener != null) listener.exited();
        } else refresh();
    }

    @Override public void onDestroy() {
        destroyed = true;
        terminals.shutdown();
        if (active == this) active = null;
        listener = null;
        main.removeCallbacksAndMessages(null);
        if (engine != null) engine.close();
        if (wake.isHeld()) wake.release();
        super.onDestroy();
    }
}
