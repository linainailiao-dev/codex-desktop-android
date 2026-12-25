package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.Protocol.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** All mutations run on a single background executor. Only snapshots cross into Android views. */
final class ChatSession {
    enum Phase { CONNECTING, READY, OPENING, EDITING, SENDING, RUNNING, STOPPING, FAILED }
    record ThreadInfo(String id, String title, String cwd, long time, String projectId, boolean pinned, boolean branch) {
        ThreadInfo(String id, String title, String cwd, long time, String projectId) {
            this(id, title, cwd, time, projectId, false, false);
        }
        ThreadInfo pin(boolean enabled) {
            return pinned == enabled ? this : new ThreadInfo(id, title, cwd, time, projectId, enabled, branch);
        }
        ThreadInfo rename(String name) { return new ThreadInfo(id, name, cwd, time, projectId, pinned, branch); }
    }
    record Model(String id, String name, List<String> efforts, String defaultEffort, boolean preferred, String fastTier) {
        Model(String id, String name, List<String> efforts, String defaultEffort, boolean preferred) {
            this(id, name, efforts, defaultEffort, preferred, "");
        }
        String defaultLevel() {
            if (efforts.contains(defaultEffort)) return defaultEffort;
            return efforts.isEmpty() ? "" : efforts.get(0);
        }

        String level(String preferredLevel) {
            return efforts.contains(preferredLevel) ? preferredLevel : defaultLevel();
        }

        static String fastTier(JSONObject row) {
            JSONArray tiers = array(row, "serviceTiers");
            for (int i = 0; i < tiers.length(); i++) {
                var tier = tiers.optJSONObject(i);
                String id = str(tier, "id");
                if (isFast(id) || (str(tier, "name").equalsIgnoreCase("Fast")
                        && id.matches("[a-zA-Z0-9_-]{1,64}") && !id.equals("default"))) return id;
            }
            JSONArray legacy = array(row, "additionalSpeedTiers");
            for (int i = 0; i < legacy.length(); i++)
                if (isFast(legacy.optString(i))) return "priority";
            return "";
        }
    }

    private static boolean isFast(String tier) {
        return "fast".equalsIgnoreCase(tier) || "priority".equalsIgnoreCase(tier);
    }
    record State(Phase phase, String message, String cwd, String threadId, String title, String model,
                 String effort, ChatAccess.State access, String acceptedDraft, List<Timeline.Row> rows,
                 List<ThreadInfo> history, boolean loadingHistory, boolean moreHistory,
                 boolean loadingEarlier, boolean moreTurns, List<Model> models, boolean loadingModels,
                 UserRequest prompt, String projectId, ProjectCatalog.State projects, ChatSettings.State settings,
                 CodexAccount.State account, String progress, String retry,
                 String steerTurn, String rejectedDraft, boolean fast, long selection,
                 Map<String, ChatWorkspace.Task> tasks, boolean steering, ProviderProfiles.State profiles) {
        Model currentModel() {
            for (Model entry : models)
                if (model.isEmpty() ? entry.preferred() : entry.id().equals(model)) return entry;
            return null;
        }
        boolean ready() { return phase == Phase.READY && !loadingEarlier && prompt == null
                && !projects.saving() && !settings.saving() && !account.busy() && !access.applying(); }
        boolean canNavigate() {
            return ready() || ((phase == Phase.RUNNING && !steering || phase == Phase.FAILED)
                    && !projects.saving() && !settings.saving() && !account.busy());
        }
        int activeCount() {
            int count = working() ? 1 : 0;
            for (var job : tasks.entrySet())
                if (!job.getKey().equals(threadId) && job.getValue().active()) count++;
            return count;
        }
        int waitingCount() {
            int count = 0;
            for (var task : tasks.values()) if (task == ChatWorkspace.Task.WAITING) count++;
            return count;
        }
        boolean anyWorking() { return working() || activeCount() > 0; }
        boolean settingsReady() { return ready() && !anyWorking(); }
        boolean canSwitchProvider() {
            return settingsReady() && !settings.loading() && account.login() == null;
        }
        boolean canChangeAccess() { return ready() || (phase == Phase.RUNNING && !steering); }
        boolean canChooseModel() { return ready() || phase == Phase.RUNNING; }
        boolean working() { return phase == Phase.SENDING || phase == Phase.RUNNING || phase == Phase.STOPPING; }
        String projectName() {
            var project = projects.find(projectId);
            return project == null ? new java.io.File(cwd).getName() : project.name();
        }
    }
    interface Projects extends ThreadHistory.Preferences {
        String check(String path) throws IOException;
        default void viewed(ChatImage image) { }
        default String create(String name) throws IOException { throw new IOException("无法创建本地项目"); }
        default String writable(String path) throws IOException { return check(path); }
    }
    interface Reply { void handle(JSONObject result, String error); }
    interface Rpc { void call(String method, JSONObject params, Reply reply); }
    final ChatWorkspace workspace;
    private ChatWorkspace.Task outcome = ChatWorkspace.Task.DONE;
    private final Projects projects;
    private final ChatAccess access;
    final ChatSettings settings;
    final CodexAccount account;
    final ProjectCatalog catalog;
    private final LongSupplier now;
    private final String prefix;
    private final LinkedList<UserRequest> requests = new LinkedList<>();
    private final Timeline timeline = new Timeline();
    private final ThreadHistory history;
    private long stopDeadline;
    private Phase phase = Phase.CONNECTING;
    private String message = "", cwd, thread = "", title = "", turn = "", finished = "", acceptedDraft = "";
    private String model = "", effort = "", turnsCursor = "";
    private boolean remembered;
    // In-flight updates are scoped to one turn. Keep the selection locally for later turn/start calls.
    private String speed = "", threadTier = "";
    private boolean livePending, liveDirty;
    private long liveNoticeUntil;
    private String liveNotice = "";
    private boolean loadingEarlier;
    private String projectId = "";
    private String nextDraft = "";
    private long lastActivity, nextProbe, progressRevision, outputTokens = -1;
    private String providerIssue = "";
    private String stage = "", health = "", waitingFor = "";
    private boolean probing;
    private String steering = "", rejectedDraft = "";
    private final Map<String, String> activeTools = new LinkedHashMap<>();
    private String retry = "";
    private int retries;

