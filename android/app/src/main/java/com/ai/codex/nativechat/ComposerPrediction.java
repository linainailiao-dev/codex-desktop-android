package com.ai.codex.nativechat;

import com.ai.codex.nativechat.usage.TokenUsage;

import static com.ai.codex.nativechat.transport.Protocol.object;
import static com.ai.codex.nativechat.transport.Protocol.str;

import java.util.Map;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** One optional, text-only sample from a completed turn. Owned by the engine thread. */
final class ComposerPrediction {
    record State(String turn, boolean requested, String text) {
        static final State EMPTY = new State("", false, "");
        boolean offered() { return !turn.isEmpty(); }
    }

    private static final String PROMPT =
            "Predict the next short message the user would most naturally type in this conversation. "
            + "Write from the user's perspective, matching their language, tone and brevity. "
            + "Output only one plain-text message, at most 100 characters, with no quotes or commentary. "
            + "Do not respond as the assistant, take actions, call tools, or include secrets. "
            + "Do not invent authorization or confirmation for sensitive or irreversible actions. "
            + "If there is no clear next message, output only NONE.";
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)(?:\\b(?:sk-|gh[pousr]_|github_pat_)[a-z0-9_-]{12,}|bearer\\s+\\S+|"
            + "(?:api[_ -]?key|password|access[_ -]?token|refresh[_ -]?token)\\s*[:=]|-----BEGIN [^\\n]*PRIVATE KEY)");
    private final ChatSession owner;
    private State state = State.EMPTY;
    private long request;

    ComposerPrediction(ChatSession owner) { this.owner = owner; }

    State state() { return state; }

    void offer(String turn) {
        clear();
        if (!turn.isEmpty()) state = new State(turn, false, "");
    }

    void dismiss(String turn) {
        if (state.turn().equals(turn)) clear();
    }

    void clear() {
        state = State.EMPTY;
        long id = request;
        request = 0;
        if (id != 0) owner.workspace.cancelSample(owner, id);
    }

    void request(String turn) {
        ChatWorkspace workspace = owner.workspace;
        if (workspace.closing || workspace.current != owner || owner.id().isEmpty()
                || !state.offered() || !state.turn().equals(turn) || state.requested()) return;
        var current = owner.state();
        if (!current.ready() || current.access().queued() != null) return;
        var running = new State(turn, true, "");
        state = running;
        String thread = owner.id();
        String model = current.model();
        var choice = current.currentModel();
        String effort = choice != null && choice.efforts().contains("low") ? "low" : null;
        // The bundled server does not implement thread/prediction/request. Its
        // sampler captures one response before any tool call can be executed.
        request = workspace.rpc(owner, "thread/sample", object(
                "threadId", thread, "expectedTurnId", turn, "prompt", PROMPT,
                "threadSource", "composer_predictions", "turnTrigger", "composer_predictions",
                "model", model.isBlank() ? null : model, "effort", effort,
                "disableMcp", true, "stream", false, "allowInProgressTurn", false,
                "interruptOnCancel", true), (result, error) -> {
            if (state != running) return;
            request = 0;
            state = State.EMPTY;
            if (error != null || result == null || !turn.equals(str(result, "sourceTurnId"))) return;
            account(workspace.archive, result, thread, turn, model);
            if (workspace.closing || workspace.current != owner || !thread.equals(owner.id())
                    || owner.working() || !model.equals(owner.state().model())) return;
            String suggestion = text(result);
            if (!suggestion.isEmpty()) state = new State(turn, true, suggestion);
        });
    }

    private static String text(JSONObject result) {
        if (!(result.opt("text") instanceof String raw) || raw.length() > 256) return "";
        String text = raw.strip();
        if (text.length() > 1) {
            char a = text.charAt(0), b = text.charAt(text.length() - 1);
            if (a == '"' && b == '"' || a == '“' && b == '”' || a == '「' && b == '」')
                text = text.substring(1, text.length() - 1).strip();
        }
        if (text.isEmpty() || text.codePointCount(0, text.length()) > 120
                || "NONE".equalsIgnoreCase(text) || "null".equalsIgnoreCase(text)
                || text.startsWith("\u0060\u0060\u0060") || text.startsWith("<|") || text.startsWith("{")
                || text.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                        || c == 0x2028 || c == 0x2029)
                || PRIVATE.matcher(text).find()) return "";
        return text;
    }

    private static void account(TokenUsage.Archive archive, JSONObject data, String thread, String turn, String model) {
        long input = data.optLong("inputTokens", -1), output = data.optLong("outputTokens", -1);
        if (input < 0 || output < 0 || input > Integer.MAX_VALUE || output > Integer.MAX_VALUE) return;
        long total = input + output;
        long cached = Math.min(input, Math.max(0L, data.optLong("cachedInputTokens", 0)));
        var counts = new TokenUsage.Counts(total, input, cached, output, 0);
        // A prediction has no visible turn and does not advance the parent's context.
        archive.save(new TokenUsage.Result(thread, "prediction/" + turn, System.currentTimeMillis(), 0, counts,
                TokenUsage.Context.EMPTY, Map.of(model.isBlank() ? "未知模型" : model, total)));
    }
}
