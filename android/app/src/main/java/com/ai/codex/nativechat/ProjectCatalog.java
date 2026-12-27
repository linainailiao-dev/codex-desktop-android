package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.transport.Protocol.*;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Codex project IDs are shared with the desktop. A folder path alone is not a project. */
final class ProjectCatalog {
    record Project(String id, String name, List<String> roots) {
        String path() { return roots.get(0); }
    }
    record State(List<Project> items, boolean loading, boolean more, boolean saving, String error) {
        static State empty() { return new State(List.of(), false, false, false, ""); }
        Project find(String id) {
            if (!id.isEmpty()) for (var entry : items) if (entry.id().equals(id)) return entry;
            return null;
        }
        Project forRoot(String path) {
            for (var entry : items) if (entry.roots().contains(path)) return entry;
            return null;
        }
    }

    private final ChatSession.Rpc rpc;
    private final Consumer<String> warn;
    private final LinkedHashMap<String, Project> entries = new LinkedHashMap<>();
    private List<Project> items = List.of();
    private boolean loading, saving, again;
    private String cursor = "", error = "";
    private String retryPath = "", retryKey = "";

    ProjectCatalog(ChatSession.Rpc rpc, Consumer<String> warn) {
        this.rpc = rpc;
        this.warn = warn;
    }

    State state() { return new State(items, loading, !cursor.isEmpty(), saving, error); }

    private static Project parse(JSONObject row) {
        String id = str(row, "id");
        if (id.isBlank()) return null;
        JSONArray list = array(row, "roots");
        ArrayList<String> roots = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            String path = str(list.optJSONObject(i), "path");
            if (path.startsWith("/") && !roots.contains(path)) roots.add(path);
        }
        if (roots.isEmpty()) return null;
        String name = str(row, "name").strip();
        if (name.isEmpty()) name = new File(roots.get(0)).getName();
        return new Project(id, name, List.copyOf(roots));
    }

    void changed() {
        if (loading || saving) again = true;
        else fetch(false);
    }

    void fetch(boolean more) {
        if (loading || saving || (more && cursor.isEmpty())) return;
        loading = true;
        again = false;
        error = "";
        rpc.call("project/list", object("limit", 100, "cursor", more ? cursor : null), (result, failure) -> {
            loading = false;
            if (failure != null) error = "项目加载失败，点此重试";
            else {
                if (!more) entries.clear();
                JSONArray data = array(result, "data");
                for (int i = 0; i < data.length(); i++) {
                    Project project = parse(data.optJSONObject(i));
                    if (project != null) entries.put(project.id(), project);
                }
                items = List.copyOf(entries.values());
                String next = str(result, "nextCursor");
                cursor = more && next.equals(cursor) ? "" : next;
            }
            if (again) fetch(false);
        });
    }

    static boolean validName(String name) {
        return !name.isBlank() && name.length() <= 120 && !name.codePoints().anyMatch(Character::isISOControl);
    }

    void add(String path, String name, Consumer<Project> selected) {
        if (saving || loading) { warn.accept("正在更新项目，请稍后再试。"); return; }
        Project existing = state().forRoot(path);
        if (existing != null) { selected.accept(existing); return; }
        if (!validName(name)) { warn.accept("请使用 1 至 120 个字符的项目名。"); return; }
        if (!retryPath.equals(path)) {
            retryKey = UUID.randomUUID().toString();
            retryPath = path;
        }
        saving = true;
        rpc.call("project/create", object("name", name.strip(), "roots", new JSONArray().put(object("path", path)),
                "idempotencyKey", retryKey), (result, failure) -> {
            Project project = complete(result, failure);
            if (project != null && project.roots().contains(path)) {
                retryPath = retryKey = "";
                selected.accept(project);
            } else if (project != null) warn.accept("项目目录与选择不一致，未切换当前会话。");
        });
    }

    void rename(Project project, String name) {
        if (saving || loading || !items.contains(project) || !validName(name)) return;
        saving = true;
        rpc.call("project/update", object("projectId", project.id(), "name", name.strip()), this::complete);
    }

    private Project complete(JSONObject result, String failure) {
        saving = false;
        Project project = result == null ? null : parse(result.optJSONObject("project"));
        if (project == null || failure != null) {
            warn.accept("保存项目失败，请刷新项目列表后重试。" + (failure == null ? "" : "\n" + limit(failure, 160)));
            if (again) fetch(false);
            return null;
        }
        entries.put(project.id(), project);
        items = List.copyOf(entries.values());
        if (again) fetch(false);
        return project;
    }
}