    ChatSession(String prefix, String cwd, Projects projects, Consumer<String> wire, LongSupplier now) {
        this(new ChatWorkspace(prefix, projects, wire, now), cwd);
        workspace.current = this;
    }

    ChatSession(ChatWorkspace workspace, String cwd) {
        this.workspace = workspace;
        this.cwd = cwd;
        prefix = workspace.prefix;
        projects = workspace.projects;
        now = workspace.now;
        history = workspace.history;
        catalog = workspace.catalog;
        account = workspace.account;
        settings = workspace.settings;
        timeline.onImageViewed(projects::viewed);
        access = new ChatAccess(this::rpc, now, this::warn, workspace.requirements);
    }

    String id() { return thread; }
    void warn(String text) { message = text; }
    boolean working() { return phase == Phase.SENDING || phase == Phase.RUNNING || phase == Phase.STOPPING; }
    boolean busy() { return working() || (phase != Phase.FAILED && access.state().applying()); }

    void readyForInput() {
        phase = Phase.READY;
        restoreDraft();
    }

    private void restoreDraft() {
        var choice = workspace.recall("");
        remembered = choice != null;
        model = remembered ? choice.model() : "";
        effort = remembered ? choice.level() : "";
    }

    private ProviderProfiles.Choice selection() {
        return new ProviderProfiles.Choice(workspace.profiles.active().id(), model, effort);
    }

    private void reconcileSelection() {
        if (!remembered || working()) return;
        var valid = workspace.available(selection());
        if (valid != null) {
            effort = valid.level();
            return;
        }
        // The channel's model list changed. Fall back without sending an unavailable ID.
        remembered = false;
        var config = settings.state();
        model = config.get(ChatSettings.MODEL);
        effort = config.get(ChatSettings.EFFORT);
        if (thread.isEmpty()) restoreDraft();
        speed = "";
    }

    void describe(Map<String, ChatWorkspace.Task> tasks) {
        if (thread.isEmpty()) return;
        // thread/list can lag the first turn or omit a task beyond the current page.
        if (history.get(thread) == null)
            history.put(new ThreadInfo(thread, title.isBlank() ? "新对话" : title, cwd,
                    System.currentTimeMillis() / 1000, projectId));
        tasks.put(thread, phase == Phase.STOPPING ? ChatWorkspace.Task.STOPPING
                : !requests.isEmpty() || !waitingFor.isEmpty() ? ChatWorkspace.Task.WAITING
                : working() ? ChatWorkspace.Task.RUNNING : outcome);
    }

    State state() {
        var tasks = workspace.tasks();
        var defaults = settings.state();
        boolean useDefaults = thread.isEmpty() && model.isEmpty();
        String inherited = thread.isEmpty() ? defaults.get("service_tier") : threadTier;
        boolean fast = speed.isEmpty() ? isFast(inherited) : !speed.equals("default");
        return new State(phase, message, cwd, thread, title, useDefaults ? defaults.get(ChatSettings.MODEL) : model,
                useDefaults ? defaults.get(ChatSettings.EFFORT) : effort, access.state(), acceptedDraft, timeline.snapshot(),
                history.rows(), history.loading(), history.more(), loadingEarlier,
                !turnsCursor.isEmpty(), workspace.models, workspace.loadingModels, requests.peek(), projectId, catalog.state(), defaults,
                account.state(), progressLabel(), retry, steerTurn(), rejectedDraft, fast, workspace.selection, tasks,
                !steering.isEmpty(), workspace.profiles);
    }

    void connect() { connect(null); }

    void connect(State prior) {
        rpc("initialize", initialize(), (result, error) -> {
            if (error != null) { disconnected("初始化失败 · " + error); return; }
            send(object("method", "initialized"));
            if (prior != null) projectId = prior.projectId();
            boolean restore = prior == null && !workspace.profiles.error() && history.hasSelection();
            if (prior == null && !restore && workspace.profiles.active().primary()) phase = Phase.READY;
            history.fetch(false);
            catalog.fetch(false);
            settings.initialize(workspace.profiles.active(), () -> {
                if (thread.isEmpty() && model.isEmpty() && settings.state().loaded()) restoreDraft();
                if (phase != Phase.CONNECTING) return;
                phase = Phase.READY;
                if (!settings.state().loaded()) {
                    message = "未能读取供应商设置，请在设置中刷新或切换账号。";
                    return;
                }
                if (workspace.profiles.api()) loadModels();
                if (restore) {
                    phase = Phase.OPENING;
                    history.restoreSelection(saved -> {
                        phase = Phase.READY;
                        if (saved == null) return;
                        if (!validProject(saved.cwd())) { message = "上次会话的项目目录暂时不可用。"; return; }
                        openSaved(saved);
                    });
                    return;
                }
                if (prior == null || prior.threadId().isEmpty()) return;
                if (!validProject(prior.cwd())) { message = "原会话目录暂时不可用。"; return; }
                ThreadInfo saved = null;
                for (var item : prior.history()) if (prior.threadId().equals(item.id())) { saved = item; break; }
                if (saved == null) saved = new ThreadInfo(prior.threadId(), prior.title(), prior.cwd(),
                        System.currentTimeMillis() / 1000L, prior.projectId());
                history.put(saved);
                openSaved(saved);
            });
            account.refresh();
            access.loadRequirements(workspace::global);
        });
    }

    void disconnected(String reason) {
        workspace.retire(this);
        outcome = ChatWorkspace.Task.FAILED;
        waitingFor = retry = "";
        requests.clear();
        loadingEarlier = false;
        phase = Phase.FAILED;
        message = reason;
    }

    private void send(JSONObject value) { workspace.send(value); }

    private void rpc(String method, JSONObject params, Reply reply) {
        workspace.rpc(this, method, params, reply);
    }

    boolean checkTimeouts() { return workspace.checkTimeouts(); }

    boolean checkDeadline() {
        if (phase == Phase.FAILED) return false;
        if (access.expired()) {
            disconnected("未能确认对话权限，请重新连接核对权限模式后再发送。");
            return true;
        }
        if (phase == Phase.STOPPING && now.getAsLong() >= stopDeadline) {
            disconnected("停止任务超时。请重新连接并检查历史记录。");
            return true;
        }
        return false;
    }

    void dismissMessage() { if (phase != Phase.FAILED) message = ""; }

    void receive(String raw) throws JSONException { workspace.receive(raw); }

