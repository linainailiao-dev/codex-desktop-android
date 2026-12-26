package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.Protocol.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Live items and paged history have the same identity and presentation. */
final class Timeline {
    enum Kind { USER, ASSISTANT, PLAN, TOOL, WEB, SUBTASK, NOTICE, IMAGES }
    record Row(String key, Kind kind, String title, String text, boolean streaming, List<ChatImage> images,
               ChatFiles files, List<String> agentIds, List<Site> sites, int commandEnd) {
        Row(String key, Kind kind, String title, String text, boolean streaming, List<ChatImage> images,
            ChatFiles files, List<String> agentIds, List<Site> sites) {
            this(key, kind, title, text, streaming, images, files, agentIds, sites, 0);
        }
        Row withText(String value, boolean live) {
            return new Row(key, kind, title, value, live, images, files, agentIds, sites, commandEnd);
        }
        Row(String key, Kind kind, String title, String text, boolean streaming, List<ChatImage> images,
            ChatFiles files, List<String> agentIds) {
            this(key, kind, title, text, streaming, images, files, agentIds, List.of());
        }
        Row(String key, Kind kind, String title, String text, boolean streaming, List<ChatImage> images,
            ChatFiles files) {
            this(key, kind, title, text, streaming, images, files, List.of());
        }
        boolean tool() { return kind == Kind.TOOL || kind == Kind.SUBTASK || kind == Kind.WEB; }
        Row(String key, Kind kind, String title, String text, boolean streaming, List<ChatImage> images) {
            this(key, kind, title, text, streaming, images, ChatFiles.NONE);
        }
        Row(String key, Kind kind, String title, String text, boolean streaming) {
            this(key, kind, title, text, streaming, List.of());
        }
    }
    record Site(String title, String host, String url) { }

