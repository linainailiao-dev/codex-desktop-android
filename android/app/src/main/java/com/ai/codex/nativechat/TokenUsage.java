package com.ai.codex.nativechat;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;

/** One thread's running counters. "total" is cumulative; "last" is a context snapshot, not a turn. */
final class TokenUsage {
    record Counts(long tokens, long input, long cached, long output, long reasoning) {
        static final Counts ZERO = new Counts(0, 0, 0, 0, 0);
        static Counts read(JSONObject o, boolean log) {
            if (o == null) return null;
            long total = o.optLong(log ? "total_tokens" : "totalTokens", -1);
            if (total < 0) return null;
            return new Counts(total, Math.max(0, o.optLong(log ? "input_tokens" : "inputTokens")),
                    Math.max(0, o.optLong(log ? "cached_input_tokens" : "cachedInputTokens")),
                    Math.max(0, o.optLong(log ? "output_tokens" : "outputTokens")),
                    Math.max(0, o.optLong(log ? "reasoning_output_tokens" : "reasoningOutputTokens")));
        }

        Counts minus(Counts b) {
            return new Counts(Math.max(0, tokens-b.tokens), Math.max(0, input-b.input),
                    Math.max(0, cached-b.cached), Math.max(0, output-b.output), Math.max(0, reasoning-b.reasoning));
        }
        Counts plus(Counts b) {
            return new Counts(tokens+b.tokens, input+b.input, cached+b.cached,
                    output+b.output, reasoning+b.reasoning);
        }
    }

    record Context(Counts last, Counts total, long limit, String model, boolean configured) {
        static final Context EMPTY = new Context(null, null, 0, "");
        Context(Counts last, Counts total, long limit, String model) {
            this(last, total, limit, model, false);
        }
        Context withDefault(String selected, int size) {
            if (limit > 0 || size <= 0 || (!model.isBlank() && !model.equals(selected))) return this;
            return new Context(last, total, size, selected, true);
        }
        boolean known() { return limit > 0 && last != null; }
        double fraction() { return known() ? Math.min(1, (double) last.tokens / limit) : 0; }
        String percent() {
            if (!known()) return "—";
            if (last.tokens > 0 && fraction() < .01) return "<1%";
            return (fraction() >= 1 ? 100 : (int) (fraction() * 100)) + "%";
        }
    }

    record Result(String thread, String turn, long time, long duration, Counts spent, Context context,
                  Map<String,Long> models) { }

    interface Archive {
        default Context latest(String thread) { return Context.EMPTY; }
        default String summary(String thread, String turn) { return ""; }
        default void save(Result result) { }
    }

    static final Archive NONE = new Archive() {};
    private final Archive archive;
    private final Map<String,Long> models = new LinkedHashMap<>();
    private String thread = "", turn = "", model = "", nextModel = "";
    private long start, elapsed = -1, time;
    private boolean active, fresh, inherited;
    private Context context = Context.EMPTY;
    private Counts spent;

    TokenUsage(Archive archive) { this.archive = archive; }

    void thread(String id, boolean created) {
        thread = id;
        active = false;
        turn = "";
        fresh = created;
        inherited = false;
        context = created || id.isEmpty() ? Context.EMPTY : archive.latest(id);
    }

    void fork(String parent) {
        // Copied requests can be present even though thread/fork returned a brand new id.
        fresh = false;
        inherited = true;
        context = archive.latest(parent);
    }

    void restore() {
        if (!active && !fresh && turn.isEmpty() && !thread.isEmpty() && context.total == null) {
            Context saved = archive.latest(thread);
            if (saved.total != null) context = saved;
        }
    }

    Context context() { return context; }

    // A resume can replay the final counters of the previous task before a new turn starts.
    void snapshot(JSONObject usage, String name) {
        if (usage == null || active || !turn.isEmpty() || thread.isEmpty()) return;
        Counts total = Counts.read(usage.optJSONObject("total"), false);
        Counts last = Counts.read(usage.optJSONObject("last"), false);
        if (total == null || last == null || !inherited && context.total != null && total.tokens < context.total.tokens) return;
        long window = Math.max(0, usage.optLong("modelContextWindow"));
        if (window == 0 && total.equals(context.total)) window = context.limit;
        context = new Context(last, total, window, modelName(name));
        inherited = false;
        fresh = false;
    }