    void serverRequest(Object id, String method, JSONObject params) {
        UserRequest request = UserRequest.parse(id, method, params, timeline.patchFor(Timeline.key(turn, str(params, "itemId"))));
        if (request == null) {
            send(object("id", id, "error", object("code", -32601, "message", "Unsupported native client request")));
            return;
        }
        String targetTurn = str(params, "turnId");
        boolean matches = !thread.isEmpty() && thread.equals(str(params, "threadId"))
                && (phase == Phase.SENDING || phase == Phase.RUNNING)
                && (targetTurn.isEmpty() || turn.isEmpty() || targetTurn.equals(turn));
        if (!matches || requests.size() >= 16) {
            send(object("id", id, "result", request.result(false, List.of())));
            return;
        }
        requests.add(request);
        activity("等待你的确认");
    }

    void answer(UserRequest request, boolean allow, List<String> answers) {
        if (request == null || request != requests.peek()) return;
        requests.remove();
        send(object("id", request.id, "result", request.result(allow, answers)));
        activity("正在继续任务");
    }

    void history(boolean more) {
        if (phase != Phase.CONNECTING && phase != Phase.FAILED) history.fetch(more);
    }

    void pin(ThreadInfo item, boolean enabled) {
        if (item == null || history.get(item.id()) == null) return;
        history.pin(item.id(), enabled);
    }

    private boolean editable(ThreadInfo item) {
        if (item == null || !state().ready() || workspace.active(item.id())) {
            message = "请先等待当前操作完成。";
            return false;
        }
        var actual = history.get(item.id());
        if (actual == null || !actual.pin(item.pinned()).equals(item)) {
            message = "这条会话已经变化，请重新选择。";
            return false;
        }
        return true;
    }

    void rename(ThreadInfo item, String text) {
        if (!editable(item)) return;
        String name = text.strip();
        if (name.isBlank() || name.length() > 100 || name.codePoints().anyMatch(Character::isISOControl)) {
            message = "请使用 1 至 100 个字符的会话名称。";
            return;
        }
        if (item.title().equals(name)) return;
        phase = Phase.EDITING;
        message = "";
        rpc("thread/name/set", object("threadId", item.id(), "name", name), (result, error) -> {
            phase = Phase.READY;
            if (error != null) {
                message = "重命名失败 · " + error;
                return;
            }
            workspace.renamed(item.id(), name);
        });
    }

    void renamed(String id, String name) {
        if (id.isEmpty() || name.isBlank()) return;
        name = limit(name.strip().replace('\n', ' ').replace('\r', ' '), 100);
        if (id.equals(thread)) title = name;
        history.rename(id, name);
    }

    void delete(ThreadInfo item) {
        if (!editable(item)) return;
        phase = Phase.EDITING;
        message = "";
        // Only the ID shown in the confirmation. Never cascade into related chats or project files.
        rpc("thread/delete", object("threadId", item.id()), (result, error) -> {
            phase = Phase.READY;
            if (error != null && history.get(item.id()) != null) {
                message = error.contains("forked history") ? "无法删除，这条会话仍被分支引用。"
                        : error.contains("attached thread") ? "无法删除，这条会话仍有关联对话。"
                        : "删除未确认，请刷新列表核对 · " + error;
                return;
            }
            workspace.deleted(item.id());
        });
    }

    void deleted(String id) {
        if (id.isEmpty()) return;
        history.remove(id);
        if (!id.equals(thread)) return;
        if (!turn.isEmpty()) { disconnected("当前会话已被删除，请重新连接。"); return; }
        clearThread();
        restoreDraft();
    }

    void fork(ThreadInfo source) {
        if (!editable(source)) return;
        if (!validProject(source.cwd())) { message = "项目目录无法读取，未创建分支。"; return; }
        phase = Phase.OPENING;
        message = "";
        var choice = workspace.recall(source.id());
        rpc("thread/fork", withProvider(choice, object("threadId", source.id(), "cwd", source.cwd(), "excludeTurns", true,
                "deferGoalContinuation", true, "approvalsReviewer", "user")), (result, error) -> {
            phase = Phase.READY;
            if (error != null) {
                message = "未能确认分支，请刷新列表核对 · " + error;
                return;
            }
            JSONObject data = result.optJSONObject("thread");
            String id = str(data, "id"), from = str(data, "forkedFromId");
            if (!matchesProvider(result) || id.isBlank() || source.id().equals(id) || thread.equals(id)
                    || (!from.isEmpty() && !from.equals(source.id())) || !source.cwd().equals(str(result, "cwd"))
                    || (!str(data, "cwd").isEmpty() && !source.cwd().equals(str(data, "cwd")))) {
                if (!id.isBlank() && !id.equals(thread) && !id.equals(source.id()))
                    rpc("thread/unsubscribe", object("threadId", id), (r, e) -> { });
                message = "分支信息与原会话不匹配，已保留当前会话。请刷新列表核对。";
                return;
            }
            leave();
            configure(result, choice, true);
            title = str(data, "name").isBlank() ? source.title() : limit(str(data, "name"), 100);
            history.put(new ThreadInfo(id, title, cwd, data.optLong("updatedAt", System.currentTimeMillis() / 1000),
                    projectId, false, true));
            loadTurns(true);
        });
    }

    void invalidateModels() {
        speed = "";
        if (thread.isEmpty()) restoreDraft();
    }

    void loadModels() { loadModels(false); }

    void loadModels(boolean background) {
        if (workspace.loadingModels || !state().canChooseModel() || (background && !workspace.models.isEmpty())) return;
        workspace.loadingModels = true;
        int revision = ++workspace.modelRequest;
        var profile = workspace.profiles.active();
        workspace.global("model/list", object("limit", 100, "modelProvider", profile.api() ? profile.providerId() : null), (result, error) -> {
            if (revision != workspace.modelRequest) return;
            workspace.loadingModels = false;
            if (error != null) {
                if (!background && !profile.api()) workspace.current.warn("读取模型失败 · " + error);
                return;
            }
            List<Model> loaded = new ArrayList<>();
            JSONArray data = array(result, "data");
            for (int i = 0; i < data.length(); i++) {
                JSONObject row = data.optJSONObject(i);
                if (row == null || row.optBoolean("hidden") || str(row, "model").isBlank()) continue;
                JSONArray options = array(row, "supportedReasoningEfforts");
                List<String> efforts = new ArrayList<>();
                for (int j = 0; j < options.length(); j++) {
                    String option = str(options.optJSONObject(j), "reasoningEffort");
                    if (!option.isBlank() && !efforts.contains(option)) efforts.add(option);
                }
                loaded.add(new Model(str(row, "model"), str(row, "displayName"), List.copyOf(efforts),
                        str(row, "defaultReasoningEffort"), row.optBoolean("isDefault"), Model.fastTier(row)));
            }
            workspace.models = ProviderProfiles.catalog(profile, loaded);
            workspace.catalogLoaded = !workspace.models.isEmpty() && str(result, "nextCursor").isEmpty();
            workspace.current.reconcileSelection();
        });
    }

