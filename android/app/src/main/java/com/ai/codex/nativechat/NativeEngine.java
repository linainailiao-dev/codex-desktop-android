package com.ai.codex.nativechat;

import android.content.Context;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import com.ai.codex.CodexAndroidBridge;
import com.ai.codex.CodexDeviceFeatures;
import com.ai.codex.RuntimeLease;
import com.ai.codex.NativeStartup;
import com.ai.codex.phone.PhoneControl;
import com.ai.codex.picker.PickerStorage;
import com.ai.codex.termux.TermuxRuntime;
import java.io.File;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** One owned CLI process. Neither the desktop launcher nor its auth/installation routines run here. */
final class NativeEngine {
    interface Output {
        void opening();
        void changed(ChatSession.State state);
        void ended(String reason);
    }

    private final Context app;
    private final Output output;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1,
            task -> new Thread(task, "native-codex-state"));
    private final Semaphore capacity = new Semaphore(256);
    private final AtomicReference<ChatSession.State> latest = new AtomicReference<>();
    private RuntimeLease lease;
    private TermuxRuntime runtime;
    private ProviderStore store;
    private ModelSelectionStore selections;
    private long generation;
    private boolean monitoring, connecting;
    private AppServer server;
    private ChatWorkspace sessions;
    private boolean host, closing, scheduled, finished;
    private volatile boolean retired;

    NativeEngine(Context context, Output output) {
        app = context.getApplicationContext();
        this.output = output;
        worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    void start() {
        post(() -> {
            try {
                lease = NativeStartup.acquire(app);
                if (lease == null) {
                    finish("桌面版正在运行。请从桌面版通知中选择「安全退出」，再回来重试。");
                    return;
                }
                TermuxRuntime runtime = NativeStartup.prepare(app);
                main.post(() -> {
                    if (retired) return;
                    try {
                        output.opening();
                        PhoneControl control = PhoneControl.get(app);
                        post(() -> {
                            host = true;
                            CodexAndroidBridge.start(app);
                            control.startHost();
                            startProfiles(runtime);
                        });
                    } catch (RuntimeException e) { post(() -> finish("无法启动手机工具，请重新连接。")); }
                });
            } catch (Exception unavailable) {
                finish("无法准备本地环境。请使用完整包覆盖安装以初始化运行环境，或打开桌面版查看诊断。");
            }
        });
    }

    private void startProfiles(TermuxRuntime prepared) {
        runtime = prepared;
        store = new ProviderStore(app);
        selections = new ModelSelectionStore(app);
        ProviderProfiles.State profiles;
        try { profiles = store.load(); }
        catch (Exception unavailable) {
            profiles = ProviderProfiles.State.INITIAL.message("未能读取供应商列表，当前使用原有账号。原配置已保留。", true);
        }
        launch(profiles, null);
    }

    // Network I/O never occupies the engine queue that handles running turns.
    private final java.util.concurrent.ExecutorService discovery =
            java.util.concurrent.Executors.newSingleThreadExecutor(task -> new Thread(task, "channel-models"));

    void discover(ProviderProfiles.Entry old, String endpoint, ProviderSecrets input,
                  Consumer<ProviderDiscovery.Result> reply) {
        post(() -> {
            try {
                var secrets = store.resolve(old, endpoint, input);
                discovery.execute(() -> {
                    var result = ProviderDiscovery.fetch(endpoint, secrets.key(), secrets.headers());
                    main.post(() -> { if (!retired) reply.accept(result); });
                });
            } catch (Exception unavailable) {
                main.post(() -> reply.accept(new ProviderDiscovery.Result(java.util.List.of(),
                        "请检查渠道地址和密钥。更改地址后需重新输入密钥。")));
            }
        });
    }

    void profile(long selection, ProviderProfiles.Action action, ProviderProfiles.Entry entry,
                 ProviderSecrets credentials, ProviderProfiles.Choice choice, Consumer<String> reply) {
        post(() -> {
            if (closing || sessions == null || sessions.selection != selection) {
                main.post(() -> reply.accept("当前会话已变化，请重新选择"));
                return;
            }
            var prior = sessions.current.state();
            if (!prior.canSwitchProvider() || sessions.hasBackgroundWork()) {
                main.post(() -> reply.accept("请等待任务和登录操作结束后再试"));
                return;
            }
            try {
                var changed = store.update(action, entry, credentials, prior.account());
                selections.prune(prior.profiles().find(entry.id()), changed.find(entry.id()));
                // An inactive API can be edited without changing a chat's destination.
                if (!entry.id().equals(prior.profiles().active().id())
                        && changed.active().equals(prior.profiles().active())) {
                    sessions.profiles = changed;
                    publish();
                } else {
                    launch(changed, prior);
                    if (!finished && choice != null && sessions.profiles.active().id().equals(choice.channel()))
                        sessions.requestedModel = choice;
                }
                main.post(() -> reply.accept(""));
            } catch (Exception unavailable) {
                main.post(() -> reply.accept("无法保存，请检查密钥和账号状态"));
            }
        });
    }

    private void recoverProvider() {
        try {
            var fallback = store.selectOriginal().message("供应商启动失败，已返回原有账号。请检查配置或重新填写密钥。", true);
            launch(fallback, null);
        } catch (Exception unavailable) {
            finish("无法恢复原有账号，请重新连接。");
        }
    }

    private void launch(ProviderProfiles.State profiles, ChatSession.State prior) {
        long epoch = ++generation;
        long selection = sessions == null ? 0 : sessions.selection + 1;
        connecting = true;
        if (server != null) {
            server.close();
            server = null;
        }
        try {
            ProcessBuilder builder = new ProcessBuilder("/system/bin/linker64",
                    new File(runtime.prefix, "bin/codex").getPath(), "app-server", "--stdio",
                    "--enable", "step_model_switching");
            builder.directory(runtime.projects);
            var env = builder.environment();
            env.clear();
            env.putAll(runtime.environment());
            env.put("CODEX_TERMUX", "1");
            env.put("CODEX_TERMUX_WORKSPACE", runtime.projects.getPath());
            env.put("CODEX_TOOLS_DIR", new File(app.getFilesDir(), "codex-tools").getPath());
            if (Environment.isExternalStorageManager())
                env.put("CODEX_TERMUX_SHARED_STORAGE", Environment.getExternalStorageDirectory().getCanonicalPath());
            var secrets = profiles.api() ? store.resolve(profiles.active(), profiles.active().endpoint(), ProviderSecrets.KEEP)
                    : new ProviderSecrets("", java.util.Map.of());
            ProviderRuntime.configure(app, runtime, builder, profiles.active(), secrets.headers());
            if (profiles.api()) env.put(ProviderRuntime.KEY_ENV, secrets.key());
            Process process;
            try { process = builder.start(); }
            finally { env.clear(); }
            server = new AppServer(process, line -> enqueue(epoch, line), () -> post(() -> {
                if (epoch != generation) return;
                if (connecting && !closing && !profiles.active().primary()) recoverProvider();
                else finish("本地 Codex 已断开。请重新连接后检查历史记录。");
            }));
            var prefs = app.getSharedPreferences("native-chat", Context.MODE_PRIVATE);
            sessions = new ChatWorkspace(runtime.prefix.getPath(),
                    new ChatSession.Projects() {
                        public void viewed(ChatImage image) { ChatImageStrip.capture(app, image); }
                        public String selectedThread() {
                            String id = prefs.getString("selected-thread-id", "");
                            return id.isBlank() || id.length() > 256 ? "" : id;
                        }
                        public boolean saveSelectedThread(String id) {
                            return prefs.edit().putString("selected-thread-id", id.isEmpty() ? null : id).commit();
                        }
                        public java.util.List<String> pinnedThreads() {
                            var ids = new java.util.ArrayList<String>();
                            try {
                                var saved = new org.json.JSONArray(prefs.getString("pinned-thread-ids", "[]"));
                                for (int i = 0; i < saved.length(); i++) {
                                    String id = saved.optString(i, "");
                                    if (!id.isBlank() && id.length() <= 256) ids.add(id);
                                }
                            } catch (org.json.JSONException invalid) { return java.util.List.of(); }
                            return ids;
                        }
                        public boolean savePinnedThreads(java.util.List<String> ids) {
                            return prefs.edit().putString("pinned-thread-ids", new org.json.JSONArray(ids).toString()).commit();
                        }
                        public String check(String path) throws java.io.IOException {
                            return PickerStorage.paths(app, true).directory(path).getPath();
                        }
                        public String writable(String path) throws java.io.IOException {
                            String valid = check(path);
                            if (!new File(valid).canWrite()) throw new java.io.IOException("项目目录只读");
                            return valid;
                        }
                        public String create(String name) throws java.io.IOException {
                            return PickerStorage.createProject(app, name);
                        }
                    },
                    server::send, SystemClock::elapsedRealtime);
            sessions.selection = selection;
            sessions.selections = selections;
            sessions.profiles = profiles;
            sessions.models = ProviderProfiles.catalog(profiles.active(), java.util.List.of());
            sessions.current = new ChatSession(sessions, prior == null ? runtime.projects.getPath() : prior.cwd());
            if (profiles.error()) sessions.current.warn(profiles.notice());
            server.start();
            sessions.current.connect(prior);
            publish();
            if (monitoring) return;
            monitoring = true;
            worker.scheduleWithFixedDelay(() -> {
                if (finished || closing) return;
                try {
                    boolean changed = sessions.checkTimeouts();
                    if (sessions.checkProgress() || changed) publish();
                } catch (RuntimeException failure) {
                    finish("无法确认 Codex 的工作状态，请重新连接后检查历史记录。");
                }
            }, 1, 1, TimeUnit.SECONDS);
        } catch (Exception failure) {
            if (!profiles.active().primary()) recoverProvider();
            else finish("无法启动内嵌 Codex CLI。请检查安装完整性，或从桌面版重新初始化。");
        }
    }

    private void enqueue(long epoch, String line) {
        // Backpressure, including unusually large paginated replies, instead of an unbounded mailbox.
        int cost = Math.min(256, 1 + line.length() / 16384);
        capacity.acquireUninterruptibly(cost);
        try {
            worker.execute(() -> {
                try {
                    if (finished || epoch != generation) return;
                    sessions.receive(line);
                    if (closing && !sessions.working()) finish("");
                    else publish();
                } catch (Exception invalid) {
                    finish("本地 Codex 返回了无法识别的响应，请重新连接。");
                } finally { capacity.release(cost); }
            });
        } catch (RejectedExecutionException ended) { capacity.release(cost); }
    }

    void act(long selection, Consumer<ChatSession> action) {
        post(() -> {
            if (sessions == null || closing || sessions.selection != selection) return;
            action.accept(sessions.current);
            publish();
        });
    }

    private void publish() {
        if (scheduled || finished || closing) return;
        scheduled = true;
        // At most one snapshot per burst. Token arrival does not dictate view layout frequency.
        worker.schedule(() -> {
            scheduled = false;
            if (finished || closing) return;
            // Keep a channel/model selection alive through activity recreation and slow reconnects.
            if (sessions.requestedModel != null) {
                var current = sessions.current.state();
                if (current.settingsReady() && !current.settings().loading()
                        && (sessions.requestedModel.level().isEmpty() || !current.loadingModels())) {
                    var choice = sessions.requestedModel;
                    sessions.requestedModel = null;
                    sessions.current.applyChoice(choice);
                }
            }
            ChatSession.State next = sessions.current.state();
            if (next.phase() == ChatSession.Phase.FAILED && !sessions.hasBackgroundWork()) {
                if (connecting && !next.profiles().active().primary()) recoverProvider();
                else finish(next.message());
                return;
            }
            if (next.phase() != ChatSession.Phase.CONNECTING) connecting = false;
            // Slow layout or app switching must not build a backlog of old frames.
            if (latest.getAndSet(next) == null) main.post(() -> {
                ChatSession.State current = latest.getAndSet(null);
                if (!retired) output.changed(current);
            });
        }, 40, TimeUnit.MILLISECONDS);
    }

    private void post(Runnable work) {
        try {
            worker.execute(() -> {
                if (finished) return;
                try { work.run(); }
                catch (RuntimeException error) { finish("本地会话已中断，请重新连接。"); }
            });
        } catch (RejectedExecutionException ignored) { /* Already closed. */ }
    }

    void close() {
        post(() -> {
            if (closing) return;
            closing = true;
            if (sessions != null && sessions.working()) {
                sessions.stopAll();
                worker.schedule(() -> finish(""), 3, TimeUnit.SECONDS);
            } else finish("");
        });
    }

    private void finish(String reason) {
        if (finished) return;
        finished = true;
        retired = true;
        if (server != null) server.close();
        discovery.shutdownNow();
        worker.shutdown();
        main.post(() -> {
            try {
                if (host) {
                    PhoneControl.get(app).onEngineStopped();
                    CodexDeviceFeatures.turnOffTorch(app);
                }
            } finally {
                if (lease != null) lease.close();
                output.ended(closing ? "" : reason);
            }
        });
    }
}