    private static String modelName(String value) {
        return value == null || value.isBlank() || value.codePoints().anyMatch(Character::isISOControl)
                ? "" : Protocol.limit(value.strip(), 256);
    }

    void begin(String id, String name, long now) {
        turn = id;
        active = true;
        start = now;
        elapsed = -1;
        model = modelName(name);
        nextModel = "";
        spent = null;
        models.clear();
    }

    // A live settings change applies to the next inference, not to the one already streaming.
    void nextModel(String name) { if (active && !name.isBlank()) nextModel = modelName(name); }
    void model(String name) { if (!name.isBlank()) model = modelName(name); }

    boolean update(String id, JSONObject usage, boolean log) {
        if (usage == null || id.isEmpty() || !id.equals(turn)) return false;
        Counts total = Counts.read(usage.optJSONObject(log ? "total_token_usage" : "total"), log);
        Counts last = Counts.read(usage.optJSONObject(log ? "last_token_usage" : "last"), log);
        if (total == null) return false;
        Counts previous = inherited ? null : context.total;
        inherited = false;
        long window = Math.max(0, usage.optLong(log ? "model_context_window" : "modelContextWindow"));
        if (window == 0 && (model.equals(context.model) || total.equals(previous))) window = context.limit;
        if (previous != null && previous.tokens == total.tokens) {
            // Quota refreshes can repeat the exact same counters.
            if (last != null) context = new Context(last, total, window, context.model);
            return false;
        }
        Counts increment;
        if (previous != null && total.tokens > previous.tokens) increment = total.minus(previous);
        else if (previous == null && fresh) increment = total;
        else increment = last; // Reattached without a baseline, or a backend counter reset.
        fresh = false;
        context = new Context(last, total, window, model);
        if (increment == null) return false;
        spent = spent == null ? increment : spent.plus(increment);
        models.merge(model.isBlank() ? "未知模型" : model, increment.tokens, Long::sum);
        if (!nextModel.isBlank()) { model = nextModel; nextModel = ""; }
        if (!active) persist();
        return true;
    }

    String complete(JSONObject data, long now) {
        long ms = duration(data);
        return finish(ms < 0 && now > start ? now - start : ms,
                data.optLong("completedAt", 0) > 0 ? data.optLong("completedAt") * 1000L : System.currentTimeMillis());
    }

    String finish(long ms, long timestamp) {
        elapsed = ms;
        time = timestamp;
        active = false;
        persist();
        return summary();
    }

    private void persist() {
        if (!turn.isEmpty() && !thread.isEmpty() && time > 0)
            archive.save(new Result(thread, turn, time, elapsed, spent, context, Map.copyOf(models)));
    }

    String summary() { return format(spent == null ? -1 : spent.tokens, elapsed); }
    String past(JSONObject data) {
        String summary = archive.summary(thread, Protocol.str(data, "id"));
        return summary.isEmpty() ? format(-1, duration(data)) : summary;
    }

    static long duration(JSONObject data) {
        long ms = data.optLong("durationMs", -1);
        long begin = data.optLong("startedAt", -1), end = data.optLong("completedAt", -1);
        return ms >= 0 ? ms : begin > 0 && end >= begin ? (end - begin) * 1000 : -1;
    }

    static String number(long n) { return String.format(Locale.US, "%,d", n); }
    static String durationText(long ms) {
        if (ms < 0) return "耗时未知";
        if (ms < 1000) return ms + " 毫秒";
        if (ms < 60000) return String.format(Locale.US, "%.1f 秒", ms / 1000.0);
        long sec = ms / 1000;
        return (sec >= 3600 ? sec / 3600 + " 小时 " : "")
                + sec / 60 % 60 + " 分 " + sec % 60 + " 秒";
    }
    static final String SEPARATOR = "  ·  ";
    static String format(long tokens, long ms) {
        if (tokens < 0 && ms < 0) return "";
        return (tokens < 0 ? "Token 未上报" : number(tokens) + " Token")
                + SEPARATOR + (ms < 0 ? "耗时未知" : "耗时 " + durationText(ms));
    }
}