    void selectModel(Model selected, String level) {
        if (!state().canChooseModel() || !workspace.models.contains(selected)
                || (!level.isEmpty() && !selected.efforts().contains(level))) return;
        if (state().fast()) {
            if (selected.fastTier().isEmpty()) {
                speed = "default";
                message = "所选模型未提供 FAST，后续消息将使用标准速度。";
            } else if (!speed.isEmpty()) speed = selected.fastTier();
        }
        model = selected.id();
        effort = level;
        remembered = true;
        workspace.remember(thread, selection(), true);
        publishSelection();
    }

    void selectFast(String threadId, String directory, String expectedModel, Model expected, boolean enable) {
        State current = state();
        if (!current.canChooseModel() || !thread.equals(threadId) || !cwd.equals(directory)
                || !current.model().equals(expectedModel) || current.fast() == enable) return;
        if (enable && (expected == null || expected.fastTier().isEmpty() || !expected.equals(current.currentModel()))) {
            message = "模型或账号已变化，请重新选择 FAST。";
            return;
        }
        speed = enable ? expected.fastTier() : "default";
        publishSelection();
    }

    // The server snapshots each inference independently. Serialize quick slider/model changes
    // so a late acknowledgement cannot put an earlier choice back on top of a newer one.
    private void publishSelection() {
        if (phase != Phase.RUNNING || turn.isEmpty()) return;
        if (livePending) { liveDirty = true; return; }
        String owner = thread, id = turn;
        JSONObject patch = object("threadId", owner, "turnId", id,
                "model", model.isEmpty() ? null : model, "effort", effort.isEmpty() ? null : effort);
        if (!speed.isEmpty()) {
            try { patch.put("serviceTier", "default".equals(speed) ? JSONObject.NULL : speed); }
            catch (JSONException invalid) { throw new IllegalArgumentException(invalid); }
        }
        livePending = true;
        liveDirty = false;
        rpc("turn/settings/update", patch, (result, error) -> {
            if (!sameTurn(owner, id)) return;
            livePending = false;
            if (phase != Phase.RUNNING) return;
            if (liveDirty) { publishSelection(); return; }
            boolean applied = error == null && "applied".equals(str(result, "status"));
            if (applied) {
                liveNotice = "设置已更新，后续模型请求生效";
                liveNoticeUntil = now.getAsLong() + 3200;
            } else {
                liveNoticeUntil = 0;
                message = "未确认本次任务的设置变化，已保留选择供下次发送使用。"
                        + (error == null ? "" : " " + limit(error, 140));
            }
        });
    }

    void selectAccess(String threadId, String directory, ChatAccess.State expected, ChatAccess.Mode selected) {
        // A queued change may have taken effect while the dialog was on screen.
        // In particular, an old cancel action must never restore a broader mode.
        if (!thread.equals(threadId) || !cwd.equals(directory) || !access.state().equals(expected)
                || !state().canChangeAccess()) return;
        access.select(thread, selected, phase == Phase.RUNNING);
        if (phase == Phase.RUNNING && access.state().queued() != null) stop();
    }

    private boolean validProject(String path) {
        try { return projects.check(path).equals(path); }
        catch (IOException | SecurityException e) { return false; }
    }

    void newChat(String project) {
        var selected = catalog.state().forRoot(project);
        newChat(project, selected == null ? "" : selected.id());
    }

    void newChat(String project, String id) {
        if (this != workspace.current || !state().canNavigate()) return;
        if (!validProject(project)) { message = "无法读取项目，请检查目录和存储授权。"; return; }
        var item = catalog.state().find(id);
        if (!id.isEmpty() && (item == null || !item.roots().contains(project))) {
            message = "项目已变化，请刷新后重试。";
            return;
        }
        if (working()) {
            workspace.newDraft(project).projectId = id;
        } else {
            leave();
            phase = Phase.READY;
            cwd = project;
            projectId = id;
            restoreDraft();
        }
        history.select("");
    }

    void addProject(String path, String name) {
        if (!state().canNavigate()) return;
        if (catalog.state().loading()) { message = "项目列表正在更新，请稍后重试。"; return; }
        if (!ProjectCatalog.validName(name)) { message = "请输入有效的项目名。"; return; }
        try {
            String directory = path.isEmpty() ? projects.create(name.strip()) : projects.writable(path);
            catalog.add(directory, name, project -> newChat(directory, project.id()));
        } catch (IOException | SecurityException unavailable) {
            message = path.isEmpty() ? "创建项目目录失败，请检查文件夹名是否有效或重名。" : "请确认项目文件夹可读写且仍有访问权限。";
        }
    }

    void applyChoice(ProviderProfiles.Choice pick) {
        if (!workspace.profiles.active().id().equals(pick.channel()) || !state().settingsReady()) return;
        for (var option : workspace.models) {
            if (!pick.model().equals(option.id())) continue;
            String level = option.efforts().contains(pick.level()) ? pick.level() : "";
            selectModel(option, level);
            if (!settings.state().editable()) {
                warn("当前模型已切换，配置不可写，未修改渠道默认值。");
                return;
            }
            settings.model(settings.state().version(), workspace.models, option.id(), level);
            return;
        }
        warn("这个模型已不在当前渠道中，请重新选择。");
    }

    void saveModel(String version, String id, String level) {
        if (!state().settingsReady()) return;
        settings.model(version, workspace.models, id, level);
        if (!settings.state().saving()) return;
        if (id.isEmpty() && level.isEmpty()) {
            workspace.remember(thread, null, true);
            model = effort = "";
            remembered = false;
        } else if (thread.isEmpty()) {
            model = effort = "";
            remembered = false;
        }
    }