    // Only accept actual web addresses in public result fields. Search queries
    // alone are not URLs and must never be sent to a search engine on a tap.
    private static void site(LinkedHashMap<String, Site> links, String url, String title) {
        if (url.isBlank() || url.length() > 8192 || links.size() >= 40) return;
        try {
            var uri = java.net.URI.create(url.strip());
            if (!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme())) return;
            if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getPort() > 65535 || uri.getPort() == 0
                    || url.codePoints().anyMatch(c -> Character.getType(c) == Character.FORMAT)) return;
            String name = limit(title.replaceAll("[\\p{Cc}\\p{Cf}]+", " ").strip(), 140);
            String address = uri.toASCIIString();
            links.putIfAbsent(address, new Site(name, uri.getHost(), address));
        } catch (IllegalArgumentException invalid) { /* Ignore malformed links. */ }
    }

    private static void results(LinkedHashMap<String, Site> links, JSONArray data, int depth) {
        if (depth > 2) return;
        for (int i = 0; i < Math.min(data.length(), 64) && links.size() < 40; i++) {
            Object raw = data.opt(i);
            if (raw instanceof String value) site(links, value, "");
            else if (raw instanceof JSONObject item) {
                String label = item.opt("title") instanceof String name ? name : "";
                for (String key : List.of("url", "link", "href"))
                    if (item.opt(key) instanceof String url) site(links, url, label);
                for (String key : List.of("results", "sources", "links", "items", "content")) {
                    JSONArray children = item.optJSONArray(key);
                    if (children != null) results(links, children, depth + 1);
                }
            }
        }
    }

    private static Row web(String id, JSONObject item, boolean done, Row old) {
        JSONObject action = item.optJSONObject("action");
        String query = str(item, "query").strip();
        if (query.isEmpty()) query = str(action, "query").strip();
        if (query.isEmpty() && old != null) query = old.text();
        var links = new LinkedHashMap<String, Site>();
        results(links, array(item, "results"), 0);
        results(links, array(action, "results"), 0);
        site(links, str(action, "url"), "");
        site(links, str(item, "url"), "");
        if (links.isEmpty()) site(links, query, "");
        if (links.isEmpty() && old != null) for (Site link : old.sites()) links.put(link.url(), link);
        String title = switch (str(action, "type")) {
            case "openPage" -> "查看网页";
            case "findInPage" -> "页内查找";
            default -> "网页搜索";
        };
        return new Row(id, Kind.WEB, title, limit(query, 2048), !done,
                List.of(), ChatFiles.NONE, List.of(), List.copyOf(links.values()));
    }

    interface Edits {
        void begin(Timeline owner, String cwd);
        void event(Timeline owner, String key, JSONObject item, boolean done);
        void end(Timeline owner);
        ChatFiles links(String cwd, String key, String workingDir, String command);
    }

    private String cwd = "";
    private Edits edits;
    void onEdits(Edits listener) { edits = listener; }
    void watch() { if (edits != null) edits.begin(this, cwd); }
    void unwatch() { if (edits != null) edits.end(this); }

    void liveItem(String turn, JSONObject item, boolean done) {
        String type = str(item, "type");
        if (edits != null && ("commandExecution".equals(type) || "fileChange".equals(type)))
            edits.event(this, key(turn, str(item, "id")), item, done);
        item(turn, item, done);
    }

    boolean observed(String key, ChatFiles writes) {
        Row row = rows.get(key);
        if (row == null || row.streaming() || row.commandEnd() == 0 || writes.paths().isEmpty()) return false;
        var files = ChatFiles.merged(row.files(), writes);
        if (files.equals(row.files())) return false;
        put(new Row(key, row.kind(), row.title(), row.text(), false, row.images(), files,
                row.agentIds(), row.sites(), row.commandEnd()));
        return true;
    }

    private java.util.function.Consumer<ChatImage> capture;
    void onImageViewed(java.util.function.Consumer<ChatImage> sink) { capture = sink; }
    void setProject(String path) { cwd = path; }

    private static final int CHAT_LIMIT = 128 * 1024;
    private static final int TOOL_LIMIT = 16 * 1024;
    private final LinkedHashMap<String, Row> rows = new LinkedHashMap<>();
    private final LinkedHashMap<String, StringBuilder> buffers = new LinkedHashMap<>();
    private final LinkedHashMap<String, String> patches = new LinkedHashMap<>();
    private final LinkedHashMap<String, ChatFiles> pendingFiles = new LinkedHashMap<>();
    private boolean dirty = true;
    private List<Row> cached = List.of();

    void clear() {
        dirty = true;
        rows.clear();
        buffers.clear();
        patches.clear();
        pendingFiles.clear();
        cached = List.of();
    }

    void notice(String id, String text) {
        put(new Row(id, Kind.NOTICE, "", text, false));
    }

    private void put(Row row) {
        if (row.key().isEmpty()) return;
        if (!row.streaming() && (row.kind() == Kind.ASSISTANT || row.kind() == Kind.USER)) {
            var files = ChatFiles.parse(row.text(), cwd);
            if (!files.paths().isEmpty())
                row = new Row(row.key(), row.kind(), row.title(), row.text(), false, row.images(), files);
        }
        dirty = true;
        rows.put(row.key(), row);
    }

    List<Row> snapshot() {
        if (!dirty) return cached;
        for (var entry : buffers.entrySet()) {
            Row old = rows.get(entry.getKey());
            if (old == null || !old.streaming()) continue;
            if (old.text().length() != entry.getValue().length())
                rows.put(old.key(), old.withText(entry.getValue().toString(), true));
        }
        List<Row> result = new ArrayList<>();
        boolean previousSentImages = false;
        for (Row row : rows.values()) {
            if (row.tool() || !row.text().isEmpty()) result.add(row);
            if (!row.images().isEmpty()) {
                Row last = result.isEmpty() ? null : result.get(result.size() - 1);
                String key = row.key() + "/images";
                List<ChatImage> images = row.images();
                int slash = row.key().indexOf('/');
                if (last != null && last.kind() == Kind.IMAGES && slash > 0 && row.kind() != Kind.USER
                        && !previousSentImages
                        && last.images().get(0).viewed() == images.get(0).viewed()
                        && last.key().regionMatches(0, row.key(), 0, slash + 1)) {
                    result.remove(result.size() - 1);
                    key = last.key();
                    var merged = new ArrayList<>(last.images());
                    for (ChatImage image : images) {
                        if (merged.stream().noneMatch(prior -> prior.source().equals(image.source())
                                && prior.viewKey().equals(image.viewKey()))) merged.add(image);
                    }
                    images = List.copyOf(merged);
                }
                String title = images.size() == 1 ? "图片" : "图片 · " + images.size() + " 张";
                previousSentImages = row.kind() == Kind.USER;
                if (previousSentImages) {
                    title = "已发送图片" + (images.size() == 1 ? "" : " · " + images.size() + " 张");
                }
                if (images.get(0).viewed()) title = images.size() == 1
                        ? "已查看图片 · " + images.get(0).label() : "已查看 " + images.size() + " 张图片";
                result.add(new Row(key, Kind.IMAGES, title, "", false, images));
            }
        }
        dirty = false;
        return cached = List.copyOf(result);
    }

    void usage(String turn, String value) {
        if (!turn.isEmpty()) notice("usage/" + turn, value);
    }

    void refreshUsage(String thread, TokenUsage.Archive archive) {
        if (thread.isEmpty()) return;
        for (String key : List.copyOf(rows.keySet())) {
            if (!key.startsWith("usage/")) continue;
            String value = archive.summary(thread, key.substring(6));
            if (!value.isEmpty() && !value.equals(rows.get(key).text())) notice(key, value);
        }
    }

    void prepend(JSONArray newestFirst) { prepend(newestFirst, null); }

    void prepend(JSONArray newestFirst, TokenUsage usage) {
        Timeline earlier = new Timeline();
        earlier.setProject(cwd);
        earlier.onEdits(edits);
        for (int i = newestFirst.length() - 1; i >= 0; i--) {
            JSONObject turn = newestFirst.optJSONObject(i);
            JSONArray items = array(turn, "items");
            for (int j = 0; j < items.length(); j++) earlier.item(str(turn, "id"), items.optJSONObject(j), true);
            earlier.turnStatus(turn);
            if (usage != null && turn != null && !"inProgress".equals(str(turn, "status")))
                earlier.usage(str(turn, "id"), usage.past(turn));
        }
        earlier.rows.putAll(rows);
        rows.clear();
        rows.putAll(earlier.rows);
        dirty = true;
    }

    void turnStatus(JSONObject turn) {
        String id = "status/" + str(turn, "id");
        switch (str(turn, "status")) {
            case "interrupted" -> notice(id, "已停止生成");
            case "failed" -> notice(id, "执行失败 · " + description(turn.optJSONObject("error")));
        }
    }

    void finish(JSONObject turn) {
        for (Row row : snapshot()) {
            if (row.streaming()) put(row.withText(row.text(), false));
        }
        buffers.clear();
        patches.clear();
        pendingFiles.clear();
        turnStatus(turn);
    }

    void delta(String id, Kind kind, String delta) {
        if (id.isEmpty() || delta.isEmpty()) return;
        Row row = rows.get(id);
        if (row != null && !row.streaming()) return;
        if (row == null) {
            row = new Row(id, kind, kind == Kind.PLAN ? "计划" : "", "", true);
            put(row);
        }
        String original = row.text();
        StringBuilder text = buffers.computeIfAbsent(id, key -> new StringBuilder(original));
        int remaining = (kind == Kind.TOOL ? TOOL_LIMIT : CHAT_LIMIT) - text.length();
        if (remaining < 0) return;
        text.append(limit(delta, remaining));
        dirty = true;
    }

    private static String content(JSONArray input, List<ChatImage> images) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < input.length() && out.length() < CHAT_LIMIT; i++) {
            JSONObject part = input.optJSONObject(i);
            String text = switch (str(part, "type")) {
                case "text" -> str(part, "text");
                case "image", "localImage", "inputImage", "input_image" -> {
                    ChatImage image = ChatImage.attachment(str(part, "path"));
                    if (image == null) {
                        String url = str(part, "url");
                        if (url.isEmpty()) url = str(part, "image_url");
                        if (url.startsWith("data:image/") && url.length() <= 12 * 1024 * 1024)
                            image = new ChatImage(url, "已发送图片");
                    }
                    if (image == null || images.size() >= 32) yield "[图片]";
                    images.add(image);
                    yield "";
                }
                case "audio", "localAudio" -> "[语音]";
                case "mention", "skill" -> "@" + str(part, "name");
                default -> "";
            };
            if (!text.isEmpty()) {
                if (out.length() > 0) out.append('\n');
                out.append(text);
            }
        }
        return limit(out.toString(), CHAT_LIMIT);
    }

    static String patchText(JSONArray changes) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < changes.length(); i++) {
            JSONObject change = changes.optJSONObject(i);
            if (change == null) continue;
            JSONObject kind = change.optJSONObject("kind");
            String op = switch (str(kind, "type")) {
                case "add" -> "新增";
                case "delete" -> "删除";
                default -> "修改";
            };
            text.append(op).append("  ").append(str(change, "path"));
            if (!str(kind, "move_path").isEmpty()) text.append(" → ").append(str(kind, "move_path"));
            text.append('\n').append(str(change, "diff")).append('\n');
        }
        return text.toString().trim();
    }

    private static String outcome(String status) {
        return switch (status) {
            case "declined" -> " · 已拒绝";
            case "failed" -> " · 失败";
            default -> "";
        };
    }

    void patch(String id, JSONArray changes, boolean done, String status) {
        if (id.isEmpty()) return;
        String text = patchText(changes);
        if (done && text.isEmpty()) text = patchFor(id);
        var earlier = pendingFiles.getOrDefault(id, ChatFiles.NONE);
        var files = changes.length() == 0 ? earlier : ChatFiles.changes(changes, cwd, earlier);
        if (!done) {
            if (!text.isEmpty()) patches.put(id, text);
            pendingFiles.put(id, files);
            files = ChatFiles.NONE;
        } else {
            pendingFiles.remove(id);
            if ("declined".equals(status) || "failed".equals(status)) files = ChatFiles.NONE;
        }
        put(new Row(id, Kind.TOOL, "文件变更" + (changes.length() > 0 ? " · " + changes.length() : "") + outcome(status),
                limit(text, TOOL_LIMIT), !done, List.of(), files));
    }

    String patchFor(String id) { return patches.getOrDefault(id, ""); }

    // Providers can reuse an item ID on the next turn, including after a resume.
    static String key(String turnId, String itemId) {
        return itemId.isEmpty() ? "" : turnId + "/" + itemId;
    }

    // Read only public, completed assistant messages. Never truncate a longer live response.
    boolean restoreReply(String turnId, JSONObject item) {
        if (!"agentMessage".equals(str(item, "type"))) return false;
        String id = key(turnId, str(item, "id")), value = str(item, "text");
        if (id.isEmpty() || value.isBlank()) return false;
        JSONObject moderation = item.optJSONObject("moderation");
        if (moderation != null && !"show".equals(str(moderation.optJSONObject("display"), "mode"))) return false;
        Row old = rows.get(id);
        if (old != null && (!old.streaming() || old.kind() != Kind.ASSISTANT)) return false;
        StringBuilder pending = buffers.get(id);
        String live = pending == null ? old == null ? "" : old.text() : pending.toString();
        if (!value.startsWith(live)) return false;
        item(turnId, item, true);
        return !value.equals(live);
    }

    // Only expose public tool names in the activity indicator, never tool arguments.
    static String toolName(JSONObject item) {
        return switch (str(item, "type")) {
            case "commandExecution" -> "终端";
            case "fileChange" -> "文件编辑器";
            case "mcpToolCall", "dynamicToolCall" -> {
                String source = str(item, "server");
                if (source.isBlank()) source = str(item, "namespace");
                String tool = str(item, "tool");
                String name = (source.isBlank() ? "" : source + " / ") + (tool.isBlank() ? "工具" : tool);
                yield limit(name.replace('\n', ' ').replace('\r', ' '), 100);
            }
            case "webSearch" -> "网页搜索";
            case "imageView" -> "图片查看器";
            case "imageGeneration" -> "图片生成";
            case "sleep" -> "定时等待";
            case "subAgentActivity", "collabAgentToolCall" -> "子任务";
            case "functionCallOutput" -> limit(str(item, "name"), 80);
            default -> "";
        };
    }

    private static String actionLabel(JSONObject item) {
        if ("subAgentActivity".equals(str(item, "type"))) {
            return switch (str(item, "kind")) {
                case "started" -> "已启动";
                case "interacted" -> "已交互";
                case "interrupted" -> "已中断";
                case "completed" -> "已完成";
                default -> "活动记录";
            };
        }
        return switch (str(item, "tool")) {
            case "spawnAgent" -> "创建";
            case "sendInput", "sendMessage" -> "发送消息";
            case "resumeAgent" -> "恢复";
            case "followupTask" -> "追加任务";
            case "wait" -> "等待结果";
            case "interruptAgent" -> "请求停止";
            case "closeAgent" -> "关闭";
            case "listAgents" -> "查看进度";
            default -> "协作记录";
        };
    }

    private static String stateLabel(JSONObject event) {
        return switch (str(event, "status")) {
            case "pendingInit" -> "准备中";
            case "inProgress", "running" -> "执行中";
            case "completed" -> "已完成";
            case "interrupted" -> "已中断";
            case "errored", "failed" -> "失败";
            case "shutdown" -> "已关闭";
            case "notFound" -> "未找到";
            default -> "";
        };
    }

    // Keep navigation references separate from rendered, copied and quoted text.
    private static List<String> targets(JSONObject item) {
        var ids = new java.util.LinkedHashSet<String>();
        if (item.opt("agentThreadId") instanceof String agent) ids.add(agent);
        JSONArray receivers = array(item, "receiverThreadIds");
        for (int i = 0; i < receivers.length(); i++)
            if (receivers.opt(i) instanceof String receiver) ids.add(receiver);
        JSONObject states = item.optJSONObject("agentsStates");
        if (states != null) for (var keys = states.keys(); keys.hasNext();) ids.add(keys.next());
        ids.removeIf(id -> id.isBlank() || id.length() > 128 || id.equals(str(item, "senderThreadId")));
        return List.copyOf(ids);
    }

    // Display only recorded events and completed replies. Do not render prompts, IDs or raw tool data.
    private static Row subtask(String id, JSONObject item, boolean done, Row old) {
        String action = actionLabel(item);
        String state = stateLabel(item);
        String title = "子任务 · " + action + (state.isEmpty() ? "" : " · " + state);
        var text = new StringBuilder("这是 Codex 把部分工作交给其他助手处理时留下的记录。")
                .append("\n\n").append(state.isEmpty() ? "事件　" : "操作　").append(action);
        if (!state.isEmpty()) text.append("\n操作状态　").append(state);
        if (item.opt("model") instanceof String model && model.matches("[a-zA-Z0-9._:/+@-]{1,128}"))
            text.append("\n模型　").append(model);
        if (item.opt("reasoningEffort") instanceof String effort && effort.matches("[a-z]{1,20}"))
            text.append("\n思考强度　").append(Protocol.effortLabel(effort));
        JSONObject agents = item.optJSONObject("agentsStates");
        boolean hasReply = false;
        if (agents != null) {
            int count = 0;
            for (var keys = agents.keys(); keys.hasNext() && text.length() < TOOL_LIMIT;) {
                JSONObject agent = agents.optJSONObject(keys.next());
                String status = stateLabel(agent);
                if (status.isEmpty()) continue;
                text.append("\n\n子任务");
                if (agents.length() > 1) text.append(" ").append(++count);
                text.append("　").append(status);
                if ("completed".equals(str(agent, "status")) && agent.opt("message") instanceof String reply
                        && !reply.isBlank()) {
                    text.append("\n").append(limit(reply.strip(), TOOL_LIMIT));
                    hasReply = true;
                }
            }
        }
        if (!hasReply) text.append("\n\n这条记录没有附带单独的回复。");
        var ids = targets(item);
        if (ids.isEmpty() && old != null) ids = old.agentIds();
        return new Row(id, Kind.SUBTASK, title, limit(text.toString(), TOOL_LIMIT), !done,
                List.of(), ChatFiles.NONE, ids);
    }

    static boolean succeeded(JSONObject item) {
        String status = str(item, "status");
        return (status.isEmpty() || "completed".equals(status)) && item.optInt("exitCode", 0) == 0;
    }

    void item(String turnId, JSONObject item, boolean done) {
        String id = key(turnId, str(item, "id"));
        if (id.isEmpty()) return;
        Row old = rows.get(id);
        if (old != null && !old.streaming() && !done) return;
        String type = str(item, "type");
        String title = "", value = "";
        Kind kind = Kind.TOOL;
        int commandEnd = 0;
        ChatFiles files = ChatFiles.NONE;
        List<ChatImage> images = List.of();
        switch (type) {
            case "userMessage" -> {
                kind = Kind.USER;
                images = new ArrayList<>();
                value = content(array(item, "content"), images);
            }
            case "agentMessage", "plan" -> {
                kind = "plan".equals(type) ? Kind.PLAN : Kind.ASSISTANT;
                if (kind == Kind.PLAN) title = "计划";
                value = str(item, "text");
            }
            case "commandExecution" -> {
                title = "命令" + outcome(str(item, "status"));
                if (!item.isNull("exitCode")) title += " · 退出码 " + item.optInt("exitCode");
                String command = str(item, "command");
                String prefix = command.isEmpty() && old != null && old.commandEnd() > 0
                        ? old.text().substring(0, old.commandEnd()) : "$ " + command;
                if (done && succeeded(item) && prefix.length() >= 2) {
                    files = ChatFiles.changes(array(item, "changes"), cwd, ChatFiles.NONE);
                    if (edits != null) files = ChatFiles.merged(files, edits.links(cwd, id,
                            str(item, "cwd"), prefix.substring(2)));
                    if (old != null) files = ChatFiles.merged(files, old.files());
                }
                commandEnd = Math.min(TOOL_LIMIT, prefix.length());
                value = prefix + "\n" + str(item, "aggregatedOutput");
            }
            case "fileChange" -> {
                patch(id, array(item, "changes"), done, str(item, "status"));
                return;
            }
            case "subAgentActivity", "collabAgentToolCall" -> {
                put(subtask(id, item, done, old));
                return;
            }
            case "mcpToolCall", "dynamicToolCall", "imageGeneration", "imageGroup", "image_group",
                    "sleep", "functionCallOutput" -> {
                if (done) images = ChatImage.from(item, cwd);
                if (!images.isEmpty()) {
                    put(new Row(id, Kind.IMAGES, "", "", false, List.copyOf(images)));
                    return;
                }
                title = toolName(item);
                if (title.isBlank()) return;
                value = "failed".equals(str(item, "status")) ? "工具调用失败" : "";
                if (done && type.equals("imageGeneration") && value.isEmpty()) value = "未提供可预览的图片数据";
            }
            case "webSearch" -> {
                put(web(id, item, done, old));
                return;
            }
            case "imageView" -> {
                value = str(item, "path");
                ChatImage image = ChatImage.viewed(value, cwd, id);
                if (image != null) {
                    if (capture != null && (old == null || !old.images().contains(image))) capture.accept(image);
                    put(new Row(id, Kind.IMAGES, "", "", false, List.of(image)));
                    return;
                }
                if (old != null && !old.images().isEmpty()) return;
                title = "查看图片";
            }
            case "contextCompaction" -> { title = "已整理上下文"; }
            default -> { return; } // Includes private reasoning, raw metadata and credentials.
        }
        StringBuilder buffer = buffers.get(id);
        if (done && buffer != null) {
            if (value.isEmpty() || ("commandExecution".equals(type) && str(item, "aggregatedOutput").isEmpty()))
                value = buffer.toString();
            buffers.remove(id);
        }
        if (done && kind == Kind.ASSISTANT) {
            images = ChatImage.from(item, cwd);
            value = ChatImage.parseMarkdown(value, cwd, images);
        }
        String text = limit(value, kind == Kind.TOOL ? TOOL_LIMIT : CHAT_LIMIT);
        put(new Row(id, kind, title, text, !done, List.copyOf(images), files,
                List.of(), List.of(), Math.min(commandEnd, text.length())));
    }
}
