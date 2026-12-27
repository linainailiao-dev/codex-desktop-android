package com.ai.codex.nativechat.session;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.function.LongSupplier;

/** Single-turn progress and liveness. Owns no transport, views, chat content or permissions. */
public final class TurnProgress {
    private final LongSupplier clock;
    private final LinkedHashMap<String, String> activeTools = new LinkedHashMap<>();
    private String stage = "", health = "", waiting = "", retry = "";
    private long lastActivity, probeAt, revision, noticeUntil, outputTokens = -1;
    private int retries;
    private boolean probing;

    public TurnProgress(LongSupplier clock) { this.clock = clock; }

    public void reset() {
        activeTools.clear();
        stage = health = waiting = retry = "";
        retries = 0;
        outputTokens = -1;
        noticeUntil = 0;
        probing = false;
        probeAt = Long.MAX_VALUE;
        revision++;
    }

    public boolean waiting() { return !waiting.isEmpty(); }
    public void waiting(String label) { waiting = label; }
    public boolean usingTool() { return !activeTools.isEmpty(); }
    public void health(String label) { health = label; }
    public String retry() { return retry; }

    public void tool(String id, String name, boolean done) {
        if (done) activeTools.remove(id);
        else if (!name.isEmpty() && !id.isEmpty()) activeTools.put(id, name);
    }

    /** Repeated progress still postpones recovery, even when no label needs repainting. */
    public boolean activity(String label) {
        long time = clock.getAsLong();
        boolean changed = !label.equals(stage) || !retry.isEmpty() || !health.isEmpty()
                || time - lastActivity >= 3000;
        stage = label;
        retry = health = "";
        lastActivity = time;
        probeAt = time + 20000;
        revision++;
        return changed;
    }

    public boolean output(long value) {
        if (value <= outputTokens) return false;
        boolean changed = outputTokens >= 0 && activity("收到模型输出统计");
        outputTokens = value;
        return changed;
    }

    public void applied(boolean success) { noticeUntil = success ? clock.getAsLong() + 3200 : 0; }

    public void retry(String detail, boolean confirmed, String issue) {
        String reason = detail.toLowerCase(Locale.ROOT);
        if (!confirmed && !reason.contains("reconnecting") && !reason.contains("正在重连")) return;
        boolean connection = reason.contains("connect") || reason.contains("network")
                || reason.contains("stream") || reason.contains("重连") || reason.contains("网络");
        activity("等待模型响应");
        String cause = confirmed ? issue : "";
        if (!cause.isEmpty()) connection = cause.contains("连接") || cause.contains("断开");
        retry = (cause.isEmpty() ? "" : cause + " · ")
                + (connection ? "正在重连" : "正在重试") + " · 第 " + (++retries) + " 次";
    }

    public long nextDeadline(boolean showTimer) {
        long due = probing ? Long.MAX_VALUE : probeAt;
        if (!showTimer) return due;
        long time = clock.getAsLong();
        if (time < noticeUntil) return Math.min(due, noticeUntil);
        if (waiting()) return due;
        long seconds = Math.max(3L, (time - lastActivity) / 1000L + 1L);
        return Math.min(due, lastActivity + seconds * 1000L);
    }

    public boolean probeDue() { return !probing && clock.getAsLong() >= probeAt; }
    public void probeSoon(long delay) { probeAt = Math.min(probeAt, clock.getAsLong() + delay); }
    public long startProbe() {
        probing = true;
        return revision;
    }

    /** Ignore a reply to an older quiet period if fresh activity arrived in the meantime. */
    public boolean finishProbe(long ticket) {
        probing = false;
        if (ticket != revision) return false;
        probeAt = clock.getAsLong() + 30000;
        return true;
    }

    public String label() {
        long time = clock.getAsLong();
        if (time < noticeUntil) return "设置已更新，后续模型请求生效";
        long silence = (time - lastActivity) / 1000;
        if (waiting()) return waiting;
        if (probing && silence >= 35) return "核对任务状态 · " + silence + " 秒无进度";
        if (!health.isEmpty()) return health + " · " + silence + " 秒无进度";
        String label = usingTool() ? "正在使用 " + activeTools.values().iterator().next() : stage;
        if (activeTools.size() > 1) label += " 等 " + activeTools.size() + " 项";
        if (silence >= 20 && !usingTool()) label = "等待新输出";
        return silence < 3 ? label : label + " · " + silence + " 秒无更新";
    }
}