    void leave() {
        workspace.retire(this);
        if (!thread.isEmpty()) workspace.global("thread/unsubscribe", object("threadId", thread), (r, e) -> { });
        clearThread();
    }

    private void clearThread() {
        if (this == workspace.current) workspace.selection++;
        livePending = liveDirty = false;
        liveNoticeUntil = 0;
        thread = title = turnsCursor = message = turn = finished = "";
        acceptedDraft = rejectedDraft = steering = nextDraft = retry = waitingFor = "";
        activeTools.clear();
        model = effort = "";
        remembered = false;
        speed = threadTier = "";
        access.reset();
        requests.clear();
        timeline.clear();
    }

    void resume(ThreadInfo row) {
        if (this != workspace.current || !state().canNavigate() || row == null || thread.equals(row.id())) return;
        if (workspace.select(row.id())) return;
        if (!row.equals(history.get(row.id()))) { message = "会话列表已更新，请重新选择。"; return; }
        if (!validProject(row.cwd())) { message = "该项目目录不可用，请检查存储授权或目录是否已移动。"; return; }
        if (working()) {
            var draft = workspace.newDraft(cwd);
            draft.projectId = projectId;
            draft.openSaved(row);
        } else openSaved(row);
    }

    // A saved conversation can have been created on a different endpoint.
    private JSONObject withProvider(ProviderProfiles.Choice choice, JSONObject params) {
        var selected = workspace.profiles;
        var config = settings.state();
        try {
            if (config.loaded() || !selected.active().primary())
                params.put("modelProvider", selected.provider(config));
            if (!params.has("model")) {
                String preferred = choice == null ? config.get(ChatSettings.MODEL) : choice.model();
                if (preferred.isEmpty() && selected.api()) preferred = selected.active().modelIds().get(0);
                if (!preferred.isEmpty()) params.put("model", preferred);
            }
            if (selected.api()) {
                int context = selected.active().spec(str(params, "model")).context();
                if (context > 0) params.put("config", object("model_context_window", context));
            }
            return params;
        } catch (JSONException invalid) { throw new IllegalArgumentException(invalid); }
    }

    private boolean matchesProvider(JSONObject result) {
        String provider = str(result, "modelProvider");
        var profiles = workspace.profiles;
        if (profiles.active().primary() && (provider.isBlank() || !settings.state().loaded())) return true;
        return profiles.provider(settings.state()).equals(provider)
                && (!profiles.api() || profiles.active().modelIds().contains(str(result, "model")));
    }

    private void openSaved(ThreadInfo row) {
        phase = Phase.OPENING;
        message = "";
        var choice = workspace.recall(row.id());
        rpc("thread/resume", withProvider(choice, object("threadId", row.id(), "excludeTurns", true, "approvalsReviewer", "user")),
                (result, error) -> {
            phase = Phase.READY;
            if (error != null) { message = "打开会话失败 · " + error; return; }
            if (!matchesProvider(result)) {
                message = "后端未确认所选供应商和模型，请检查配置后重试。";
                rpc("thread/unsubscribe", object("threadId", row.id()), (r, e) -> { });
                return;
            }
            if (!row.id().equals(str(result.optJSONObject("thread"), "id")) || !row.cwd().equals(str(result, "cwd"))) {
                message = "会话目录已变化，请刷新列表后重新打开。";
                rpc("thread/unsubscribe", object("threadId", row.id()), (r, e) -> { });
                return;
            }
            leave();
            configure(result, choice, false);
            title = row.title();
            loadTurns(true);
        });
    }

    private void configure(JSONObject result, ProviderProfiles.Choice choice, boolean created) {
        thread = str(result.optJSONObject("thread"), "id");
        cwd = str(result, "cwd");
        timeline.setProject(cwd);
        projectId = str(result.optJSONObject("thread"), "projectId");
        if (projectId.isEmpty()) {
            var project = catalog.state().forRoot(cwd);
            if (project != null) projectId = project.id();
        }
        threadTier = str(result, "serviceTier");
        model = str(result, "model");
        effort = str(result, "reasoningEffort");
        var valid = workspace.available(choice);
        remembered = valid != null && model.equals(valid.model());
        if (remembered) {
            effort = valid.level();
            if (created) workspace.remember(thread, valid, false);
        }
        access.configured(result);
    }

    void earlier() {
        if (state().ready() && !turnsCursor.isEmpty()) loadTurns(false);
    }

    private void loadTurns(boolean first) {
        loadingEarlier = true;
        rpc("thread/turns/list", object("threadId", thread, "itemsView", "full", "limit", 8,
                "sortDirection", "desc", "cursor", first ? null : turnsCursor), (result, error) -> {
            loadingEarlier = false;
            if (error != null) {
                if (first) leave();
                message = "读取对话失败 · " + error;
                return;
            }
            timeline.prepend(array(result, "data"));
            turnsCursor = str(result, "nextCursor");
            if (first && this == workspace.current) history.select(thread);
        });
    }

    void submit(String draftId, String text) {
        if (!state().ready() || text.isBlank() || draftId.isEmpty()) return;
        if (workspace.requestedModel != null) {
            message = "正在确认所选模型和思考强度，请稍后发送。";
            return;
        }
        if (!workspace.profiles.active().primary() && !settings.state().loaded()) {
            message = "未能读取供应商配置，请在设置中刷新后再发送。";
            return;
        }
        if (text.length() > 64000) { message = "消息过长，请分段发送。"; return; }
        if (!validProject(cwd)) { message = "项目已移动或授权已失效，请重新选择。"; return; }
        message = "";
        nextDraft = draftId;
        phase = Phase.SENDING;
        if (!thread.isEmpty()) { startTurn(text); return; }
        var choice = remembered ? selection() : null;
        rpc("thread/start", withProvider(choice, access.start(cwd, projectId, model)), (result, error) -> {
            if (error != null) { phase = Phase.READY; message = "新建会话失败 · " + error; return; }
            if (str(result.optJSONObject("thread"), "id").isEmpty() || !cwd.equals(str(result, "cwd"))) {
                phase = Phase.READY;
                message = "后端未确认项目目录，消息未发送。";
                return;
            }
            if (!matchesProvider(result) || !access.matchesStart(result)) {
                phase = Phase.READY;
                rpc("thread/unsubscribe", object("threadId", str(result.optJSONObject("thread"), "id")), (r, e) -> { });
                message = !matchesProvider(result) ? "后端未确认所选供应商和模型，消息未发送。"
                        : "后端未确认所选权限，草稿已保留。请重新选择权限模式。";
                return;
            }
            configure(result, choice, true);
            if (phase == Phase.STOPPING) {
                phase = Phase.READY;
                message = "已取消发送，草稿已保留。";
                return;
            }
            title = limit(text.replace('\n', ' '), 64);
            startTurn(text);
        });
    }

