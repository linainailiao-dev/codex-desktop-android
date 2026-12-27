package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.transport.Protocol.object;

import java.util.ArrayDeque;
import java.util.ArrayList;
import org.json.JSONObject;

/** Replay background work, with enough virtual time between inputs for a publication. */
public final class BackgroundProbe {
    private static final String PROJECT = "/synthetic/project";
    private static volatile Object sink;
    private final ArrayList<String> messages = new ArrayList<>();
    private final int commands;
    public int requests;

    public BackgroundProbe(int count) {
        commands = count;
        for (int i = 1; i <= count; i++) {
            String id = "item" + i;
            var data = object("id", id, "type", "commandExecution", "command", "pwd");
            add("item/started", object("item", data));
            add("item/commandExecution/outputDelta", object("itemId", id, "delta", PROJECT + "\n"));
            var counters = object("inputTokens", 128, "outputTokens", i * 10, "totalTokens", 128 + i * 10);
            var usage = object("tokenUsage", object("modelContextWindow", 200000, "total", counters, "last", counters));
            add("thread/tokenUsage/updated", usage);
            add("thread/tokenUsage/updated", usage);
            add("item/completed", object("item", object("id", id, "type", "commandExecution", "status", "completed",
                    "command", "pwd", "aggregatedOutput", PROJECT + "\n", "exitCode", 0)));
        }
        add("turn/completed", object("turn", object("id", "b", "status", "completed")));
    }

    private void add(String method, JSONObject params) {
        try {
            params.put("threadId", "a");
            params.put("turnId", "b");
            messages.add(object("method", method, "params", params).toString());
        } catch (Exception badInput) { throw new AssertionError(badInput); }
    }

    private static void reply(ChatSession session, String wire, String method, JSONObject result) throws Exception {
        JSONObject request = new JSONObject(wire);
        if (!method.equals(request.getString("method"))) throw new AssertionError(method);
        session.receive(object("id", request.get("id"), "result", result).toString());
    }

    public long run() throws Exception {
        requests = 0;
        var sent = new ArrayDeque<String>();
        long[] now = {5_000L};
        var session = new ChatSession("/synthetic/usr", PROJECT, s -> s, sent::add, () -> now[0]);
        session.readyForInput();
        session.submit("draft", "测试");
        reply(session, sent.remove(), "thread/start", object("thread", object("id", "a"), "cwd", PROJECT,
                "model", "local", "approvalPolicy", "on-request", "reasoningEffort", "high"));
        reply(session, sent.remove(), "turn/start", object("threadId", "a", "turn",
                object("id", "b", "status", "inProgress")));
        var previous = session.state();
        if (!previous.working()) throw new AssertionError("session start");
        for (String message : messages) {
            now[0] += 50;
            if (session.workspace.receive(message, false)) {
                requests++;
                var next = session.state();
                if (!next.equals(previous)) sink = previous = next;
            }
        }
        // Completion schedules one history refresh. No request is sent over a socket.
        if (sent.size() != 1 || !"thread/list".equals(new JSONObject(sent.remove()).getString("method")))
            throw new AssertionError("history refresh");
        if (previous.working() || previous.usage().total().tokens() != 128 + commands * 10)
            throw new AssertionError("final status");
        long hash = previous.usage().total().tokens();
        int seen = 0;
        for (var row : previous.rows()) {
            if (row.tool()) seen++;
            hash = hash * 31 + row.text().hashCode();
        }
        if (seen != commands) throw new AssertionError("dropped output");
        return hash;
    }
}
