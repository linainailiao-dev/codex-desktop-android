package com.ai.codex.nativechat.usage;

import com.ai.codex.nativechat.transport.Protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.json.JSONArray;
import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;

/** One thread's running counters. "total" is cumulative; "last" is a context snapshot, not a turn. */
public final class TokenUsage {
    public record Counts(long tokens, long input, long cached, long output, long reasoning, boolean cacheReported) {
        public static final Counts ZERO = new Counts(0, 0, 0, 0, 0);
        public Counts(long tokens, long input, long cached, long output, long reasoning) {
            this(tokens, input, Math.max(0, cached), output, reasoning, cached >= 0 && cached <= input);
        }

        // Cached input is already included in input. Use the same counter pair
        // for both the last request and the cumulative (token-weighted) value.
        public double cacheRatio() {
            return cacheReported && input > 0 && cached >= 0 && cached <= input ? (double) cached / input : -1;
        }

        public String cachePercent() {
            double ratio = cacheRatio();
            if (ratio < 0) return "—";
            if (cached == 0) return "0%";
            if (cached == input) return "100%";
            if (ratio < .001) return "<0.1%";
            if (ratio > .999) return ">99.9%";
            return String.format(Locale.US, "%.1f%%", ratio * 100);
        }

        static Counts read(JSONObject o, boolean log) {
            if (o == null) return null;
            long total = o.optLong(log ? "total_tokens" : "totalTokens", -1);
            if (total < 0) return null;
            return new Counts(total, Math.max(0, o.optLong(log ? "input_tokens" : "inputTokens")),
                    o.optLong(log ? "cached_input_tokens" : "cachedInputTokens", -1),
                    Math.max(0, o.optLong(log ? "output_tokens" : "outputTokens")),
                    Math.max(0, o.optLong(log ? "reasoning_output_tokens" : "reasoningOutputTokens")));
        }

        Counts minus(Counts b) {
            return new Counts(Math.max(0, tokens-b.tokens), Math.max(0, input-b.input),
                    Math.max(0, cached-b.cached), Math.max(0, output-b.output), Math.max(0, reasoning-b.reasoning),
                    cacheReported && b.cacheReported);
        }
        public Counts plus(Counts b) {
            return new Counts(tokens+b.tokens, input+b.input, cached+b.cached,
                    output+b.output, reasoning+b.reasoning, cacheReported && b.cacheReported);
        }
    }

    public record Context(Counts last, Counts total, long limit, String model, boolean configured) {
        public static final Context EMPTY = new Context(null, null, 0, "");
        Context(Counts last, Counts total, long limit, String model) {
            this(last, total, limit, model, false);
        }
        public Context withDefault(String selected, int size) {
            if (limit > 0 || size <= 0 || (!model.isBlank() && !model.equals(selected))) return this;
            return new Context(last, total, size, selected, true);
        }
        public boolean known() { return limit > 0 && last != null; }
        public double fraction() { return known() ? Math.min(1, (double) last.tokens / limit) : 0; }
        public String percent() {
            if (!known()) return "—";
            if (last.tokens > 0 && fraction() < .01) return "<1%";
            return (fraction() >= 1 ? 100 : (int) (fraction() * 100)) + "%";
        }
    }

    public record Result(String thread, String turn, long time, long duration, Counts spent, Context context,
                  Map<String,Long> models) { }

    public interface Archive {
        default Context latest(String thread) { return Context.EMPTY; }
        default Map<String, String> summaries(String thread, List<String> turns) { return Map.of(); }
        default void save(Result result) { }
    }

    public static final Archive NONE = new Archive() {};
    private final Archive archive;
    private final Map<String,Long> models = new LinkedHashMap<>();
    private String thread = "", turn = "", model = "", nextModel = "";
    private long start, elapsed = -1, time;
    private boolean active, fresh, inherited;
    private Context context = Context.EMPTY;
    private Counts spent;

    public TokenUsage(Archive archive) { this.archive = archive; }

    public void thread(String id, boolean created) {
        thread = id;
        active = false;
        turn = "";
        fresh = created;
        inherited = false;
        context = created || id.isEmpty() ? Context.EMPTY : archive.latest(id);
    }