    private void startTurn(String text) {
        boolean requestedFast = !speed.isEmpty() && !speed.equals("default");
        if (requestedFast) {
            Model active = state().currentModel();
            if (active == null || !speed.equals(active.fastTier())) {
                phase = Phase.READY;
                speed = "default";
                message = "后端返回的模型不支持所选 FAST 档位。已保留草稿，请重新选择速度后发送。";
                return;
            }
        }
        rpc("turn/start", turn(thread, text, prefix, model, effort, speed), (result, error) -> {
            if (error != null) {
                if (turn.isEmpty()) phase = Phase.READY;
                message = (requestedFast ? "FAST 请求失败，可关闭 FAST 后重试 · " : "发送失败 · ") + error;
                return;
            }
            String id = str(result.optJSONObject("turn"), "id");
            if (id.isEmpty()) { disconnected("后端没有返回任务编号，请检查历史记录。"); return; }
            begin(id);
        });
    }

    private void begin(String id) {
        if (id.isEmpty() || id.equals(finished) || !turn.isEmpty()) return;
        if (phase != Phase.SENDING && phase != Phase.STOPPING) return;
        // A started event may arrive first. Retire the RPC so a delayed reply
        // cannot acknowledge another draft or time out an already running turn.
        workspace.retire(this, "turn/start");
        acceptedDraft = nextDraft;
        if (this == workspace.current) history.select(thread);
        rejectedDraft = steering = "";
        turn = id;
        providerIssue = "";
        waitingFor = "";
        outputTokens = -1;
        activeTools.clear();
        retries = 0;
        probing = false;
        activity("等待模型响应");
        if (phase == Phase.STOPPING) interrupt();
        else phase = Phase.RUNNING;
    }

    void stop() {
        if (phase != Phase.SENDING && phase != Phase.RUNNING) return;
        phase = Phase.STOPPING;
        stopDeadline = now.getAsLong() + 15000;
        while (!requests.isEmpty()) answer(requests.peek(), false, List.of());
        if (!turn.isEmpty()) interrupt();
    }

    private void interrupt() {
        String id = turn;
        rpc("turn/interrupt", object("threadId", thread, "turnId", id), (result, error) -> {
            if (error != null && id.equals(turn)) {
                phase = Phase.RUNNING;
                access.cancelQueued();
                message = "未能停止 · " + error;
            }
        });
    }

    private void activity(String label) {
        stage = label;
        retry = health = "";
        lastActivity = now.getAsLong();
        nextProbe = lastActivity + 20000;
        progressRevision++;
    }

    private String steerTurn() {
        return phase == Phase.RUNNING && requests.isEmpty()
                && steering.isEmpty() && waitingFor.isEmpty() ? turn : "";
    }

    // Explicitly target the current turn. Never fall back to interrupting or starting another task.
    void steer(String expectedTurn, String draftId, String text) {
        if (draftId.isEmpty()) return;
        if (expectedTurn.isEmpty() || !expectedTurn.equals(steerTurn()) || text.isBlank() || text.length() > 64000) {
            rejectedDraft = draftId;
            message = "当前任务无法接收插话，已保留草稿。";
            return;
        }
        String owner = thread;
        steering = draftId;
        rejectedDraft = message = "";
        rpc("turn/steer", object("threadId", owner, "expectedTurnId", expectedTurn, "input",
                new JSONArray().put(object("type", "text", "text", text))), (result, error) -> {
            if (!sameTurn(owner, expectedTurn) || !draftId.equals(steering)) return;
            steering = "";
            if (error == null && expectedTurn.equals(str(result, "turnId"))) {
                acceptedDraft = draftId;
                activity("已提交插话");
            } else {
                rejectedDraft = draftId;
                message = "未能确认插话，已保留草稿。请核对会话后重试。" + (error == null ? "" : " " + limit(error, 140));
            }
        });
    }

    private String progressLabel() {
        if (phase != Phase.RUNNING) return "";
        if (!steering.isEmpty()) return "正在发送插话…";
        if (livePending) return "正在更新当前任务设置…";
        if (now.getAsLong() < liveNoticeUntil) return liveNotice;
        long current = now.getAsLong();
        long silence = (current - lastActivity) / 1000;
        if (!waitingFor.isEmpty()) return waitingFor;
        if (probing && silence >= 35) return "核对任务状态 · " + silence + " 秒无进度";
        if (!health.isEmpty()) return health + " · " + silence + " 秒无进度";
        String label = activeTools.isEmpty() ? stage : "正在使用 " + activeTools.values().iterator().next();
        if (activeTools.size() > 1) label += " 等 " + activeTools.size() + " 项";
        if (silence >= 20) return (activeTools.isEmpty() ? "等待新输出" : label) + " · " + silence + " 秒无更新";
        return silence < 3 ? label : label + " · " + silence + " 秒无更新";
    }

    private void readWaitingFlags(JSONObject status) {
        waitingFor = "";
        JSONArray flags = array(status, "activeFlags");
        for (int i = 0; i < flags.length(); i++) {
            switch (flags.optString(i)) {
                case "waitingOnApproval" -> waitingFor = "Codex 正在等待批准";
                case "waitingOnUserInput" -> waitingFor = "Codex 正在等待用户输入";
            }
        }
    }

