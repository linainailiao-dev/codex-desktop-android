package com.ai.codex.nativechat;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import java.util.ArrayList;
import java.util.Date;

/** Displays the most recent account snapshot only. No credit redemption or billing actions. */
final class QuotaDialog {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private AlertDialog dialog;
    private LinearLayout content;
    private CodexAccount.State current;

    QuotaDialog(NativeChatActivity host, ChatStyle ui) {
        this.host = host;
        this.ui = ui;
    }

    static String summary(CodexAccount.State account) {
        var quota = account.quota();
        if (!account.loaded()) return account.reading() ? "正在读取…" : "账号状态不可用";
        if (!account.signedIn()) return account.required() ? "请先登录" : "服务商未提供";
        if (quota.buckets().isEmpty()) {
            if (quota.reading()) return "正在读取…";
            if (quota.blocked()) return "当前用量受限";
            if (quota.failed()) return account.type().equals(CodexAccount.KEY) ? "API Key 暂无额度信息" : "读取失败，点按重试";
            return quota.asOf() == 0 ? "点按查看" : "暂无额度信息";
        }
        var main = quota.buckets().get(0);
        var labels = new ArrayList<String>();
        if (!main.id().equals("codex")) labels.add(main.name());
        for (var window : main.windows()) {
            if (labels.size() == 2) break;
            labels.add(window.label() + " " + window.remaining() + "%");
        }
        if (main.windows().isEmpty() && !main.credits().isBlank()) labels.add("积分 " + main.credits());
        if (labels.isEmpty()) return "当前用量受限";
        return (quota.failed() ? "上次 · " : "") + String.join("  ·  ", labels);
    }

    void open(CodexAccount.State account) {
        if (dialog != null) return;
        content = ui.column();
        ui.pad(content, 21, 4, 21, 8);
        var scroller = new ScrollView(host);
        scroller.addView(content, -1, -2);
        dialog = ui.dialog("剩余额度").setView(scroller)
                .setNegativeButton("关闭", null).setPositiveButton("刷新", null).create();
        dialog.setOnDismissListener(d -> {
            if (dialog != d) return;
            dialog = null;
            content = null;
            current = null;
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> host.act(s -> s.account.readQuota(true)));
        changed(account);
        host.act(s -> s.account.readQuota(account.quota().failed()));
    }

    void close() { if (dialog != null) dialog.dismiss(); }

    void changed(CodexAccount.State next) {
        if (dialog == null || next.equals(current)) return;
        if (current != null && (!next.email().equals(current.email()) || !next.type().equals(current.type())
                || !next.workspace().equals(current.workspace()))) { close(); return; }
        current = next;
        content.removeAllViews();
        var quota = next.quota();
        var refresh = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        refresh.setEnabled(!quota.reading() && next.signedIn() && !next.busy());
        refresh.setText(quota.reading() ? "读取中…" : "刷新");
        if (quota.blocked()) note("账号当前的常规用量受限。", ui.danger);
        if (quota.buckets().isEmpty()) {
            if (!quota.blocked()) note(summary(next), ui.muted);
            return;
        }
        if (quota.failed()) note("刷新失败，以下是上次读取的额度。", ui.danger);
        for (var bucket : quota.buckets()) {
            if (quota.buckets().size() > 1 || !bucket.id().equals("codex")) {
                var name = ui.label(bucket.name(), 16, ui.ink, true);
                ui.pad(name, 0, 14, 0, 0);
                content.addView(name, -1, -2);
            }
            for (var window : bucket.windows()) add(window);
            if (!bucket.credits().isBlank()) note("积分余额  " + bucket.credits(), ui.ink);
            if (bucket.restricted()) note("已达到此项支出限制。", ui.danger);
        }
        if (quota.asOf() > 0) note("更新于 " + android.text.format.DateFormat.format(
                "MM-dd HH:mm:ss", new Date(quota.asOf())), ui.muted);
    }

    private void add(AccountQuota.Window window) {
        var line = ui.row();
        ui.pad(line, 0, 16, 0, 6);
        int color = window.remaining() <= 10 ? ui.danger : ui.accent;
        line.addView(ui.label(window.label(), 15, ui.ink, true), ui.flex());
        var percent = ui.label("剩余 " + window.remaining() + "%", 15, color, true);
        percent.setGravity(Gravity.END);
        line.addView(percent);
        content.addView(line, -1, -2);
        var bar = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        bar.setProgressTintList(ColorStateList.valueOf(color));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(ui.line));
        bar.setMax(100);
        bar.setProgress(window.remaining());
        content.addView(bar, -1, ui.dp(7));
        if (window.resetsAt() > 0 && window.resetsAt() < Long.MAX_VALUE / 1000) {
            long when = window.resetsAt() * 1000L;
            String reset = android.text.format.DateFormat.format("MM-dd HH:mm", new Date(when)).toString();
            note(when <= System.currentTimeMillis() ? "上次重置时间已到，点刷新核对额度" : reset + " 重置", ui.muted);
        }
    }

    private void note(String value, int color) {
        var label = ui.label(value, 13, color, false);
        ui.pad(label, 0, 6, 0, 2);
        content.addView(label, -1, -2);
    }
}
