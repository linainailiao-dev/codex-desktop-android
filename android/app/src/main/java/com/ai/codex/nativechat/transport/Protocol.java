package com.ai.codex.nativechat.transport;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Wire fields supported by the bundled Codex app-server (v2). */
public final class Protocol {
    private Protocol() { }

    public static JSONObject object(Object... pairs) {
        JSONObject value = new JSONObject();
        try {
            for (int i = 0; i < pairs.length; i += 2) value.put((String) pairs[i], pairs[i + 1]);
        } catch (JSONException invalid) { throw new IllegalArgumentException(invalid); }
        return value;
    }

    public static String str(JSONObject json, String key) {
        return json == null || json.isNull(key) ? "" : json.optString(key, "");
    }

    public static JSONArray array(JSONObject json, String key) {
        JSONArray value = json == null ? null : json.optJSONArray(key);
        return value == null ? new JSONArray() : value;
    }

    public static String limit(String s, int max) {
        if (s.length() <= max) return s;
        if (max > 0 && Character.isHighSurrogate(s.charAt(max - 1))) max--;
        return s.substring(0, max) + "…";
    }

    public static JSONObject initialize() {
        return object("clientInfo", object("name", "codex_android_native", "title", "原生 Codex", "version", "1"),
                "capabilities", object("experimentalApi", true, "requiredHumanApproval", true,
                        // File previews and approvals use item/fileChange/patchUpdated. Avoid repeatedly
                        // transferring the entire turn's cumulative diff for a large project.
                        "optOutNotificationMethods", new JSONArray().put("turn/diff/updated")));
    }

    // Use turn context instead of overwriting existing thread or user developer instructions.
    public static JSONObject turn(String thread, String prompt, String prefix, String model, String effort, String speed) {
        String environment = "Project commands run inside this app's embedded Android Termux as the ordinary "
                + "application UID. PREFIX=" + prefix + ", shell=" + prefix + "/bin/bash. "
                + "Use physical project paths. Check PREFIX, command -v and tool versions before choosing "
                + "a toolchain. Use Android/Bionic-compatible Termux packages (pkg or apt-get). "
                + "HOME and CODEX_HOME may live under files/debian. No Debian, PRoot or Electron is running "
                + "for this native interface. Do not run in Debian unless explicitly requested. "
                + "Include these facts in delegated tasks. Root requires the separately authorized Android bridge. "
                + "On this phone the user sees collapsed tool activity. For lengthy tasks, give short progress "
                + "updates in the user's language before a long operation, after meaningful milestones and when "
                + "a failure changes your approach. Explain what was accomplished or is blocked in plain words. "
                + "Avoid long sequences of commands without an update. Respect requests for silence or only a final result. "
                + "For a local file deliverable, place a Markdown link [filename](<absolute physical file path>) "
                + "on its own line. Native chat renders it as a tappable attachment. Keep private credentials out of links.";
        return object("threadId", thread, "input", new JSONArray().put(object("type", "text", "text", prompt)),
                "model", model.isEmpty() ? null : model, "effort", effort.isEmpty() ? null : effort,
                "serviceTierForTurn", speed.isEmpty() ? null : speed,
                "additionalContext", object("codex_android_termux_environment",
                        object("kind", "application", "value", environment)));
    }

    public static String effortLabel(String value) {
        return switch (value) {
            case "none" -> "关闭";
            case "minimal" -> "最低";
            case "low" -> "低";
            case "medium" -> "中";
            case "high" -> "高";
            case "xhigh" -> "极高";
            case "max" -> "最高";
            case "ultra" -> "Ultra";
            case "persistent" -> "持续";
            default -> value;
        };
    }

    public static String description(JSONObject error) {
        String message = str(error, "message");
        if (message.isEmpty()) return "后端未提供详细原因";
        return limit(message, 800).replaceAll("(?i)(?:sk-|bearer +)[a-z0-9_.*/+=-]{4,}", "[已隐藏密钥]");
    }
}
