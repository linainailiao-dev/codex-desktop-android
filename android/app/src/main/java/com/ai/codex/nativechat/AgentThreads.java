package com.ai.codex.nativechat;

import com.ai.codex.nativechat.timeline.Timeline;

import static com.ai.codex.nativechat.transport.Protocol.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Read-only view of a single conversation's descendants. Runs on the app-server worker. */
final class AgentThreads {
    record Agent(String id, String parent, String name, String model, String cwd,
                 String status, long updated, boolean active) { }
    record Index(List<Agent> agents, String error) { }
    record Part(String id, List<Timeline.Row> rows) { }
    record Page(List<Part> parts, String next, String status, String error) { }

    private final String root;
    private final LinkedHashMap<String, Agent> found = new LinkedHashMap<>();
    private final HashSet<String> cursors = new HashSet<>();
    private volatile boolean cancelled;

    AgentThreads(String root) { this.root = root; }
    void cancel() { cancelled = true; }

    private boolean live(ChatSession session) {
        return !cancelled && !root.isEmpty() && root.equals(session.id()) && session.workspace.current == session;
    }

    private static String field(JSONObject item, String key) {
        if (item == null || !(item.opt(key) instanceof String value)) return "";
        return limit(value.strip().replace('\n', ' ').replace('\r', ' '), 100);
    }

    private void add(JSONObject thread) {
        String id = str(thread, "id");
        if (id.isBlank() || id.equals(root)) return;
        JSONObject source = thread.optJSONObject("source");
        JSONObject sub = source == null ? null : source.optJSONObject("subAgent");
        JSONObject spawn = sub == null ? null : sub.optJSONObject("thread_spawn");
        String parent = str(thread, "parentThreadId");
        if (parent.isEmpty()) parent = str(spawn, "parent_thread_id");
        if (parent.isEmpty() || parent.equals(id)) return;
        String name = field(thread, "name");
        if (name.isEmpty()) name = field(thread, "agentNickname");
        if (name.isEmpty()) name = field(spawn, "agent_nickname");
        String path = field(spawn, "agent_path");
        if (!path.isEmpty()) path = path.substring(path.lastIndexOf('/') + 1);
        if (name.isEmpty()) name = path;
        if (name.isEmpty()) name = field(thread, "agentRole");
        if (name.isEmpty()) name = "子代理";
        String model = field(thread, "model");
        String effort = field(thread, "reasoningEffort");
        if (!effort.isEmpty()) model += (model.isEmpty() ? "" : " · ") + effortLabel(effort);
        JSONObject status = thread.optJSONObject("status");
        String type = str(status, "type");
        String label = switch (type) {
            case "active" -> array(status, "activeFlags").length() > 0 ? "待确认" : "运行中";
            case "idle" -> "空闲";
            case "systemError" -> "异常";
            default -> "历史";
        };
        found.putIfAbsent(id, new Agent(id, parent, name, model, str(thread, "cwd"), label,
                thread.optLong("updatedAt"), "active".equals(type)));
    }

    // A tool receiver may refer to the parent or to an unrelated thread. Require the
    // backend's parent chain to reach our root before allowing any transcript read.
    private void finish(String error, Consumer<Index> reply) {
        var allowed = new HashSet<String>();
        allowed.add(root);
        boolean changed;
        do {
            changed = false;
            for (Agent agent : found.values())
                if (allowed.contains(agent.parent())) changed |= allowed.add(agent.id());
        } while (changed);
        found.keySet().retainAll(allowed);
        reply.accept(new Index(List.copyOf(found.values()), error));
    }

    void list(ChatSession session, String target, Consumer<Index> reply) {
        if (!live(session)) return;
        found.clear();
        cursors.clear();
        scan(session, false, "", target, reply);
    }

    private void scan(ChatSession session, boolean archived, String cursor, String target, Consumer<Index> reply) {
        var kinds = new JSONArray().put("subAgent").put("subAgentThreadSpawn")
                .put("subAgentOther").put("subAgentReview").put("subAgentCompact");
        session.workspace.rpc(session, "thread/list", object("ancestorThreadId", root, "sourceKinds", kinds,
                "archived", archived, "modelProviders", new JSONArray(), "useStateDbOnly", true,
                "limit", 100, "sortKey", "updated_at", "cursor", cursor.isEmpty() ? null : cursor), (result, error) -> {
            if (!live(session)) return;
            JSONArray threads = array(result, "data");
            for (int i = 0; i < threads.length(); i++) add(threads.optJSONObject(i));
            String next = str(result, "nextCursor");
            if (error == null && !next.isEmpty() && cursors.add(next)) {
                scan(session, archived, next, target, reply);
            } else if (error == null && !archived) {
                cursors.clear();
                scan(session, true, "", target, reply);
            } else {
                String problem = error == null ? "" : "子代理列表读取不完整，请刷新重试";
                // A newly spawned thread can precede the local history index.
                if (!target.isEmpty() && !target.equals(root) && !found.containsKey(target)) {
                    session.workspace.rpc(session, "thread/read", object("threadId", target, "includeTurns", false),
                            (metadata, ignored) -> {
                        if (!live(session)) return;
                        JSONObject thread = metadata == null ? null : metadata.optJSONObject("thread");
                        if (target.equals(str(thread, "id"))) add(thread);
                        finish(problem, reply);
                    });
                } else finish(problem, reply);
            }
        });
    }

    void read(ChatSession session, String id, String cursor, Consumer<Page> reply) {
        if (!live(session)) return;
        Agent agent = found.get(id);
        if (agent == null) {
            reply.accept(new Page(List.of(), "", "", "找不到此子代理，请刷新列表"));
            return;
        }
        session.workspace.rpc(session, "thread/turns/list", object("threadId", id, "limit", 8, "itemsView", "full",
                "sortDirection", "desc", "cursor", cursor.isEmpty() ? null : cursor), (result, error) -> {
            if (!live(session)) return;
            if (error != null) {
                reply.accept(new Page(List.of(), "", "", "暂时无法读取子代理会话，请刷新重试"));
                return;
            }
            JSONArray data = array(result, "data");
            var parts = new ArrayList<Part>();
            for (int i = data.length() - 1; i >= 0; i--) {
                JSONObject turn = data.optJSONObject(i);
                String turnId = str(turn, "id");
                if (turnId.isEmpty()) continue;
                var timeline = new Timeline();
                timeline.setProject(agent.cwd());
                JSONArray items = array(turn, "items");
                for (int j = 0; j < items.length(); j++) {
                    JSONObject item = items.optJSONObject(j);
                    if (item == null) continue;
                    if ("agentMessage".equals(str(item, "type"))) {
                        JSONObject mod = item.optJSONObject("moderation");
                        if (mod != null && !"show".equals(str(mod.optJSONObject("display"), "mode"))) continue;
                    }
                    timeline.item(turnId, item, !"inProgress".equals(str(item, "status")));
                }
                timeline.turnStatus(turn);
                parts.add(new Part(turnId, timeline.snapshot()));
            }
            String status = switch (str(data.optJSONObject(0), "status")) {
                case "inProgress" -> "运行中";
                case "completed" -> "已完成";
                case "failed" -> "失败";
                case "interrupted" -> "已中断";
                default -> agent.status();
            };
            String next = str(result, "nextCursor");
            reply.accept(new Page(List.copyOf(parts), next.equals(cursor) ? "" : next, status, ""));
        });
    }
}
