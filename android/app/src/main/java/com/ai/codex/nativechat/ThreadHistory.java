package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.transport.Protocol.*;

import com.ai.codex.nativechat.ChatSession.ThreadInfo;
import com.ai.codex.nativechat.collections.VersionedList;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Single owner of the history index. Native preferences store IDs only, never messages. */
final class ThreadHistory {
    interface Preferences {
        default List<String> pinnedThreads() { return List.of(); }
        default boolean savePinnedThreads(List<String> ids) { return false; }
        default String selectedThread() { return ""; }
        default boolean saveSelectedThread(String id) { return true; }
    }

    private final ChatSession.Rpc rpc;
    private final Preferences store;
    private final Consumer<String> warn;
    private final LinkedHashMap<String, ThreadInfo> index = new LinkedHashMap<>();
    private final Map<String, ThreadInfo> changes = new HashMap<>();
    private VersionedList<ThreadInfo> snapshot = VersionedList.empty();
    private final Map<String, Integer> positions = new HashMap<>();
    private final LinkedHashSet<String> pins;
    private String selected;
    private boolean selectionChecked;
    private Runnable onRestore;
    private String cursor = "";
    private boolean loading, again;

    ThreadHistory(ChatSession.Rpc rpc, Preferences store, Consumer<String> warn) {
        this.rpc = rpc;
        this.store = store;
        this.warn = warn;
        pins = new LinkedHashSet<>(store.pinnedThreads());
        selected = store.selectedThread();
    }

    List<ThreadInfo> rows() {
        // A burst of confirmed deletions preserves the order of all remaining entries.
        // Compact only when publishing a new state. get(id) always reflects the latest reply.
        if (snapshot.size() > index.size()) {
            var kept = new ArrayList<ThreadInfo>(index.size());
            for (var item : snapshot) if (index.containsKey(item.id())) kept.add(item);
            freeze(kept);
        }
        return snapshot;
    }
    boolean loading() { return loading; }
    boolean more() { return !cursor.isEmpty(); }
    ThreadInfo get(String id) { return index.get(id); }
    boolean hasSelection() { return !selected.isEmpty(); }

    void select(String id) {
        if (id.equals(selected)) return;
        selected = id;
        if (!store.saveSelectedThread(id)) warn.accept("无法保存当前会话选择。");
    }

    // The settings and first history page arrive in either order on cold start.
    void restoreSelection(Consumer<ThreadInfo> ready) {
        if (loading) {
            onRestore = () -> restoreSelection(ready);
            return;
        }
        ThreadInfo row = get(selected);
        if (row == null && selectionChecked) select("");
        ready.accept(row);
    }

    static ThreadInfo parse(JSONObject data) {
        String id = str(data, "id");
        if (id.isBlank()) return null;
        String name = str(data, "name");
        if (name.isBlank()) name = str(data, "preview");
        name = name.isBlank() ? "未命名会话" : limit(name.strip().replace('\n', ' ').replace('\r', ' '), 100);
        return new ThreadInfo(id, name, str(data, "cwd"), data.optLong("updatedAt"), str(data, "projectId"),
                false, !str(data, "forkedFromId").isBlank());
    }

    private void publish() {
        var result = new ArrayList<ThreadInfo>(index.size());
        index.replaceAll((id, item) -> item.pin(pins.contains(id)));
        for (String id : pins) {
            var item = index.get(id);
            if (item != null) result.add(item);
        }
        var ordinary = new ArrayList<ThreadInfo>();
        for (var item : index.values()) if (!item.pinned()) ordinary.add(item);
        ordinary.sort((a, b) -> Long.compare(b.time(), a.time()));
        result.addAll(ordinary);
        freeze(result);
    }

    private void freeze(List<ThreadInfo> result) {
        positions.clear();
        for (int i = 0; i < result.size(); i++) positions.put(result.get(i).id(), i);
        snapshot = VersionedList.copyOf(result);
    }

    void pin(String id, boolean enabled) {
        if (pinMany(List.of(id), enabled) < 0) warn.accept("无法保存置顶顺序，请重试。");
    }