    // A long tool call or model request is not a failure. Check local metadata
    // without resubmitting the input, interrupting work or replaying approvals.
    boolean checkProgress() {
        if (turn.isEmpty() || (phase != Phase.RUNNING && phase != Phase.STOPPING)) return false;
        if (!requests.isEmpty()) return false;
        long current = now.getAsLong();
        if (!probing && current >= nextProbe) {
            probing = true;
            String owner = thread, id = turn;
            long revision = progressRevision;
            rpc("thread/read", object("threadId", owner, "includeTurns", false), (result, error) -> {
                if (!sameTurn(owner, id)) return;
                probing = false;
                if (revision != progressRevision) return;
                nextProbe = now.getAsLong() + 30000;
                JSONObject info = result == null ? null : result.optJSONObject("thread");
                if (error != null || !owner.equals(str(info, "id"))) {
                    health = "未确认后端状态";
                    return;
                }
                JSONObject status = info.optJSONObject("status");
                readWaitingFlags(status);
                switch (str(status, "type")) {
                    case "idle", "systemError", "notLoaded" -> recoverTurn(owner, id, revision);
                    case "active" -> {
                        health = "";
                        if (waitingFor.isEmpty()) checkActiveTurn(owner, id, revision);
                    }
                    default -> health = "正在等待后端";
                }
            });
        }
        return phase == Phase.RUNNING;
    }

    private boolean sameTurn(String owner, String id) {
        return owner.equals(thread) && id.equals(turn) && (phase == Phase.RUNNING || phase == Phase.STOPPING);
    }

    // "active" covers the whole thread, including unrelated background work.
    // Look up this turn explicitly before deciding whether to recover a missed completion.
    private void checkActiveTurn(String owner, String id, long revision) {
        probing = true;
        rpc("thread/turns/list", object("threadId", owner, "itemsView", "notLoaded",
                "limit", 2, "sortDirection", "desc"), (page, error) -> {
            if (!sameTurn(owner, id)) return;
            probing = false;
            if (revision != progressRevision || error != null) return;
            JSONObject saved = findTurn(page, id);
            if (saved == null) return;
            String status = str(saved, "status");
            if (terminal(status) && !saved.isNull("completedAt")) {
                recoverTurn(owner, id, revision);
            } else if ("inProgress".equals(status)) {
                syncReplies(owner, id, revision);
            }
        });
    }

    private static JSONObject findTurn(JSONObject page, String id) {
        JSONArray data = array(page, "data");
        for (int i = 0; i < data.length(); i++) {
            JSONObject saved = data.optJSONObject(i);
            if (id.equals(str(saved, "id"))) return saved;
        }
        return null;
    }

    private static boolean terminal(String status) {
        return "completed".equals(status) || "interrupted".equals(status) || "failed".equals(status);
    }

    private void syncReplies(String owner, String id, long revision) {
        probing = true;
        rpc("thread/items/list", object("threadId", owner, "turnId", id, "limit", 8, "sortDirection", "desc",
                "deferOutput", object("commandExecution", true, "mcpToolCall", true)), (page, error) -> {
            if (!sameTurn(owner, id)) return;
            probing = false;
            if (revision != progressRevision || error != null) return;
            JSONArray data = array(page, "data");
            for (int i = data.length() - 1; i >= 0; i--) {
                JSONObject entry = data.optJSONObject(i);
                if (!id.equals(str(entry, "turnId")) || entry.isNull("completedAtMs")) continue;
                if (timeline.restoreReply(id, entry.optJSONObject("item"))) {
                    providerIssue = "";
                    activity("已同步文字回复");
                }
            }
        });
    }

    private void recoverTurn(String owner, String id, long revision) {
        probing = true;
        health = "正在同步结果";
        rpc("thread/turns/list", object("threadId", owner, "itemsView", "full", "limit", 2,
                "sortDirection", "desc"), (result, error) -> {
            if (!sameTurn(owner, id)) return;
            probing = false;
            if (revision != progressRevision) return;
            JSONObject saved = findTurn(result, id);
            if (error != null || saved == null || !terminal(str(saved, "status"))) {
                health = "等待任务结果";
                return;
            }
            JSONArray items = array(saved, "items");
            for (int i = 0; i < items.length(); i++) timeline.item(id, items.optJSONObject(i), true);
            complete(saved);
        });
    }

    private void complete(JSONObject data) {
        workspace.retire(this, "turn/interrupt", "turn/steer", "turn/settings/update");
        livePending = liveDirty = false;
        liveNoticeUntil = 0;
        outcome = switch (str(data, "status")) {
            case "failed" -> ChatWorkspace.Task.FAILED;
            case "interrupted" -> ChatWorkspace.Task.STOPPED;
            default -> ChatWorkspace.Task.DONE;
        };
        JSONArray items = array(data, "items");
        for (int i = 0; i < items.length(); i++) timeline.restoreReply(turn, items.optJSONObject(i));
        timeline.finish(data);
        finished = turn;
        boolean resume = phase == Phase.STOPPING && access.state().queued() != null
                && outcome == ChatWorkspace.Task.STOPPED && !workspace.closing;
        if (resume) timeline.notice("status/" + finished, "已停止上一轮以切换权限");
        if (!steering.isEmpty()) {
            rejectedDraft = steering;
            steering = "";
            message = "任务已结束，未确认的插话保留在输入框中。";
        }
        turn = "";
        requests.clear();
        activeTools.clear();
        retry = health = waitingFor = "";
        phase = Phase.READY;
        if (access.state().queued() != null && !workspace.closing) {
            String owner = thread, prior = finished;
            access.applyQueued(thread, !resume ? null : () -> {
                if (workspace.closing || workspace.current != this || !owner.equals(thread)
                        || !prior.equals(finished) || phase != Phase.READY || !turn.isEmpty()) return;
                if (!state().ready()) { message = "权限已切换，当前会话暂时无法继续。"; return; }
                submit("permission-" + prior, "继续");
            });
        }
        history(false);
    }

    private static String failureReason(JSONObject error) {
        if (error == null) return "";
        JSONObject info = error.optJSONObject("codexErrorInfo");
        if (info != null) {
            for (String type : List.of("responseStreamConnectionFailed", "responseStreamDisconnected",
                    "httpConnectionFailed", "responseTooManyFailedAttempts")) {
                JSONObject cause = info.optJSONObject(type);
                if (cause == null) continue;
                String label = switch (type) {
                    case "responseStreamConnectionFailed" -> "模型响应流连接失败";
                    case "responseStreamDisconnected" -> "模型响应流断开";
                    case "httpConnectionFailed" -> "模型服务连接失败";
                    default -> "模型请求多次失败";
                };
                int code = cause.optInt("httpStatusCode", 0);
                return code >= 100 && code < 600 ? label + " (HTTP " + code + ")" : label;
            }
        }
        return switch (str(error, "codexErrorInfo")) {
            case "rateLimitExceeded" -> "模型服务限流";
            case "serverOverloaded" -> "模型服务繁忙";
            case "internalServerError" -> "模型服务内部错误";
            case "unauthorized" -> "账号授权失败";
            case "usageLimitExceeded" -> "用量达到上限";
            default -> "";
        };
    }

