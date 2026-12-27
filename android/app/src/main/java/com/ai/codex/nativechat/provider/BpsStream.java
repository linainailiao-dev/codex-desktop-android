package com.ai.codex.nativechat.provider;

import static com.ai.codex.nativechat.transport.Protocol.*;
import static com.ai.codex.nativechat.provider.BpsGrant.Problem;
import com.ai.codex.nativechat.transport.EventLines;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Stream text immediately, but release client tools only after the complete terminal batch validates. */
final class BpsStream {
    private static final int MAX_EVENT = 8 * 1024 * 1024;
    private final BpsRequest request;
    private final OutputStream output;
    private final Set<String> waiting = new HashSet<>();
    private final Set<Integer> started = new HashSet<>(), finished = new HashSet<>();
    private String responseId = "";
    private JSONObject usage;
    private int sequence;

    BpsStream(BpsRequest request, OutputStream output) {
        this.request = request;
        this.output = output;
    }

    private void send(JSONObject event) throws IOException, JSONException {
        if (!request.stream) return;
        String type = str(event, "type");
        event.put("sequence_number", sequence++);
        output.write(("event: " + type + "\ndata: " + event + "\n\n").getBytes(StandardCharsets.UTF_8));
        output.flush();
    }

    void failure(String hint) throws IOException {
        try {
            var failure = object("id", responseId, "status", "failed", "output", new JSONArray(),
                    "error", object("code", "bps_error", "message", hint), "usage", usage);
            send(object("type", "response.failed", "response", failure));
        } catch (JSONException ignored) { throw new IOException(); }
    }

    JSONObject read(InputStream upstream) throws IOException, Problem, JSONException {
        var reader = new EventLines(upstream, MAX_EVENT);
        var data = new StringBuilder();
        String event = "";
        while (true) {
            String line;
            try { line = reader.next(); }
            catch (EventLines.TooLong large) { throw new Problem("BPS 流式消息超过大小限制"); }
            if (line == null || line.isEmpty()) {
                if (data.length() != 0) {
                    String json = data.toString();
                    if (json.strip().equals("[DONE]")) break;
                    JSONObject value = receive(event, new JSONObject(json));
                    if (value != null) return value;
                    if (data.capacity() > 65536) data = new StringBuilder();
                    else data.setLength(0);
                }
                if (line == null) break;
                event = "";
            } else if (line.startsWith("event:")) event = line.substring(6).strip();
            else if (line.startsWith("data:")) {
                int start = line.startsWith("data: ") ? 6 : 5;
                int extra = line.length() - start + (data.length() == 0 ? 0 : 1);
                if (extra > MAX_EVENT - data.length()) throw new Problem("BPS 流式消息超过大小限制");
                if (data.length() > 0) data.append('\n');
                data.append(line, start, line.length());
            } else if (line.startsWith(":") && request.stream) {
                output.write(": ping\n\n".getBytes(StandardCharsets.US_ASCII));
                output.flush();
            }
        }
        throw new Problem(502, "BPS 连接提前结束，未收到完成事件");
    }

