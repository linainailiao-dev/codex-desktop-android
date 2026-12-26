package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.Protocol.*;

import com.ai.codex.nativechat.ChatSession.Model;
import com.ai.codex.nativechat.ChatSession.Reply;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.json.JSONException;
import org.json.JSONObject;

/** One app-server connection, a single selected conversation and independently subscribed turns. */
final class ChatWorkspace {
    interface Selections {
        default ProviderProfiles.Choice read(String channel, String provider, String thread) { return null; }
        default boolean write(String channel, String provider, String thread,
                              ProviderProfiles.Choice choice, boolean rememberLast) { return true; }
        default Boolean readFast(String channel, String provider, String thread) { return null; }
        default boolean writeFast(String channel, String provider, String thread,
                                  boolean fast, boolean rememberLast) { return true; }
        default void deleteThread(String thread) { }
    }
    TokenUsage.Archive archive = TokenUsage.NONE;
    Selections selections = new Selections() { };
    enum Task {
        RUNNING("运行中"), WAITING("待确认"), STOPPING("正在停止"), DONE("已完成"), STOPPED("已停止"), FAILED("执行失败");
        final String label;
        Task(String label) { this.label = label; }
        boolean active() { return this == RUNNING || this == WAITING || this == STOPPING; }
    }
    private record Pending(ChatSession owner, String method, long deadline, Reply reply) { }
    private final Map<Long, Pending> pending = new HashMap<>();
    private final Map<String, ChatSession> parked = new LinkedHashMap<>();
    private final Consumer<String> wire;
    private long sequence;
    final String prefix;
    final ChatSession.Projects projects;
    final LongSupplier now;
    final ThreadHistory history;
    final ProjectCatalog catalog;
    final CodexAccount account;
    final ChatSettings settings;
    ProviderProfiles.State profiles = ProviderProfiles.State.INITIAL;
    // Global restrictions apply to all drafts, including those created before the first reply arrives.
    final ChatAccess.Requirements requirements = new ChatAccess.Requirements();
    List<Model> models = List.of();
    List<Model> backendModels = List.of();
    boolean loadingModels;
    boolean catalogLoaded;
    int modelRequest;
    ChatSession current;
    boolean closing;
    long selection;

    ChatWorkspace(String prefix, ChatSession.Projects projects, Consumer<String> wire, LongSupplier now) {
        this.prefix = prefix;
        this.projects = projects;
        this.wire = wire;
        this.now = now;
        history = new ThreadHistory(this::global, projects, text -> current.warn(text));
        catalog = new ProjectCatalog(this::global, text -> current.warn(text));
        account = new CodexAccount(this::global, this::invalidateModels, now);
        settings = new ChatSettings(this::global, () -> {
            account.clearQuota();
            invalidateModels();
            account.refresh();
        });
    }

    private void invalidateModels() {
        backendModels = List.of();
        models = ProviderProfiles.catalog(profiles.active(), backendModels);
        catalogLoaded = false;
        loadingModels = false;
        modelRequest++;
        current.invalidateModels();
        for (var other : parked.values()) other.invalidateModels();
    }

    ProviderProfiles.Choice recall(String thread) {
        if (profiles.active().primary() && !settings.state().loaded()) return null;
        String channel = profiles.active().id(), provider = profiles.provider(settings.state());
        var saved = thread.isEmpty() ? null : selections.read(channel, provider, thread);
        if (saved != null) return available(saved);
        var last = selections.read(channel, provider, "");
        if (last == null) return null;
        return available(new ProviderProfiles.Choice(channel, last.model(), preferredEffort(last.model(), last.level())));
    }

    Boolean recallFast(String thread) {
        var config = settings.state();
        if (profiles.active().direct() || profiles.active().primary() && !config.loaded()) return null;
        String channel = profiles.active().id(), provider = profiles.provider(config);
        var saved = thread.isEmpty() ? null : selections.readFast(channel, provider, thread);
        return saved != null ? saved : selections.readFast(channel, provider, "");
    }

    void rememberFast(String thread, boolean fast, boolean last) {
        if (profiles.active().direct()) return;
        if (!selections.writeFast(profiles.active().id(), profiles.provider(settings.state()), thread, fast, last))
            current.warn("FAST 设置已生效，但无法在本机保存。");
    }

    String preferredEffort(String modelId, String fallback) {
        String value = profiles.active().spec(modelId).preferredEffort();
        if (value.isEmpty()) return fallback;
        for (var option : models) if (option.id().equals(modelId))
            return option.efforts().contains(value) ? value : fallback;
        return catalogLoaded ? fallback : value;
    }

    ProviderProfiles.Choice available(ProviderProfiles.Choice choice) {
        if (choice == null || !choice.channel().equals(profiles.active().id())) return null;
        if (profiles.api() && !profiles.active().modelIds().contains(choice.model())) return null;
        // A temporarily unavailable catalogue does not prove that the saved model was removed.
        if (!catalogLoaded) return choice;
        for (var model : models) {
            if (!model.id().equals(choice.model())) continue;
            return choice.level().isEmpty() || model.efforts().contains(choice.level()) ? choice
                    : new ProviderProfiles.Choice(choice.channel(), choice.model(), "");
        }
        return null;
    }