    public void fork(String parent) {
        // Copied requests can be present even though thread/fork returned a brand new id.
        fresh = false;
        inherited = true;
        context = archive.latest(parent);
    }

    public void restore() {
        if (!active && !fresh && turn.isEmpty() && !thread.isEmpty() && context.total == null) {
            Context saved = archive.latest(thread);
            if (saved.total != null) context = saved;
        }
    }

    public Context context() { return context; }

    // A resume can replay the final counters of the previous task before a new turn starts.
    public void snapshot(JSONObject usage, String name) {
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

    public void begin(String id, String name, long now) {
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
    public void nextModel(String name) { if (active && !name.isBlank()) nextModel = modelName(name); }
    public void model(String name) { if (!name.isBlank()) model = modelName(name); }

    public boolean update(String id, JSONObject usage, boolean log) {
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

    public String complete(JSONObject data, long now) {
        long ms = duration(data);
        record(ms < 0 && now > start ? now - start : ms,
                data.optLong("completedAt", 0) > 0 ? data.optLong("completedAt") * 1000L : System.currentTimeMillis());
        return summary();
    }

    void record(long ms, long timestamp) {
        elapsed = ms;
        time = timestamp;
        active = false;
        persist();
    }

    private void persist() {
        if (!turn.isEmpty() && !thread.isEmpty() && time > 0)
            archive.save(new Result(thread, turn, time, elapsed, spent, context, Map.copyOf(models)));
    }

    public String summary() { return format(spent == null ? -1 : spent.tokens, elapsed); }
    /** Load a page in one query. Preserve the server's elapsed time for unindexed turns. */
    public Map<String, String> past(JSONArray page) {
        var ids = new ArrayList<String>(page.length());
        for (int i = 0; i < page.length(); i++) {
            var turn = page.optJSONObject(i);
            String id = Protocol.str(turn, "id");
            if (!id.isEmpty() && !"inProgress".equals(Protocol.str(turn, "status"))) ids.add(id);
        }
        var result = new LinkedHashMap<>(archive.summaries(thread, ids));
        for (int i = 0; i < page.length(); i++) {
            var turn = page.optJSONObject(i);
            String id = Protocol.str(turn, "id");
            if (!id.isEmpty() && result.getOrDefault(id, "").isEmpty())
                result.put(id, format(-1, duration(turn)));
        }
        return result;
    }

    static long duration(JSONObject data) {
        long ms = data.optLong("durationMs", -1);
        long begin = data.optLong("startedAt", -1), end = data.optLong("completedAt", -1);
        return ms >= 0 ? ms : begin > 0 && end >= begin ? (end - begin) * 1000 : -1;
    }

    /** Decimal grouping without allocating a Formatter for every row of a history page. */
    public static String number(long n) {
        String digits = Long.toString(n);
        int sign = n < 0 ? 1 : 0;
        if (digits.length() - sign <= 3) return digits;
        int first = sign + (digits.length() - sign - 1) % 3 + 1;
        var text = new StringBuilder(digits.length() + 6).append(digits, 0, first);
        for (int i = first; i < digits.length(); i += 3) text.append(',').append(digits, i, i + 3);
        return text.toString();
    }
    public static String durationText(long ms) {
        if (ms < 0) return "耗时未知";
        if (ms < 1000) return ms + " 毫秒";
        if (ms < 60000) {
            long tenths = (ms + 50) / 100;
            return tenths / 10 + "." + tenths % 10 + " 秒";
        }
        long sec = ms / 1000;
        return (sec >= 3600 ? sec / 3600 + " 小时 " : "")
                + sec / 60 % 60 + " 分 " + sec % 60 + " 秒";
    }
    public static final String SEPARATOR = "  ·  ";
    public static String format(long tokens, long ms) {
        if (tokens < 0 && ms < 0) return "";
        return (tokens < 0 ? "Token 未上报" : number(tokens) + " Token")
                + SEPARATOR + (ms < 0 ? "耗时未知" : "耗时 " + durationText(ms));
    }
}
