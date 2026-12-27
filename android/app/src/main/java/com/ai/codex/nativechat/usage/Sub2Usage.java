package com.ai.codex.nativechat.usage;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** Display-only snapshot of a single Sub2API key. Do not persist it or add these counts to local turns. */
public record Sub2Usage(String channel, String plan, String label, String amount, List<Limit> limits, long expiresAt,
                 Stats today, Stats total, String warning, String error) {
    public record Limit(String label, double remaining, double limit, long resetsAt) { }
    public record Stats(Long requests, Long tokens, Double cost) { }

    public static Sub2Usage empty(String channel) { return failure(channel, ""); }
    public static Sub2Usage failure(String channel, String message) {
        return new Sub2Usage(channel, "", "", "", List.of(), 0, null, null, "", message);
    }

    public String summary() {
        if (!error.isEmpty()) return "额度读取失败，点按重试";
        if (!warning.isEmpty()) return warning;
        if (!amount.isEmpty()) return label + " " + amount;
        if (!limits.isEmpty()) {
            var first = limits.get(0);
            return first.label() + "剩余 " + money(first.remaining());
        }
        return "未提供剩余额度";
    }

    // Sub2API reports wallet balances, key quotas, window limits and actual_cost in USD.
    public static String money(double value) {
        if (value != 0 && Math.abs(value) < 0.000001) return value < 0 ? "−<$0.000001" : "<$0.000001";
        var number = BigDecimal.valueOf(Math.abs(value)).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros();
        return (value < 0 ? "−$" : "$") + number.setScale(Math.max(2, number.scale())).toPlainString();
    }

    private static Double number(JSONObject data, String key) {
        if (data == null || !(data.opt(key) instanceof Number n)) return null;
        double value = n.doubleValue();
        return Double.isFinite(value) && Math.abs(value) <= 1e16 ? value : null;
    }

    private static Long count(JSONObject data, String key) {
        if (!(data.opt(key) instanceof Number value) || value.longValue() < 0
                || value.doubleValue() != value.longValue()) return null;
        return value.longValue();
    }

    private static long time(JSONObject data, String key) {
        if (data == null || !(data.opt(key) instanceof String value) || value.length() > 48) return 0;
        try { return Instant.parse(value).toEpochMilli(); }
        catch (DateTimeParseException | ArithmeticException malformed) { return 0; }
    }

    private static Stats stats(JSONObject usage, String key) {
        JSONObject data = usage == null ? null : usage.optJSONObject(key);
        if (data == null) return null;
        Long requests = count(data, "requests"), tokens = count(data, "total_tokens");
        Double cost = number(data, "actual_cost");
        return requests == null && tokens == null && cost == null ? null : new Stats(requests, tokens, cost);
    }

    private static void addLimit(List<Limit> result, String label, Double limit, Double used,
                                 Double remaining, long reset) {
        if (limit == null || limit <= 0) return;
        if (remaining == null) {
            if (used == null || used < 0) return;
            remaining = limit - used;
        }
        result.add(new Limit(label, Math.min(limit, Math.max(0, remaining)), limit, reset));
    }

    private static void period(List<Limit> result, JSONObject subscription, String key, String label) {
        addLimit(result, label, number(subscription, key + "_limit_usd"),
                number(subscription, key + "_usage_usd"), null, time(subscription, key + "_reset_at"));
    }

    private static String planName(JSONObject data, String key) {
        if (!(data.opt("planName") instanceof String name) || name.isBlank() || name.length() > 60
                || name.contains(key) || name.codePoints().anyMatch(c -> Character.isISOControl(c)
                || Character.getType(c) == Character.FORMAT)) return "";
        return name.strip();
    }

    public static Sub2Usage parse(String channel, String body, String key) {
        try {
            var data = new JSONObject(body);
            if (!data.has("mode") && data.optJSONObject("data") != null) data = data.getJSONObject("data");
            String mode = data.optString("mode", "");
            JSONObject quota = data.optJSONObject("quota"), subscription = data.optJSONObject("subscription");
            Double balance = number(data, "balance"), remaining = number(data, "remaining");
            var limits = new ArrayList<Limit>();
            long expires = time(data, "expires_at");
            String plan = "", label = "", amount = "";
            if (quota != null || mode.equals("quota_limited") || data.optJSONArray("rate_limits") != null) {
                label = "密钥剩余";
                Double left = number(quota, "remaining");
                if (left != null) remaining = left;
                addLimit(limits, "密钥总额度", number(quota, "limit"), number(quota, "used"), remaining, 0);
                var windows = data.optJSONArray("rate_limits");
                for (int i = 0; windows != null && i < Math.min(16, windows.length()); i++) {
                    JSONObject window = windows.optJSONObject(i);
                    if (window == null) continue;
                    String name = switch (window.optString("window", "")) {
                        case "5h" -> "5 小时";
                        case "1d" -> "每日";
                        case "7d" -> "7 天";
                        default -> "";
                    };
                    if (!name.isEmpty()) addLimit(limits, name, number(window, "limit"), number(window, "used"),
                            number(window, "remaining"), time(window, "reset_at"));
                }
            } else if (balance != null) {
                label = "钱包余额";
                remaining = balance;
            } else if (subscription != null || mode.equals("unrestricted")) {
                plan = planName(data, key);
                label = "订阅剩余";
                if (subscription != null) {
                    expires = time(subscription, "expires_at");
                    period(limits, subscription, "daily", "每日");
                    period(limits, subscription, "weekly", "每周");
                    period(limits, subscription, "monthly", "每月");
                    if (remaining != null && remaining == -1 && limits.isEmpty()) amount = "不限";
                }
            } else if (remaining != null) label = "剩余额度";
            if (amount.isEmpty() && remaining != null) amount = money(remaining);
            String warning = switch (data.optString("status", "")) {
                case "quota_exhausted" -> "密钥额度已用尽";
                case "expired" -> "密钥已过期";
                case "disabled", "inactive", "revoked" -> "密钥已停用";
                default -> Boolean.FALSE.equals(data.opt("isValid")) ? "密钥不可用" : "";
            };
            var usage = data.optJSONObject("usage");
            Stats today = stats(usage, "today"), total = stats(usage, "total");
            if (label.isEmpty() && warning.isEmpty() && today == null && total == null)
                return failure(channel, "未识别 Sub2API 用量信息，请检查站点地址");
            return new Sub2Usage(channel, plan, label, amount, List.copyOf(limits), expires,
                    today, total, warning, "");
        } catch (Exception | StackOverflowError malformed) {
            return failure(channel, "站点返回的用量格式有误");
        }
    }
}
