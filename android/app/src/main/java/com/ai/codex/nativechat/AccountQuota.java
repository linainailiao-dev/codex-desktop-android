package com.ai.codex.nativechat;

import com.ai.codex.nativechat.usage.Sub2Usage;

import static com.ai.codex.nativechat.transport.Protocol.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.json.JSONObject;

/** Read-only Codex account limits. Do not derive a balance from tokens, the plan name, or elapsed time. */
final class AccountQuota {
    record Window(String label, int remaining, long resetsAt) { }
    record Bucket(String id, String name, List<Window> windows, String credits, boolean restricted) { }
    interface GatewayReader { void read(Consumer<Sub2Usage> reply); }
    record State(List<Bucket> buckets, boolean reading, boolean failed, boolean blocked, long asOf,
                 Sub2Usage gateway) {
        State(List<Bucket> buckets, boolean reading, boolean failed, boolean blocked, long asOf) {
            this(buckets, reading, failed, blocked, asOf, null);
        }
        String channel() { return gateway == null ? "" : gateway.channel(); }
        static State empty() { return new State(List.of(), false, false, false, 0); }
    }
    private final ChatSession.Rpc rpc;
    private final LongSupplier now;
    private final Map<String, Bucket> values = new LinkedHashMap<>();
    private final Map<String, Bucket> updates = new LinkedHashMap<>();
    private State state = State.empty();
    private GatewayReader gatewayReader;
    private long lastRead = -1;
    private int generation;

    AccountQuota(ChatSession.Rpc rpc, LongSupplier now) { this.rpc = rpc; this.now = now; }
    State state() { return state; }

    // Each launch creates a new workspace. CLI login notifications must not replace a gateway snapshot.
    void gateway(String channel, GatewayReader reader) {
        gatewayReader = reader;
        state = new State(List.of(), false, false, false, 0, Sub2Usage.empty(channel));
    }

    void clear() {
        if (gatewayReader != null) return;
        generation++;
        values.clear();
        updates.clear();
        lastRead = -1;
        state = State.empty();
    }

    private static String duration(long minutes, String fallback) {
        if (minutes <= 0) return fallback;
        if (minutes == 10080) return "每周";
        if (minutes % 1440 == 0) return minutes / 1440 + " 天";
        if (minutes % 60 == 0) return minutes / 60 + " 小时";
        return minutes + " 分钟";
    }

    private static void window(List<Window> result, JSONObject data, String fallback) {
        if (data == null || !(data.opt("usedPercent") instanceof Number n) || n.intValue() < 0) return;
        String label = duration(data.optLong("windowDurationMins", 0), fallback);
        result.add(new Window(label, Math.max(0, 100 - n.intValue()), data.optLong("resetsAt", 0)));
    }

    private static Bucket parse(JSONObject data, String key) {
        if (data == null) return null;
        String id = str(data, "limitId");
        if (id.isBlank()) id = key.isBlank() ? "codex" : key;
        String name = str(data, "limitName");
        if (name.isBlank()) name = id.equals("codex") ? "Codex" : id;
        var windows = new ArrayList<Window>();
        window(windows, data.optJSONObject("primary"), "主额度");
        window(windows, data.optJSONObject("secondary"), "次额度");
        var cap = data.optJSONObject("individualLimit");
        if (cap != null && !str(cap, "limit").equalsIgnoreCase("unlimited")
                && cap.opt("remainingPercent") instanceof Number left && left.intValue() >= 0) {
            windows.add(new Window("个人限额", Math.min(100, left.intValue()), cap.optLong("resetsAt", 0)));
        }
        var credits = data.optJSONObject("credits");
        String balance = "";
        if (credits != null) {
            if (credits.optBoolean("unlimited")) balance = "不限";
            else if (!str(credits, "balance").isBlank()) balance = limit(str(credits, "balance"), 40);
        }
        boolean restricted = data.optBoolean("spendControlReached", false);
        if (windows.isEmpty() && balance.isEmpty() && !restricted) return null;
        return new Bucket(id, limit(name, 60), List.copyOf(windows), balance, restricted);
    }

    private void publish(boolean failed, boolean blocked, long asOf) {
        var list = new ArrayList<Bucket>();
        if (values.containsKey("codex")) list.add(values.get("codex"));
        for (var entry : values.entrySet()) if (!entry.getKey().equals("codex")) list.add(entry.getValue());
        state = new State(List.copyOf(list), false, failed, blocked, asOf);
    }

    void read(boolean force) {
        if (state.reading() || (!force && lastRead >= 0 && now.getAsLong() - lastRead < 60000)) return;
        int request = ++generation;
        if (gatewayReader != null) {
            state = new State(List.of(), true, state.failed(), state.blocked(), state.asOf(), state.gateway());
            gatewayReader.read(result -> {
                if (request != generation || !state.channel().equals(result.channel())) return;
                lastRead = now.getAsLong();
                boolean failed = !result.error().isEmpty();
                state = new State(List.of(), false, failed, !result.warning().isEmpty(),
                        failed ? 0 : System.currentTimeMillis(), result);
            });
            return;
        }
        updates.clear();
        state = new State(state.buckets(), true, state.failed(), state.blocked(), state.asOf());
        rpc.call("account/rateLimits/read", object("excludeResetCreditDetails", true), (result, error) -> {
            if (request != generation) return;
            lastRead = now.getAsLong();
            if (error == null) {
                values.clear();
                Bucket main = parse(result.optJSONObject("rateLimits"), "codex");
                if (main != null) values.put(main.id(), main);
                JSONObject groups = result.optJSONObject("rateLimitsByLimitId");
                if (groups != null) for (var it = groups.keys(); it.hasNext();) {
                    String key = it.next();
                    Bucket entry = parse(groups.optJSONObject(key), key);
                    if (entry != null) values.put(entry.id(), entry);
                }
            }
            values.putAll(updates);
            boolean changed = !updates.isEmpty();
            updates.clear();
            boolean blocked = error == null ? Boolean.FALSE.equals(result.opt("ordinaryUsageAllowed")) : state.blocked();
            publish(error != null && !changed, blocked, error == null || changed ? System.currentTimeMillis() : state.asOf());
        });
    }

    void update(JSONObject params) {
        if (gatewayReader != null) return;
        Bucket entry = parse(params == null ? null : params.optJSONObject("rateLimits"), "codex");
        if (entry == null) return;
        if (state.reading()) updates.put(entry.id(), entry);
        if (entry.equals(values.put(entry.id(), entry)) && !state.failed()) return;
        boolean pending = state.reading();
        publish(false, state.blocked(), System.currentTimeMillis());
        if (pending) state = new State(state.buckets(), true, false, state.blocked(), state.asOf());
    }
}