    private void showRetry(String detail, boolean retryConfirmed) {
        String reason = detail.toLowerCase(java.util.Locale.ROOT);
        boolean connection = reason.contains("connect") || reason.contains("network")
                || reason.contains("stream") || reason.contains("重连") || reason.contains("网络");
        if (!retryConfirmed && !reason.contains("reconnecting") && !reason.contains("正在重连")) return;
        activity("等待模型响应");
        String cause = retryConfirmed ? providerIssue : "";
        if (!cause.isEmpty()) connection = cause.contains("连接") || cause.contains("断开");
        retry = (cause.isEmpty() ? "" : cause + " · ")
                + (connection ? "正在重连" : "正在重试") + " · 第 " + (++retries) + " 次";
    }

    void notification(String method, JSONObject params) {
        if (phase == Phase.FAILED) return;
        if ("warning".equals(method) && !turn.isEmpty()) {
            showRetry(str(params, "message"), false);
            return;
        }
        if ("thread/closed".equals(method)) {
            if (!turn.isEmpty()) disconnected("当前会话已断开，请重新连接后查看历史记录。");
            return;
        }
        if ("thread/status/changed".equals(method)) {
            if (!turn.isEmpty()) readWaitingFlags(params.optJSONObject("status"));
            String status = str(params.optJSONObject("status"), "type");
            if (!turn.isEmpty() && ("idle".equals(status) || "systemError".equals(status))) {
                // Let the usual turn/completed event win before doing a recovery read.
                nextProbe = Math.min(nextProbe, now.getAsLong() + 1200);
            }
            return;
        }
        if ("thread/settings/updated".equals(method)) {
            JSONObject updated = params.optJSONObject("threadSettings");
            if (updated != null && updated.has("serviceTier")) threadTier = str(updated, "serviceTier");
            access.updated(updated);
            return;
        }
        if ("serverRequest/resolved".equals(method)) {
            if (requests.removeIf(q -> q.id.equals(params.opt("requestId")))) activity("正在继续任务");
            return;
        }
        JSONObject turnData = params.optJSONObject("turn");
        String id = turnData == null ? str(params, "turnId") : str(turnData, "id");
        if ("turn/started".equals(method)) { begin(id); return; }
        if (turn.isEmpty() || !turn.equals(id)) return;
        String itemId = Timeline.key(turn, str(params, "itemId"));
        switch (method) {
            case "item/started", "item/completed" -> {
                JSONObject item = params.optJSONObject("item");
                boolean done = "item/completed".equals(method);
                if ("agentMessage".equals(str(item, "type")) && !str(item, "text").isBlank()) providerIssue = "";
                String key = str(item, "id"), tool = Timeline.toolName(item);
                if (done) activeTools.remove(key);
                else if (!tool.isEmpty() && !key.isEmpty()) activeTools.put(key, tool);
                activity(done ? "等待模型响应" : switch (str(item, "type")) {
                    case "reasoning" -> "正在思考";
                    case "agentMessage" -> "正在回复";
                    case "plan" -> "正在制定计划";
                    case "contextCompaction" -> "正在整理上下文";
                    default -> "正在处理";
                });
                timeline.item(turn, item, done);
            }
            case "item/reasoning/summaryTextDelta", "item/reasoning/summaryPartAdded",
                    "item/reasoning/textDelta" -> activity("正在思考");
            case "modelProvider/authRecoveryStarted" -> activity("正在恢复登录会话");
            case "modelProvider/authRecoveryCompleted" -> activity("已完成账号检查");
            case "model/safetyBuffering/updated" ->
                    activity(params.optBoolean("showBufferingUi") ? "正在检查回复" : "等待模型响应");
            case "item/autoApprovalReview/started" -> activity("正在审核操作");
            case "hook/started" -> activity("正在运行项目钩子");
            case "item/autoApprovalReview/completed", "hook/completed" -> activity("正在继续任务");
            case "item/commandExecution/terminalInteraction" -> activity("正在操作终端");
            case "thread/tokenUsage/updated" -> {
                JSONObject usage = params.optJSONObject("tokenUsage");
                JSONObject total = usage == null ? null : usage.optJSONObject("total");
                long value = total == null ? -1 : total.optLong("outputTokens", -1);
                if (value > outputTokens) {
                    if (outputTokens >= 0) activity("收到模型输出统计");
                    outputTokens = value;
                }
            }
            case "item/mcpToolCall/progress" -> activity("正在调用工具");
            case "item/fileChange/outputDelta" -> activity("正在修改文件");
            case "turn/plan/updated" -> activity("正在更新计划");
            case "item/agentMessage/delta" -> {
                activity("正在回复");
                if (!str(params, "delta").isEmpty()) providerIssue = "";
                timeline.delta(itemId, Timeline.Kind.ASSISTANT, str(params, "delta"));
            }
            case "item/plan/delta" -> {
                activity("正在制定计划");
                timeline.delta(itemId, Timeline.Kind.PLAN, str(params, "delta"));
            }
            case "item/commandExecution/outputDelta" -> {
                activity("正在执行命令");
                timeline.delta(itemId, Timeline.Kind.TOOL, str(params, "delta"));
            }
            case "item/fileChange/patchUpdated" -> {
                activity("正在修改文件");
                timeline.patch(itemId, array(params, "changes"), false, "");
                requests.replaceAll(q -> q.updatedPatch(str(params, "itemId"), timeline.patchFor(itemId)));
            }
            case "error" -> {
                providerIssue = failureReason(params.optJSONObject("error"));
                if (params.optBoolean("willRetry")) {
                    showRetry(str(params.optJSONObject("error"), "message"), true);
                } else {
                    activity("正在同步任务状态");
                    message = (providerIssue.isEmpty() ? "" : providerIssue + " · ") + description(params.optJSONObject("error"));
                    nextProbe = now.getAsLong() + 1500;
                }
            }
            case "turn/completed" -> complete(turnData);
        }
    }
}
