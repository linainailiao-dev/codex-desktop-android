package com.ai.codex.nativechat;

import com.ai.codex.nativechat.files.ChatImage;
import com.ai.codex.nativechat.provider.BpsBridge;
import com.ai.codex.nativechat.provider.BpsClient;
import com.ai.codex.nativechat.provider.BpsGrant;
import com.ai.codex.nativechat.provider.ModelSelectionStore;
import com.ai.codex.nativechat.provider.ProviderDiscovery;
import com.ai.codex.nativechat.provider.ProviderHttp;
import com.ai.codex.nativechat.provider.ProviderProfiles;
import com.ai.codex.nativechat.provider.ProviderRuntime;
import com.ai.codex.nativechat.provider.ProviderSecrets;
import com.ai.codex.nativechat.provider.ProviderStore;
import com.ai.codex.nativechat.timeline.Timeline;
import com.ai.codex.nativechat.transport.AppServer;
import com.ai.codex.nativechat.usage.Sub2Usage;
import com.ai.codex.nativechat.usage.UsageStore;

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
import com.ai.codex.scheduling.DeadlineAlarm;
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
        void opening(TermuxRuntime runtime);
        void changed(ChatSession.State state);
        void ended(String reason);
    }

    private final Context app;
    private final Output output;
    private final CommandTracker edits;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1,
            task -> new Thread(task, "native-codex-state"));
    private final Semaphore capacity = new Semaphore(256);
    private final AtomicReference<ChatSession.State> latest = new AtomicReference<>();
    private RuntimeLease lease;
    private TermuxRuntime runtime;
    private ProviderStore store;
    private ModelSelectionStore selections;
    private volatile long generation;
    private final DeadlineAlarm alarm = new DeadlineAlarm(worker, SystemClock::elapsedRealtime, this::checkDeadlines);
    private boolean visible = true, connecting;
    private AppServer server;
    private BpsBridge direct;
    private ChatWorkspace sessions;
    private boolean host, closing, scheduled, finished;
    private volatile boolean retired;

    NativeEngine(Context context, Output output) {
        app = context.getApplicationContext();
        this.output = output;
        edits = new CommandTracker(app, result -> post(() -> {
            result.run();
            publish();
        }));
        worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        worker.setRemoveOnCancelPolicy(true);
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
                        output.opening(runtime);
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
        UsageStore.get(app).start(runtime.codexHome, () -> post(() -> {
            if (!closing && sessions != null && sessions.current != null) {
                sessions.usageImported();
                publish();
            }
        }));
    }

    // Network I/O never occupies the engine queue that handles running turns.
    private final java.util.concurrent.ExecutorService discovery =
            java.util.concurrent.Executors.newFixedThreadPool(2, task -> new Thread(task, "provider-requests"));

    void discoverBps(ProviderProfiles.Entry old, ProviderSecrets input, Consumer<ProviderDiscovery.Result> reply) {
        post(() -> {
            try {
                var grant = store.grant(old, input);
                discovery.execute(() -> {
                    var result = BpsClient.discover(grant);
                    main.post(() -> { if (!retired) reply.accept(result); });
                });
            } catch (Exception unavailable) {
                String hint = unavailable instanceof BpsGrant.Problem problem ? problem.getMessage() : BpsGrant.NEED;
                main.post(() -> reply.accept(new ProviderDiscovery.Result(java.util.List.of(), hint)));
            }
        });
    }

    void discover(ProviderProfiles.Entry old, String endpoint, ProviderSecrets input, boolean manifest,
                  Consumer<ProviderDiscovery.Result> reply) {
        post(() -> {
            try {
                var secrets = store.resolve(old, endpoint, input);
                discovery.execute(() -> {
                    var result = ProviderDiscovery.fetch(endpoint, secrets.key(), secrets.headers(), manifest);
                    main.post(() -> { if (!retired) reply.accept(result); });
                });
            } catch (Exception unavailable) {
                main.post(() -> reply.accept(new ProviderDiscovery.Result(java.util.List.of(),
                        "请检查渠道地址和密钥。更改地址后需重新输入密钥。")));
            }
        });
    }

    private void readSub2(long epoch, ProviderProfiles.Entry entry, Consumer<Sub2Usage> reply) {
        if (closing || epoch != generation || !entry.sub2api()) return;
        try {
            var secrets = store.resolve(entry, entry.endpoint(), ProviderSecrets.KEEP);
            discovery.execute(() -> {
                if (retired || epoch != generation) return;
                var response = ProviderHttp.get(ProviderHttp.Route.USAGE, entry.endpoint(), secrets.key(), secrets.headers());
                var result = response.error().isEmpty()
                        ? Sub2Usage.parse(entry.id(), response.body(), secrets.key())
                        : Sub2Usage.failure(entry.id(), response.error());
                post(() -> {
                    if (closing || epoch != generation) return;
                    reply.accept(result);
                    publish();
                });
            });
        } catch (Exception unavailable) {
            reply.accept(Sub2Usage.failure(entry.id(), "无法读取此渠道的密钥，请在供应商设置中重新填写"));
        }
    }

    void profile(long selection, ProviderProfiles.Action action, ProviderProfiles.Entry entry,
                 ProviderSecrets credentials, Consumer<String> reply) {
        post(() -> {
            if (closing || sessions == null || sessions.selection != selection) {
                main.post(() -> reply.accept("当前会话已变化，请重新选择"));
                return;
            }
            var prior = sessions.current.state();
            boolean mayRestart = prior.canSwitchProvider() && !sessions.hasBackgroundWork();
            if (!prior.canEditCatalog()) {
                main.post(() -> reply.accept("请等待连接或登录操作完成后重试"));
                return;
            }
            if (!mayRestart && (action == ProviderProfiles.Action.USE || action == ProviderProfiles.Action.REMOVE
                    || action == ProviderProfiles.Action.SAVE && prior.profiles().active().id().equals(entry.id()))) {
                main.post(() -> reply.accept("任务运行中可添加模型，切换或修改当前连接请等待任务结束"));
                return;
            }
            try {
                var changed = store.update(action, entry, credentials, mayRestart);
                if (action != ProviderProfiles.Action.REMOVE)
                    selections.prune(prior.profiles().find(entry.id()), changed.find(entry.id()));
                // Editing or removing an inactive profile must not restart the current CLI.
                if (!entry.id().equals(prior.profiles().active().id())
                        && changed.active().equals(prior.profiles().active())) {
                    sessions.profiles = finishRemovals(changed);
                    publish();
                } else if (action == ProviderProfiles.Action.SAVE_MODEL || action == ProviderProfiles.Action.ADD_MODELS) {
                    if (action == ProviderProfiles.Action.ADD_MODELS && direct != null)
                        direct.updateModels(changed.active().modelIds());
                    var resume = sessions.current.updateModelSettings(changed, prior, mayRestart);
                    if (resume != null) launch(changed, prior, resume);
                    else publish();
                } else if (mayRestart) launch(changed, prior);
                // Publish edits before returning to the provider list so it cannot show stale values.
                if (!finished) deliver(sessions.current.state());
                main.post(() -> reply.accept(""));
            } catch (Exception unavailable) {
                String hint = action == ProviderProfiles.Action.REMOVE ? "删除失败，请重新打开账号列表后重试"
                        : unavailable instanceof BpsGrant.Problem error ? error.getMessage() : "无法保存，请检查密钥和账号状态";
                main.post(() -> reply.accept(hint));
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

    private ProviderProfiles.State finishRemovals(ProviderProfiles.State profiles) {
        return store.finishRemovals(selections) ? profiles
                : profiles.message("账号已从列表移除，部分本机数据清理失败。下次启动时会重试。", true);
    }

    private void launch(ProviderProfiles.State target, ChatSession.State prior) { launch(target, prior, null); }

    private void launch(ProviderProfiles.State target, ChatSession.State prior, ProviderProfiles.Choice resume) {
        alarm.cancel();
        edits.reset();
        long epoch = ++generation;
        if (direct != null) { direct.close(); direct = null; }
        long selection = sessions == null ? 0 : sessions.selection + 1;
        connecting = true;
        if (server != null) {
            server.close();
            server = null;
        }
        var profiles = finishRemovals(target);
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
            var entry = profiles.active();
            if (entry.direct()) direct = new BpsBridge(store.grant(entry, ProviderSecrets.KEEP), entry.modelIds());
            var secrets = entry.keyed() ? store.resolve(entry, entry.endpoint(), ProviderSecrets.KEEP)
                    : new ProviderSecrets("", java.util.Map.of());
            ProviderRuntime.configure(app, runtime, builder, entry, secrets.headers(), direct);
            if (entry.api()) env.put(ProviderRuntime.KEY_ENV, entry.direct() ? direct.localKey() : secrets.key());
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
                        public Timeline.Edits edits() { return edits; }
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
            sessions.archive = UsageStore.get(app);
            sessions.profiles = profiles;
            var active = profiles.active();
            if (active.sub2api()) sessions.account.gateway(active.id(), reply -> readSub2(epoch, active, reply));
            sessions.models = ProviderProfiles.catalog(profiles.active(), java.util.List.of());
            sessions.current = new ChatSession(sessions, prior == null ? runtime.projects.getPath() : prior.cwd());
            if (profiles.error()) sessions.current.warn(profiles.notice());
            server.start();
            sessions.current.connect(prior, resume);
            publish();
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
                    boolean changed = sessions.receive(line, visible);
                    if (closing && !sessions.working()) finish("");
                    else if (changed) publish();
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

    void batch(long selection, ChatSession.BatchAction action, java.util.List<ChatSession.ThreadInfo> items,
               ChatSession.BatchReply reply) {
        post(() -> {
            if (sessions == null || closing || selection != sessions.selection) {
                main.post(() -> reply.complete(false, "当前会话已切换，请核对勾选后重试"));
                return;
            }
            var current = sessions.current;
            ChatSession.BatchReply done = (success, text) -> {
                // Deleting the open thread changes selection. Check the owner, not the original generation.
                if (!closing && current == sessions.current) deliver(current.state());
                main.post(() -> reply.complete(success, text));
            };
            if (action == ChatSession.BatchAction.DELETE) current.deleteMany(items, done);
            else current.pinMany(items, action == ChatSession.BatchAction.PIN, done);
            publish();
        });
    }

    void visible(boolean shown) {
        post(() -> {
            if (visible == shown || closing) return;
            visible = shown;
            if (sessions == null || sessions.current == null) return;
            if (shown) publish();
            else {
                alarm.cancel();
                alarm.arm(sessions.nextDeadline(false));
            }
        });
    }

    private void checkDeadlines() {
        if (finished || closing) return;
        try {
            boolean changed = sessions.checkTimeouts();
            if (sessions.checkProgress() || changed) publish();
            else alarm.arm(sessions.nextDeadline(visible));
        } catch (RuntimeException failure) {
            finish("无法确认 Codex 的工作状态，请重新连接后检查历史记录。");
        }
    }

    private void publish() {
        if (scheduled || finished || closing) return;
        scheduled = true;
        // At most one snapshot per burst. Token arrival does not dictate view layout frequency.
        worker.schedule(this::publishState, 40, TimeUnit.MILLISECONDS);
    }

    private void publishState() {
        scheduled = false;
        if (finished || closing) return;
        try {
            ChatSession.State next = sessions.current.state();
            if (next.phase() == ChatSession.Phase.FAILED && !sessions.hasBackgroundWork()) {
                if (connecting && !next.profiles().active().primary()) recoverProvider();
                else finish(next.message());
                return;
            }
            if (next.phase() != ChatSession.Phase.CONNECTING) connecting = false;
            alarm.arm(sessions.nextDeadline(visible));
            deliver(next);
        } catch (RuntimeException invalidState) {
            // Scheduled executors silently capture callback failures. Do not strand a live task.
            finish("无法读取本地会话状态，请重新连接后检查历史记录。");
        }
    }

    private void deliver(ChatSession.State next) {
        // Slow layout or app switching must not build a backlog of old frames.
        if (latest.getAndSet(next) == null) main.post(() -> {
            ChatSession.State current = latest.getAndSet(null);
            if (!retired) output.changed(current);
        });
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
            alarm.cancel();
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
        alarm.cancel();
        if (server != null) server.close();
        if (direct != null) { direct.close(); direct = null; }
        edits.close();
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
