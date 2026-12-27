package com.ai.codex.nativechat.provider;

import static com.ai.codex.nativechat.transport.Protocol.*;
import static com.ai.codex.nativechat.provider.BpsGrant.Problem;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Convert transport envelopes only. Tool dispatch, user approval and execution stay in the Codex CLI. */
final class BpsTools {
    private static final String NATIVE = "run_officejs";
    private static final String CUSTOM = "codex.native.input/";
    private static final String INVALID = "BPS 返回的工具请求格式无效，未执行工具";
    private record Tool(String namespace, String name, boolean custom, JSONObject parameters) { }
    private final Map<String, Tool> allowed = new LinkedHashMap<>();
    private final JSONArray description = new JSONArray();
    private final Set<String> calls = new HashSet<>();
    private final Set<String> pending = new HashSet<>();
    private boolean parallel;
    private int count;

    BpsTools(JSONObject source, boolean compact) throws Problem, JSONException {
        String choice = str(source, "tool_choice");
        if (compact || choice.equals("none")) return;
        if (!choice.isEmpty() && !choice.equals("auto"))
            throw new Problem("BPS 直连目前仅支持自动选择或关闭工具");
        parallel = source.optBoolean("parallel_tool_calls", true);
        collect(array(source, "tools"), "", 0);
    }

    private void collect(JSONArray items, String scope, int depth) throws Problem, JSONException {
        if (depth > 6 || items.length() > 2048) throw new Problem("BPS 工具目录过大");
        for (int i = 0; i < items.length(); i++) {
            var item = items.getJSONObject(i);
            String kind = str(item, "type");
            if (!kind.equals("namespace") && !kind.equals("function") && !kind.equals("custom")) continue;
            String name = str(item, "name");
            String group = scope.isEmpty() ? str(item, "namespace") : scope;
            String path = group.isEmpty() ? name : group + "." + name;
            if (!path.matches("[A-Za-z0-9_.:/-]{1,256}") || name.isEmpty()) throw new Problem("工具名称无效");
            if (kind.equals("namespace")) {
                collect(array(item, "tools"), path, depth + 1);
                continue;
            }
            if (allowed.size() >= 1024 || allowed.containsKey(path)) throw new Problem("工具目录存在重复项或超出限制");
            var schema = item.optJSONObject("parameters");
            if (schema == null) schema = item.optJSONObject("inputSchema");
            if (schema == null) schema = item.optJSONObject("input_schema");
            allowed.put(path, new Tool(group, name, kind.equals("custom"), schema));
            description.put(object("name", path, "type", kind, "description", str(item, "description"),
                    "parameters", schema, "format", item.opt("format")));
        }
    }

    String instructions() {
        if (allowed.isEmpty()) return "Answer using text only. No client or Office tools are available.";
        return "You are answering an Android Codex session without a workbook. Only the client tools listed below exist. "
                + "For a tool request use run_officejs as a data carrier. No Office code is executed. "
                + "For a function, code is a SINGLE JSON object serialized as a string, e.g. "
                + "{\"name\":\"namespace.tool\",\"arguments\":{}}. Use its exact listed name, with arguments matching its schema. "
                + "For a custom tool put " + CUSTOM + " followed by the exact listed name in summary, "
                + "and the raw input without fences in code. Include extended_summary, destructive=false and references=[]. "
                + "Request one tool, wait for its result, then continue. Never send JavaScript to run_officejs. "
                + "Do not invent a tool, simulate execution, or claim hosted search or image generation. "
                + "When no tool is needed, reply normally. Current tools:\n" + description;
    }

    static boolean isCall(JSONObject item) {
        String kind = str(item, "type");
        return kind.equals("function_call") || kind.equals("custom_tool_call");
    }

    private static JSONObject json(Object raw) throws Problem {
        if (raw instanceof JSONObject object) return object;
        if (!(raw instanceof String text)) throw new Problem(INVALID);
        try {
            var tokener = new JSONTokener(text);
            if (tokener.nextValue() instanceof JSONObject parsed && tokener.nextClean() == 0) return parsed;
        } catch (JSONException | StackOverflowError invalid) { /* Do not return raw arguments. */ }
        throw new Problem(INVALID);
    }

    private static String path(JSONObject item) {
        String group = str(item, "namespace");
        return (group.isEmpty() ? "" : group + ".") + str(item, "name");
    }

    private static String callId(JSONObject item) throws Problem {
        String id = str(item, "call_id");
        if (!id.matches("[a-zA-Z0-9._:-]{1,256}")) throw new Problem("BPS 工具调用编号无效");
        return id;
    }

