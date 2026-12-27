package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.transport.Protocol.object;

import java.util.ArrayDeque;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Replay actual app-server JSON and the same immutable state comparisons made by the service.
 * Advance model time by 50 ms per update so that each input is a separate publication opportunity.
 * Setup and initialization handshakes are excluded. A final foreground publication is included.
 */
final class EngineProbe implements ChatWorkloads.Batch {
    private static final String CWD = "/synthetic/project";
    private final ArrayDeque<String> sent = new ArrayDeque<>();
    private final ProjectionDriver renderer = new ProjectionDriver();
    private long now;
    private final ChatSession chat = new ChatSession("/synthetic/usr", CWD, p -> p, sent::add, () -> now);
    private final String[] messages;
    private final boolean foreground, thinking;
    private ChatSession.State published;
    private static volatile Object sink;

    static EngineProbe prepare(int n, int count, boolean visible, boolean thinking) {
        try { return new EngineProbe(n, count, visible, thinking); }
        catch (Exception failure) { throw new IllegalStateException(failure); }
    }

    private EngineProbe(int n, int count, boolean visible, boolean thinking) throws Exception {
        foreground = visible;
        this.thinking = thinking;
        chat.connect();
        reply("initialize", object());
        take("initialized");
        var entry = object("id", "a", "cwd", CWD, "preview", "fixture");
        reply("thread/list", object("data", new JSONArray().put(entry)));
        reply("project/list", object("data", new JSONArray()));
        reply("config/read", object("config", object(), "layers", new JSONArray().put(
                object("name", object("type", "user"), "version", "initial"))));
        reply("modelProvider/list", object("data", new JSONArray()));
        reply("account/read", object("requiresOpenaiAuth", true));
        reply("configRequirements/read", object());
        chat.resume(chat.state().history().get(0));
        reply("thread/resume", object("thread", entry, "cwd", CWD, "model", "local",
                "approvalPolicy", "on-request", "approvalsReviewer", "user",
                "sandbox", object("type", "workspaceWrite"), "reasoningEffort", "high"));

        var items = new JSONArray();
        for (int i = 0; i < n; i++) items.put(object("id", "row" + i, "type", "contextCompaction"));
        reply("thread/turns/list", object("data", new JSONArray().put(
                object("id", "past", "status", "completed", "items", items))));
        chat.submit("draft", "fixture");
        reply("turn/start", object("threadId", "a", "turn", object("id", "current", "status", "inProgress")));
        published = chat.state();
        if (!published.working() || published.rows().size() < n || !sent.isEmpty())
            throw new AssertionError("bad engine setup");
        renderer.update(published.rows());
        messages = new String[count];
        for (int i = 0; i < count; i++)
            messages[i] = object("method", thinking ? "item/reasoning/textDelta" : "item/agentMessage/delta",
                    "params", object("threadId", "a", "turnId", "current", "itemId", "reply",
                            "delta", "本次增量 " + i + "\n")).toString();
    }

    private JSONObject take(String method) throws Exception {
        var row = new JSONObject(sent.remove());
        if (!method.equals(row.optString("method"))) throw new AssertionError(method);
        return row;
    }

    private void reply(String method, JSONObject result) throws Exception {
        chat.receive(object("id", take(method).get("id"), "result", result).toString());
    }

    private boolean receive(String message) throws Exception {
        return chat.workspace.receive(message, foreground);
    }

    private void publish(boolean shown) {
        var value = chat.state();
        if (value.activeCount() != 1 || value.waitingCount() != 0) throw new AssertionError("task state");
        if (!value.equals(published)) {
            published = value;
            if (shown) sink = renderer.update(value.rows());
            else sink = value;
        }
    }

    @Override public long run() {
        try {
            for (String message : messages) {
                now += 50;
                if (receive(message)) publish(foreground);
            }
            if (!foreground) {
                publish(false);
                sink = renderer.update(published.rows());
            }
            var rows = published.rows();
            if (thinking) {
                if (!published.progress().equals("正在思考")) throw new AssertionError("progress label");
                return published.progress().hashCode() * 31L + rows.size();
            }
            var last = rows.get(rows.size() - 1);
            if (!last.text().endsWith(" " + (messages.length - 1) + "\n") || !last.streaming())
                throw new AssertionError("missing final update");
            return last.text().hashCode() * 31L + rows.size();
        } catch (Exception failure) { throw new IllegalStateException(failure); }
    }
}
