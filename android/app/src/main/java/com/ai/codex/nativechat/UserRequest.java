package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.transport.Protocol.*;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** A user decision belongs to one exact RPC, never to a session or a future command. */
final class UserRequest {
    enum Type { COMMAND, FILES, PERMISSIONS, QUESTIONS, MCP }
    record Choice(String label, String detail) { }
    record Question(String id, String text, boolean secret, List<Choice> choices) { }

    final Object id;
    final Type type;
    final String title, details;
    final boolean actionable;
    final List<Question> questions;
    private final JSONObject payload;
    private static final int DISPLAY_LIMIT = 48 * 1024;

    private UserRequest(Object id, Type type, String title, String details, boolean actionable,
                        List<Question> questions, JSONObject payload) {
        this.id = id;
        this.type = type;
        this.title = title;
        this.details = limit(details, DISPLAY_LIMIT);
        this.actionable = actionable && details.length() <= DISPLAY_LIMIT;
        this.questions = List.copyOf(questions);
        this.payload = payload;
    }

    // Invalidate any dialog still showing an older version of this change.
    UserRequest updatedPatch(String itemId, String patch) {
        if (type != Type.FILES || !itemId.equals(str(payload, "itemId"))) return this;
        return parse(id, "item/fileChange/requestApproval", payload, patch);
    }

    static UserRequest parse(Object id, String method, JSONObject params, String patch) {
        String reason = str(params, "reason");
        String cwd = str(params, "cwd");
        String context = (reason.isEmpty() ? "" : reason + "\n\n") + (cwd.isEmpty() ? "" : "目录  " + cwd + "\n\n");
        List<Question> questions = new ArrayList<>();
        switch (method) {
            case "item/commandExecution/requestApproval" -> {
                String command = str(params, "command");
                JSONObject network = params.optJSONObject("networkApprovalContext");
                if (network != null) context += "网络请求  " + network + "\n\n";
                String title = switch (str(params, "kind")) {
                    case "writeStdin" -> "允许向终端写入内容？";
                    case "", "command", "humanCommand" -> "允许本次操作？";
                    default -> "";
                };
                return new UserRequest(id, Type.COMMAND, title.isEmpty() ? "暂不支持此操作" : title,
                        context + command, !title.isEmpty() && (!command.isBlank() || network != null), questions, null);
            }
            case "item/fileChange/requestApproval" -> {
                String root = str(params, "grantRoot");
                return new UserRequest(id, Type.FILES, "允许修改这些文件？",
                        context + (root.isEmpty() ? "" : "范围  " + root + "\n\n") + patch,
                        !patch.isBlank(), questions, params);
            }
            case "item/permissions/requestApproval" -> {
                JSONObject grant = params.optJSONObject("permissions");
                return new UserRequest(id, Type.PERMISSIONS, "允许本轮使用额外权限？",
                        context + (grant == null ? "" : grant.toString()), grant != null && grant.length() > 0,
                        questions, grant);
            }
            case "item/tool/requestUserInput" -> {
                JSONArray prompts = array(params, "questions");
                boolean valid = prompts.length() > 0 && prompts.length() <= 12;
                for (int i = 0; valid && i < prompts.length(); i++) {
                    JSONObject q = prompts.optJSONObject(i);
                    if (q == null || str(q, "id").isEmpty()) { valid = false; break; }
                    List<Choice> options = new ArrayList<>();
                    JSONArray choices = array(q, "options");
                    for (int j = 0; j < choices.length() && j < 24; j++) {
                        JSONObject choice = choices.optJSONObject(j);
                        options.add(new Choice(str(choice, "label"), str(choice, "description")));
                    }
                    questions.add(new Question(str(q, "id"), str(q, "question"), q.optBoolean("isSecret"),
                            List.copyOf(options)));
                }
                return new UserRequest(id, Type.QUESTIONS, "Codex 需要你的回答", "", valid, questions, null);
            }
            case "mcpServer/elicitation/request" -> {
                JSONObject schema = params.optJSONObject("requestedSchema");
                boolean confirmOnly = "form".equals(str(params, "mode")) && schema != null
                        && schema.optJSONObject("properties") != null && schema.optJSONObject("properties").length() == 0;
                return new UserRequest(id, Type.MCP, "工具请求 · " + str(params, "serverName"),
                        str(params, "message"), confirmOnly, questions, null);
            }
            default -> { return null; }
        }
    }

    JSONObject result(boolean allow, List<String> values) {
        boolean approved = allow && actionable;
        return switch (type) {
            case COMMAND, FILES -> object("decision", approved ? "accept" : "decline");
            case PERMISSIONS -> object("permissions", approved ? payload : object(), "scope", "turn");
            case MCP -> object("action", approved ? "accept" : "decline", "content", approved ? object() : null);
            case QUESTIONS -> {
                JSONObject answers = object();
                if (approved && values.size() == questions.size()) {
                    for (int i = 0; i < values.size(); i++) {
                        String text = values.get(i);
                        if (text.isBlank()) continue;
                        try {
                            answers.put(questions.get(i).id(), object("answers", new JSONArray().put(text)));
                        } catch (org.json.JSONException invalid) { throw new IllegalArgumentException(invalid); }
                    }
                }
                yield object("answers", answers);
            }
        };
    }
}