    private static boolean validType(String value) {
        if (value.isEmpty() || value.length() > 128) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c < 'a' || c > 'z') && (c < '0' || c > '9') && c != '.' && c != '_' && c != '-') return false;
        }
        return true;
    }

    private static boolean supported(JSONObject item) {
        return switch (str(item, "type")) {
            case "message", "reasoning", "compaction" -> true;
            default -> false;
        };
    }

    private JSONObject receive(String event, JSONObject payload) throws Problem, JSONException, IOException {
        String type = str(payload, "type");
        if (type.isEmpty()) type = event;
        if (!validType(type)) return null;
        payload.put("type", type);
        var response = payload.optJSONObject("response");
        if (response != null) {
            if (!str(response, "id").isEmpty()) responseId = str(response, "id");
            if (response.optJSONObject("usage") != null) usage = response.optJSONObject("usage");
        }
        switch (type) {
            case "response.failed", "error", "response.cancelled", "response.incomplete" -> {
                JSONObject error = response == null ? payload.optJSONObject("error") : response.optJSONObject("error");
                String code = str(error, "code");
                throw new Problem(502, switch (code) {
                    case "context_length_exceeded" -> "BPS 上下文过长，请压缩对话或新建会话";
                    case "invalid_encrypted_content" -> "BPS 无法使用旧协议的加密历史，请新建会话";
                    case "rate_limit_exceeded" -> "BPS 请求受限，请稍后重试";
                    case "model_not_found", "model_not_allowed" -> "BPS 模型不可用，请重新读取模型";
                    default -> "BPS 未能完成请求，请检查授权、模型或会话历史";
                });
            }
            case "response.completed" -> {
                if (response == null || !response.optString("status", "completed").equals("completed"))
                    throw new Problem(502, "BPS 返回的完成状态无效");
                finish(response);
                send(payload);
                return response;
            }
            case "response.output_item.added", "response.output_item.done" -> {
                var item = payload.optJSONObject("item");
                boolean done = type.endsWith(".done");
                if (BpsTools.isCall(item)) {
                    if (done) waiting.add(str(item, "call_id"));
                    return null;
                }
                if (!supported(item)) return null;
                (done ? finished : started).add(payload.optInt("output_index", -1));
                send(payload);
            }
            case "response.created", "response.in_progress", "response.queued" -> {
                if (response != null) response.put("output", new JSONArray());
                send(payload);
            }
            default -> {
                if (type.startsWith("response.output_text.") || type.startsWith("response.content_part.")
                        || type.startsWith("response.reasoning") || type.startsWith("response.refusal.")) send(payload);
            }
        }
        return null;
    }

    private void finish(JSONObject response) throws Problem, JSONException, IOException {
        JSONArray items = array(response, "output");
        boolean compacted = false;
        for (int i = 0; i < items.length(); i++) {
            var item = items.getJSONObject(i);
            if (BpsTools.isCall(item)) {
                waiting.remove(str(item, "call_id"));
                item = request.tools.translate(item);
                items.put(i, item);
            } else if (!supported(item)) throw new Problem("BPS 返回了不支持的输出类型，未执行工具");
            if (str(item, "type").equals("compaction")) compacted = true;
        }
        if (!waiting.isEmpty()) throw new Problem("BPS 未确认完整的工具调用，未执行工具");
        if (request.compact && !compacted) throw new Problem("BPS 未返回会话压缩结果");
        if (items.length() == 0 && finished.isEmpty()) throw new Problem(502, "BPS 没有返回内容");
        for (int i = 0; request.stream && i < items.length(); i++) {
            var item = items.getJSONObject(i);
            if (BpsTools.isCall(item)) emitCall(item, i);
            else if (!finished.contains(i)) {
                if (!started.contains(i)) send(object("type", "response.output_item.added", "output_index", i, "item", item));
                send(object("type", "response.output_item.done", "output_index", i, "item", item));
            }
        }
        response.put("output", items);
        if (response.isNull("reasoning")) response.put("reasoning", object("effort", request.effort));
    }

    private void emitCall(JSONObject item, int index) throws JSONException, IOException {
        boolean custom = str(item, "type").equals("custom_tool_call");
        String field = custom ? "input" : "arguments";
        String prefix = custom ? "response.custom_tool_call_input." : "response.function_call_arguments.";
        var added = new JSONObject(item.toString()).put(field, "").put("status", "in_progress");
        send(object("type", "response.output_item.added", "output_index", index, "item", added));
        send(object("type", prefix + "delta", "output_index", index, "item_id", item.get("id"), "delta", item.get(field)));
        send(object("type", prefix + "done", "output_index", index, "item_id", item.get("id"), field, item.get(field)));
        send(object("type", "response.output_item.done", "output_index", index, "item", item));
    }
}
