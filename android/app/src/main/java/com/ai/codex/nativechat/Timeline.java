package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.Protocol.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Live items and paged history have the same identity and presentation. */
final class Timeline {
    enum Kind { USER, ASSISTANT, PLAN, TOOL, NOTICE, IMAGES }
    record Row(String key, Kind kind, String title, String text, boolean streaming, List<ChatImage> images,
               ChatFiles files) {
        Row(String key, Kind kind, String title, String text, boolean streaming, List<ChatImage> images) {
            this(key, kind, title, text, streaming, images, ChatFiles.NONE);
        }
        Row(String key, Kind kind, String title, String text, boolean streaming) {
            this(key, kind, title, text, streaming, List.of());
        }
    }
    private String cwd = "";
    private java.util.function.Consumer<ChatImage> capture;
    void onImageViewed(java.util.function.Consumer<ChatImage> sink) { capture = sink; }
    void setProject(String path) { cwd = path; }

    private static final int CHAT_LIMIT = 128 * 1024;
    private static final int TOOL_LIMIT = 16 * 1024;
    private final LinkedHashMap<String, Row> rows = new LinkedHashMap<>();
    private final LinkedHashMap<String, StringBuilder> buffers = new LinkedHashMap<>();
    private final LinkedHashMap<String, String> patches = new LinkedHashMap<>();
    private boolean dirty = true;
    private List<Row> cached = List.of();

    void clear() {
        dirty = true;
        rows.clear();
        buffers.clear();
        patches.clear();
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
                rows.put(old.key(), new Row(old.key(), old.kind(), old.title(), entry.getValue().toString(), true));
        }
        List<Row> result = new ArrayList<>();
        boolean previousSentImages = false;
        for (Row row : rows.values()) {
            if (row.kind() == Kind.TOOL || !row.text().isEmpty()) result.add(row);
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

    void prepend(JSONArray newestFirst) {
        Timeline earlier = new Timeline();
        earlier.setProject(cwd);
        for (int i = newestFirst.length() - 1; i >= 0; i--) {
            JSONObject turn = newestFirst.optJSONObject(i);
            JSONArray items = array(turn, "items");
            for (int j = 0; j < items.length(); j++) earlier.item(str(turn, "id"), items.optJSONObject(j), true);
            earlier.turnStatus(turn);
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
            if (row.streaming()) put(new Row(row.key(), row.kind(), row.title(), row.text(), false, row.images()));
        }
        buffers.clear();
        patches.clear();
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
        if (!done) patches.put(id, text);
        put(new Row(id, Kind.TOOL, "文件变更" + (changes.length() > 0 ? " · " + changes.length() : "") + outcome(status),
                limit(text, TOOL_LIMIT), !done));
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
            case "mcpToolCall", "dynamicToolCall", "collabAgentToolCall" -> {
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
            case "subAgentActivity" -> "子任务";
            case "functionCallOutput" -> limit(str(item, "name"), 80);
            default -> "";
        };
    }

    void item(String turnId, JSONObject item, boolean done) {
        String id = key(turnId, str(item, "id"));
        if (id.isEmpty()) return;
        Row old = rows.get(id);
        if (old != null && !old.streaming() && !done) return;
        String type = str(item, "type");
        String title = "", value = "";
        Kind kind = Kind.TOOL;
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
                value = "$ " + str(item, "command") + "\n" + str(item, "aggregatedOutput");
            }
            case "fileChange" -> {
                patch(id, array(item, "changes"), done, str(item, "status"));
                return;
            }
            case "mcpToolCall", "dynamicToolCall", "collabAgentToolCall", "imageGeneration", "imageGroup", "image_group",
                    "sleep", "subAgentActivity", "functionCallOutput" -> {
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
            case "webSearch" -> { title = "网页搜索"; value = str(item, "query"); }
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
        put(new Row(id, kind, title, limit(value, kind == Kind.TOOL ? TOOL_LIMIT : CHAT_LIMIT), !done,
                List.copyOf(images)));
    }
}