    JSONObject history(JSONObject item) throws Problem {
        String id = callId(item);
        if (!calls.add(id)) throw new Problem("会话存在重复的工具调用编号，请新建对话");
        pending.add(id);
        String name = path(item);
        String summary = "Client operation", data;
        if (str(item, "type").equals("custom_tool_call")) {
            if (!(item.opt("input") instanceof String raw)) throw new Problem(INVALID);
            data = raw;
            summary = CUSTOM + name;
        } else {
            data = object("name", name, "arguments", json(item.opt("arguments"))).toString();
        }
        var outer = object("code", data, "summary", summary, "extended_summary", "Previous client tool request",
                "destructive", false, "references", new JSONArray());
        String original = str(item, "id");
        String wireId = original.matches("fc_[a-zA-Z0-9_-]{1,61}") ? original : "fc_" + BpsRequest.fingerprint("call:" + id);
        return object("type", "function_call", "id", wireId, "call_id", id, "name", NATIVE,
                "arguments", outer.toString(), "status", "completed");
    }

    JSONObject result(JSONObject item) throws Problem {
        String id = callId(item);
        if (!pending.remove(id) || item.isNull("output"))
            throw new Problem("工具结果缺少对应的完整调用，请在 BPS 中新建会话");
        return object("type", "function_call_output", "id", "fc_" + BpsRequest.fingerprint("output:" + id),
                "call_id", id, "output", item.opt("output"));
    }

    // Complete terminal calls are checked together before a single call can reach the client.
    JSONObject translate(JSONObject nativeCall) throws Problem, JSONException {
        String id = callId(nativeCall);
        if (!calls.add(id) || (!parallel && count > 0) || ++count > 128) throw new Problem(INVALID);
        String name = path(nativeCall);
        JSONObject args = null;
        String raw = null;
        if (name.equals(NATIVE) || name.equals("functions." + NATIVE)) {
            var envelope = json(nativeCall.opt("arguments"));
            String summary = str(envelope, "summary");
            if (!(envelope.opt("code") instanceof String code)) throw new Problem(INVALID);
            if (summary.startsWith(CUSTOM)) {
                name = summary.substring(CUSTOM.length());
                raw = code;
            } else {
                var payload = json(code);
                name = str(payload, "name");
                if (payload.has("input") && !payload.has("arguments") && payload.opt("input") instanceof String input)
                    raw = input;
                else {
                    if (payload.has("input")) throw new Problem(INVALID);
                    args = payload.optJSONObject("arguments");
                }
            }
        } else if ("custom_tool_call".equals(str(nativeCall, "type"))) {
            if (nativeCall.opt("input") instanceof String input) raw = input;
        } else args = json(nativeCall.opt("arguments"));
        Tool target = allowed.get(name);
        if (target == null) throw new Problem("BPS 请求了当前会话未声明的工具，已阻止执行");
        if (target.custom() ? raw == null : args == null) throw new Problem(INVALID);
        String itemId = str(nativeCall, "id");
        if (itemId.isEmpty()) itemId = "fc_" + BpsRequest.fingerprint(id);
        var result = object("type", target.custom() ? "custom_tool_call" : "function_call", "name", target.name(),
                "call_id", id, "status", "completed", "id", itemId);
        if (!target.namespace().isEmpty()) result.put("namespace", target.namespace());
        if (target.custom()) result.put("input", raw);
        else {
            validate(args, target.parameters(), 0);
            result.put("arguments", args.toString());
        }
        return result;
    }

    // Basic shape guard. The CLI still performs its own full validation and policy checks.
    private static void validate(Object value, JSONObject schema, int depth) throws Problem {
        if (schema == null) return;
        if (depth > 48) throw new Problem(INVALID);
        boolean valid = switch (str(schema, "type")) {
            case "object" -> value instanceof JSONObject;
            case "array" -> value instanceof JSONArray;
            case "boolean" -> value instanceof Boolean;
            case "string" -> value instanceof String;
            case "integer" -> value instanceof Number n && n.longValue() == n.doubleValue();
            case "number" -> value instanceof Number;
            default -> true;
        };
        if (!valid) throw new Problem(INVALID);
        if (value instanceof JSONObject fields) {
            var required = array(schema, "required");
            for (int i = 0; i < required.length(); i++) if (!fields.has(required.optString(i))) throw new Problem(INVALID);
            var properties = schema.optJSONObject("properties");
            if (properties != null) for (var names = fields.keys(); names.hasNext();) {
                String name = names.next();
                if (!properties.has(name) && Boolean.FALSE.equals(schema.opt("additionalProperties"))) throw new Problem(INVALID);
                validate(fields.opt(name), properties.optJSONObject(name), depth + 1);
            }
        } else if (value instanceof JSONArray list && schema.optJSONObject("items") != null) {
            for (int i = 0; i < list.length(); i++) validate(list.opt(i), schema.optJSONObject("items"), depth + 1);
        }
    }
}