    void remember(String thread, ProviderProfiles.Choice choice, boolean last) {
        var config = settings.state();
        if (!selections.write(profiles.active().id(), profiles.provider(config), thread, choice, last))
            current.warn("本次选择已生效，但无法在本机保存。");
    }

    void send(JSONObject value) { wire.accept(value.toString()); }

    void global(String method, JSONObject params, Reply reply) { rpc(null, method, params, reply); }

    void rpc(ChatSession owner, String method, JSONObject params, Reply reply) {
        long id = ++sequence;
        pending.put(id, new Pending(owner, method, now.getAsLong() + 60000, reply));
        send(object("id", id, "method", method, "params", params));
    }

    void retire(ChatSession owner, String... methods) {
        var names = List.of(methods);
        pending.values().removeIf(p -> p.owner() == owner && (names.isEmpty() || names.contains(p.method())));
    }

    private ChatSession owner(String thread) {
        return thread.isEmpty() || current.id().equals(thread) ? current : parked.get(thread);
    }

    void receive(String raw) throws JSONException {
        JSONObject frame = new JSONObject(raw);
        String method = str(frame, "method");
        JSONObject params = frame.optJSONObject("params");
        String id = str(params, "threadId");
        ChatSession target = owner(id);
        if (method.isEmpty()) {
            Pending request = pending.remove(frame.optLong("id", -1));
            if (request == null) return;
            JSONObject result = frame.optJSONObject("result");
            JSONObject error = frame.optJSONObject("error");
            request.reply().handle(result, result != null && error == null ? null : description(error));
        } else if (!frame.isNull("id")) {
            // A request for an unknown conversation must still receive an explicit rejection.
            (target == null ? current : target).serverRequest(frame.opt("id"), method, params == null ? object() : params);
        } else if (method.startsWith("account/")) {
            account.notification(method, params);
        } else if ("thread/deleted".equals(method) && !id.isEmpty()) {
            deleted(id);
        } else if ("thread/name/updated".equals(method) && !id.isEmpty()) {
            renamed(id, str(params, "threadName"));
        } else if ("project/changed".equals(method)) {
            catalog.changed();
        } else if (!id.isEmpty() && target != null) {
            target.notification(method, params);
        }
    }

    void renamed(String id, String name) {
        var target = owner(id);
        (target == null ? current : target).renamed(id, name);
    }

    void deleted(String id) {
        selections.deleteThread(id);
        ChatSession other = parked.remove(id);
        if (other != null) retire(other);
        current.deleted(id);
    }

    boolean checkTimeouts() {
        boolean changed = current.checkDeadline();
        for (var other : parked.values()) changed |= other.checkDeadline();
        for (long id : new ArrayList<>(pending.keySet())) {
            Pending request = pending.get(id);
            if (request == null || now.getAsLong() < request.deadline()) continue;
            pending.remove(id);
            changed = true;
            switch (request.method()) {
                case "turn/start", "thread/start", "thread/resume", "turn/interrupt" ->
                    request.owner().disconnected("后端响应超时。请重新连接并检查历史记录，避免重复提交。");
                default -> request.reply().handle(null, "请求超时，请重试");
            }
        }
        return changed;
    }

    boolean checkProgress() {
        boolean changed = current.checkProgress();
        for (var other : parked.values()) changed |= other.checkProgress();
        return changed;
    }

    boolean working() {
        if (current.working()) return true;
        for (var other : parked.values()) if (other.working()) return true;
        return false;
    }

    void usageImported() {
        current.usageImported();
        for (var session : parked.values()) session.usageImported();
    }

    void stopAll() {
        closing = true;
        current.stop();
        for (var other : parked.values()) other.stop();
    }

    boolean active(String id) {
        var session = owner(id);
        return session != null && session.busy();
    }

    boolean hasBackgroundWork() {
        for (var other : parked.values()) if (other.busy()) return true;
        return false;
    }

    /** Switch instantly when a conversation is still subscribed. Never resume it a second time. */
    boolean select(String id) {
        ChatSession next = parked.remove(id);
        if (next == null) return false;
        switchTo(next);
        history.select(id);
        return true;
    }

    ChatSession newDraft(String cwd) {
        ChatSession next = new ChatSession(this, cwd);
        next.readyForInput();
        switchTo(next);
        return next;
    }

    private void switchTo(ChatSession next) {
        if (current.working()) {
            parked.put(current.id(), current);
            selection++;
        } else current.leave();
        current = next;
    }

    Map<String, Task> tasks() {
        // Keep recent background results immediately accessible without retaining unbounded histories.
        int finished = 0;
        for (var other : parked.values()) if (!other.busy()) finished++;
        var it = parked.values().iterator();
        while (finished > 2 && it.hasNext()) {
            var other = it.next();
            if (other.busy()) continue;
            it.remove();
            other.leave();
            finished--;
        }
        var result = new LinkedHashMap<String, Task>();
        for (var other : parked.values()) other.describe(result);
        if (current.working() && !current.id().isEmpty()) current.describe(result);
        return Map.copyOf(result);
    }
}