    // Publish once, after the entire new order is persisted. Existing pins keep their relative order.
    int pinMany(List<String> ids, boolean enabled) {
        var affected = new LinkedHashSet<String>();
        for (String id : ids)
            if (index.containsKey(id) && pins.contains(id) != enabled) affected.add(id);
        if (affected.isEmpty()) return 0;
        var next = new LinkedHashSet<String>();
        if (enabled) next.addAll(affected);
        next.addAll(pins);
        if (!enabled) next.removeAll(affected);
        if (!store.savePinnedThreads(List.copyOf(next))) return -1;
        pins.clear();
        pins.addAll(next);
        if (loading) for (String id : affected) changes.put(id, index.get(id));
        publish();
        return affected.size();
    }

    void put(ThreadInfo entry) {
        String id = entry.id();
        entry = entry.pin(pins.contains(id));
        if (loading) changes.put(id, entry);
        var old = index.get(id);
        if (entry.equals(old)) return;
        index.put(id, entry);
        // Renames and metadata changes leave the stable time/pin order intact.
        if (old != null && (entry.pinned() || entry.time() == old.time()))
            snapshot = snapshot.replacing(positions.get(id), entry);
        else publish();
    }

    void rename(String id, String name) {
        var item = index.get(id);
        if (item != null && !item.title().equals(name)) put(item.rename(name));
    }

    void remove(String id) {
        if (id.isEmpty()) return;
        if (id.equals(selected)) select("");
        if (pins.remove(id)) store.savePinnedThreads(List.copyOf(pins));
        if (loading) changes.put(id, null);
        index.remove(id);
    }

    void fetch(boolean more) {
        if (loading) { if (!more) again = true; return; }
        if (more && cursor.isEmpty()) return;
        loading = true;
        changes.clear();
        rpc.call("thread/list", object("limit", 40, "sortKey", "updated_at", "modelProviders", new JSONArray(),
                "archived", false, "cursor", more ? cursor : null), (result, error) -> {
            if (error != null) {
                warn.accept("读取会话失败 · " + error);
                finish();
                return;
            }
            var page = new LinkedHashMap<String, ThreadInfo>();
            if (more) page.putAll(index);
            readPage(result, page, null);
            String next = str(result, "nextCursor");
            cursor = more && next.equals(cursor) ? "" : next;
            var missing = new LinkedHashSet<String>();
            if (!more && hasSelection() && !page.containsKey(selected)) missing.add(selected);
            if (!more) for (String id : pins) if (!page.containsKey(id)) missing.add(id);
            fetchMissing(page, new ArrayList<>(missing), 0);
        });
    }

    private static void readPage(JSONObject result, Map<String, ThreadInfo> page, List<String> allowed) {
        JSONArray data = array(result, "data");
        for (int i = 0; i < data.length(); i++) {
            ThreadInfo item = parse(data.optJSONObject(i));
            if (item != null && (allowed == null || allowed.contains(item.id()))) page.put(item.id(), item);
        }
    }

    // The selected conversation and pins may be older than the first 40 rows.
    private void fetchMissing(Map<String, ThreadInfo> page, List<String> missing, int offset) {
        if (offset < missing.size() && !again) {
            int end = Math.min(missing.size(), offset + 100);
            List<String> ids = missing.subList(offset, end);
            rpc.call("thread/list", object("limit", 100, "includedThreadIds", new JSONArray(ids),
                    "archived", false, "modelProviders", new JSONArray()), (result, error) -> {
                if (error == null) {
                    readPage(result, page, ids);
                    // A temporary failure or incomplete page must not erase the startup selection.
                    if (ids.contains(selected) && result.optJSONArray("data") != null
                            && str(result, "nextCursor").isEmpty()) selectionChecked = true;
                } else {
                    for (String id : ids) if (index.containsKey(id)) page.put(id, index.get(id));
                    warn.accept("部分会话暂时无法刷新");
                }
                fetchMissing(page, missing, end);
            });
            return;
        }
        // A late page must not resurrect a deleted chat or undo a rename or fork.
        for (var entry : changes.entrySet()) {
            if (entry.getValue() == null) page.remove(entry.getKey());
            else page.put(entry.getKey(), entry.getValue());
        }
        index.clear();
        index.putAll(page);
        publish();
        finish();
    }

    private void finish() {
        changes.clear();
        loading = false;
        var ready = onRestore;
        onRestore = null;
        if (ready != null) ready.run();
        if (again) { again = false; fetch(false); }
    }
}
