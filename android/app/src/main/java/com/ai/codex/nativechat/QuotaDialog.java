package com.ai.codex.nativechat;

import com.ai.codex.nativechat.usage.Sub2Usage;
import com.ai.codex.nativechat.usage.TokenUsage;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import com.ai.codex.R;
import static com.ai.codex.nativechat.usage.TokenUsage.number;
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
    private Dialog dialog;
    private View refresh;
    private ProgressBar spinner;
    private LinearLayout content;
    private CodexAccount.State current;
    private TokenUsage.Context context;

    QuotaDialog(NativeChatActivity host, ChatStyle ui) {
        this.host = host;
        this.ui = ui;
    }

    static String summary(CodexAccount.State account) {
        var quota = account.quota();
        if (quota.gateway() != null) {
            if (quota.asOf() == 0 && quota.reading()) return "正在读取用量…";
            if (!quota.failed() && quota.asOf() == 0) return "点按查看额度";
            return quota.gateway().summary();
        }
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

    void open(CodexAccount.State account) { open(account, null); }

    void open(CodexAccount.State account, TokenUsage.Context usage) {
        if (dialog != null) return;
        context = usage;
        var windowDialog = new Dialog(host, ui.dark ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        dialog = windowDialog;
        var window = dialog.getWindow();
        window.setDecorFitsSystemWindows(false);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(ui.dark ? .52f : .30f);

        var root = new FrameLayout(host);
        root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.setOnClickListener(v -> windowDialog.dismiss());
        var panel = ui.column();
        var paper = ui.shape(ui.paper, 0, 0);
        float r = ui.dp(25);
        paper.setCornerRadii(new float[]{r,r,r,r,0,0,0,0});
        panel.setBackground(paper);
        panel.setClickable(true);
        panel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        String title = usage == null ? "剩余额度" : "上下文与额度";
        panel.setAccessibilityPaneTitle(title);
        root.addView(panel, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int side = Math.max(0, (v.getWidth() - bars.left - bars.right - ui.dp(560)) / 2);
            v.setPadding(bars.left + side, bars.top + ui.dp(24), bars.right + side, 0);
            panel.setPadding(0, 0, 0, bars.bottom);
            return insets;
        });
        root.addOnLayoutChangeListener((v, l, t, right, b, ol, ot, or, ob) -> {
            if (right - l != or - ol) v.requestApplyInsets();
        });
        var header = ui.row();
        ui.pad(header, 20, 9, 7, 4);
        var name = ui.label(title, 19, ui.ink, true);
        name.setAccessibilityHeading(true);
        header.addView(name, ui.flex());
        refresh = ui.icon(R.drawable.ic_chat_refresh, "刷新账号额度", () -> host.act(s -> s.account.readQuota(true)));
        header.addView(refresh, ui.dp(46), ui.dp(46));
        spinner = new ProgressBar(host);
        ui.pad(spinner, 12, 12, 12, 12);
        spinner.setContentDescription("正在刷新账号额度");
        header.addView(spinner, ui.dp(46), ui.dp(46));
        header.addView(ui.icon(R.drawable.ic_chat_close, "关闭", windowDialog::dismiss));
        panel.addView(header, -1, -2);
        content = ui.column();
        ui.pad(content, 16, 0, 16, 20);
        var scroll = new ScrollView(host);
        scroll.addView(content, -1, -2);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));
        dialog.setContentView(root);
        dialog.setOnDismissListener(d -> {
            if (dialog != d) return;
            dialog = null;
            content = null;
            refresh = spinner = null;
            current = null;
            context = null;
        });
        changed(account, usage);
        dialog.show();
        window.setLayout(-1, -1);
        var bars = window.getInsetsController();
        int nav = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        if (bars != null) bars.setSystemBarsAppearance(ui.dark ? 0 : nav, nav);
        root.requestApplyInsets();
        host.act(s -> s.account.readQuota(account.quota().failed()));
    }

    void close() { if (dialog != null) dialog.dismiss(); }

    void changed(CodexAccount.State next, TokenUsage.Context usage) {
        if (dialog == null || next.equals(current) && (context == null || context.equals(usage))) return;
        if (context != null) context = usage;
        if (current != null && (!next.quota().channel().equals(current.quota().channel())
                || next.quota().gateway() == null && (!next.email().equals(current.email())
                || !next.type().equals(current.type()) || !next.workspace().equals(current.workspace())))) {
            close();
            return;
        }
        current = next;
        var quota = next.quota();
        content.removeAllViews();
        if (context != null) {
            addContext(context);
            var heading = ui.label(quota.gateway() == null ? "账号剩余额度" : "Sub2API 余额与限额", 15, ui.ink, true);
            heading.setAccessibilityHeading(true);
            ui.pad(heading, 3, 17, 3, 5);
            content.addView(heading, -1, -2);
        }
        refresh.setVisibility(quota.reading() || (!next.signedIn() && quota.gateway() == null) ? View.GONE : View.VISIBLE);
        ui.enable(refresh, !next.busy());
        spinner.setVisibility(quota.reading() ? View.VISIBLE : View.GONE);
        if (quota.gateway() != null) {
            addGateway(quota);
            return;
        }
        if (quota.blocked()) note(content, "账号当前的常规用量受限。", ui.danger);
        if (quota.buckets().isEmpty()) {
            if (!quota.blocked()) {
                var empty = ui.card(content, 15);
                var status = ui.label(summary(next), 14, ui.muted, false);
                if (quota.failed() && next.signedIn()) {
                    status.setText(next.type().equals(CodexAccount.KEY) ? "API Key 暂无额度信息" : "额度读取失败，请点右上角刷新。");
                } else if (!quota.reading() && next.signedIn()) status.setText("当前账号暂无额度信息");
                empty.addView(status, -1, -2);
            }
            return;
        }
        if (quota.failed()) note(content, "刷新失败，以下是上次读取的额度。", ui.danger);
        for (var bucket : quota.buckets()) {
            var card = ui.card(content, 16);
            if (quota.buckets().size() > 1 || !bucket.id().equals("codex")) {
                var name = ui.label(bucket.name(), 15, ui.ink, true);
                ui.pad(name, 0, 0, 0, 10);
                card.addView(name, -1, -2);
            }
            boolean another = false;
            for (var interval : bucket.windows()) {
                add(card, interval, another);
                another = true;
            }
            if (!bucket.credits().isBlank()) stat(card, "积分余额", bucket.credits());
            if (bucket.restricted()) note(card, "已达到此项支出限制。", ui.danger);
        }
        if (quota.asOf() > 0) note(content, "更新于 " + android.text.format.DateFormat.format(
                "MM-dd HH:mm:ss", new Date(quota.asOf())), ui.muted);
    }

    private void addGateway(AccountQuota.State quota) {
        var data = quota.gateway();
        var card = ui.card(content, 16);
        if (quota.failed()) {
            card.addView(ui.label(data.error(), 14, ui.danger, false));
            note(card, "可点右上角刷新。用量读取与对话请求相互独立。", ui.muted);
            return;
        }
        if (quota.asOf() == 0) {
            card.addView(ui.label("正在读取 Sub2API 用量…", 14, ui.muted, false));
            return;
        }
        String title = data.plan().isBlank() ? "Sub2API" : "Sub2API  ·  " + data.plan();
        card.addView(ui.label(title, 15, ui.ink, true), -1, -2);
        if (!data.warning().isEmpty()) note(card, data.warning(), ui.danger);
        if (!data.amount().isEmpty()) {
            note(card, data.label(), ui.muted);
            card.addView(ui.numeric(data.amount(), 25, quota.blocked() ? ui.danger : ui.ink), -1, -2);
        } else if (data.limits().isEmpty() && !quota.blocked()) note(card, "站点未提供剩余额度", ui.muted);
        for (var item : data.limits()) {
            var block = ui.column();
            ui.pad(block, 0, 12, 0, 0);
            card.addView(block, -1, -2);
            double ratio = item.remaining() / item.limit();
            int color = ratio <= .1 ? ui.danger : ui.dark ? 0xff70d8bd : 0xff147961;
            stat(block, item.label(), Sub2Usage.money(item.remaining()) + " / " + Sub2Usage.money(item.limit()));
            var bar = new MeterBar(ui, ratio, color);
            bar.setContentDescription(item.label() + "剩余 " + Sub2Usage.money(item.remaining()));
            block.addView(bar, -1, ui.dp(7));
            if (item.resetsAt() > 0) {
                String time = android.text.format.DateFormat.format("MM-dd HH:mm", new Date(item.resetsAt())).toString();
                note(block, item.resetsAt() <= System.currentTimeMillis() ? "已到重置时间，刷新查看最新额度" : time + " 重置", ui.muted);
            }
        }
        if (!data.limits().isEmpty()) note(card, "进度条显示剩余额度 / 上限", ui.muted);
        if (data.expiresAt() > 0) note(card, android.text.format.DateFormat.format(
                "yyyy-MM-dd HH:mm", new Date(data.expiresAt())) + " 到期", ui.muted);
        if (data.today() != null || data.total() != null) {
            var usage = ui.card(content, 16);
            usage.addView(ui.label("当前密钥用量", 15, ui.ink, true));
            addStats(usage, "今日", data.today());
            addStats(usage, "累计", data.total());
        }
        note(content, "站点数据  ·  更新于 " + android.text.format.DateFormat.format(
                "MM-dd HH:mm:ss", new Date(quota.asOf())), ui.muted);
    }

    private void addStats(LinearLayout parent, String label, Sub2Usage.Stats stats) {
        if (stats == null) return;
        note(parent, label, ui.accent);
        if (stats.tokens() != null) stat(parent, "Token", number(stats.tokens()));
        if (stats.requests() != null) stat(parent, "请求次数", number(stats.requests()));
        if (stats.cost() != null) stat(parent, "实际费用", Sub2Usage.money(stats.cost()));
    }

    private void addContext(TokenUsage.Context ctx) {
        var card = ui.card(content, 16);
        var heading = ui.label(ctx.model().isBlank() ? "当前会话" : ctx.model(), 16, ui.ink, true);
        heading.setAccessibilityHeading(true);
        ui.pad(heading, 0, 0, 0, 9);
        card.addView(heading, -1, -2);
        var last = ctx.last();
        if (last == null) {
            card.addView(ui.label("模型返回用量后，这里会显示上下文占比。", 14, ui.muted, false));
        } else {
            var summary = ui.row();
            var dial = new ContextRing(ui, null);
            dial.show(ctx);
            int size = ui.dp(host.getResources().getConfiguration().screenWidthDp < 350 ? 72 : 86);
            var space = new LinearLayout.LayoutParams(size, size);
            space.setMarginEnd(ui.dp(16));
            summary.addView(dial, space);
            var counts = ui.column();
            stat(counts, "已用", number(last.tokens()));
            stat(counts, "剩余", ctx.known() ? number(Math.max(0, ctx.limit() - last.tokens())) : "—");
            stat(counts, "上限", ctx.known() ? number(ctx.limit()) : "未提供");
            summary.addView(counts, ui.flex());
            card.addView(summary, -1, -2);
            var label = ui.label("最近一次请求  ·  单位为 Token", 12, ui.muted, false);
            ui.pad(label, 0, 10, 0, 12);
            card.addView(label);
            ui.divider(card, 0);
            var data = ui.row();
            data.setBaselineAligned(false);
            ui.pad(data, 0, 12, 0, 4);
            data.addView(metric("输入", last.input(), "缓存", last.cacheReported() ? last.cached() : -1), ui.flex());
            data.addView(metric("输出", last.output(), "推理", last.reasoning()), ui.flex());
            card.addView(data, -1, -2);
        }
        if (ctx.total() != null) stat(card, "会话累计", number(ctx.total().tokens()) + " Token");
        if (ctx.configured()) note(card, "采用模型设置的上限 " + number(ctx.limit()) + " Token。", ui.muted);
        addCacheRates(card, ctx);
    }

    private void addCacheRates(LinearLayout card, TokenUsage.Context ctx) {
        var section = ui.column();
        ui.pad(section, 0, 10, 0, 0);
        card.addView(section, -1, -2);
        ui.divider(section, 0);
        var heading = ui.row();
        ui.pad(heading, 0, 12, 0, 5);
        var title = ui.label("缓存命中率", 15, ui.ink, true);
        title.setAccessibilityHeading(true);
        heading.addView(title);
        var formula = ui.label("缓存输入 / 总输入", 12, ui.muted, false);
        formula.setGravity(Gravity.END);
        ui.pad(formula, 8, 0, 0, 0);
        heading.addView(formula, ui.flex());
        section.addView(heading, -1, -2);
        cacheRow(section, "最近请求", ctx.last());
        cacheRow(section, "会话累计", ctx.total());
    }

    private void cacheRow(LinearLayout parent, String scope, TokenUsage.Counts counts) {
        double ratio = counts == null ? -1 : counts.cacheRatio();
        String value = counts == null ? "—" : counts.cachePercent();
        var row = ui.row();
        ui.pad(row, 0, 4, 0, 4);
        var label = ui.label(scope, 13, ui.muted, false);
        ui.pad(label, 0, 0, 12, 0);
        row.addView(label);
        var meter = new MeterBar(ui, ratio, ui.accent);
        if (ratio < 0) meter.setVisibility(View.INVISIBLE);
        row.addView(meter, new LinearLayout.LayoutParams(0, ui.dp(6), 1));
        var amount = ui.numeric(value, 15, ratio > 0 ? ui.accent : ratio == 0 ? ui.ink : ui.muted);
        amount.setGravity(Gravity.END);
        ui.pad(amount, 8, 0, 0, 0);
        amount.setMinWidth(ui.dp(8) + (int) Math.ceil(amount.getPaint().measureText(">99.9%")));
        row.addView(amount);
        row.setContentDescription(scope + "缓存命中率" + (ratio < 0 ? "暂无数据"
                : value + "，输入 " + number(counts.input()) + "，其中缓存 " + number(counts.cached())));
        parent.addView(row, -1, -2);
    }

    private LinearLayout metric(String name, long n, String sub, long included) {
        var col = ui.column();
        col.addView(ui.label(name + "  " + number(n), 14, ui.ink, true));
        col.addView(ui.label("含" + sub + " " + (included < 0 ? "—" : number(included)), 12, ui.muted, false));
        return col;
    }

    private void stat(LinearLayout parent, String title, String value) {
        var row = ui.row();
        ui.pad(row, 0, 4, 0, 4);
        var label = ui.label(title, 14, ui.muted, false);
        ui.pad(label, 0, 0, 6, 0);
        row.addView(label);
        var amount = ui.numeric(value, 15, ui.ink);
        amount.setGravity(Gravity.END);
        row.addView(amount, ui.flex());
        parent.addView(row, -1, -2);
    }

    private void add(LinearLayout card, AccountQuota.Window window, boolean another) {
        var line = ui.row();
        ui.pad(line, 0, another ? 16 : 0, 0, 8);
        int left = window.remaining();
        int color = left <= 10 ? ui.danger : ui.dark ? 0xff70d8bd : 0xff147961;
        line.addView(ui.label(window.label(), 15, ui.ink, true), ui.flex());
        line.addView(ui.numeric("剩余 " + left + "%", 15, color));
        card.addView(line, -1, -2);
        card.addView(new MeterBar(ui, left / 100.0, color), -1, ui.dp(7));
        if (window.resetsAt() > 0 && window.resetsAt() < Long.MAX_VALUE / 1000) {
            long when = window.resetsAt() * 1000L;
            String reset = android.text.format.DateFormat.format("MM-dd HH:mm", new Date(when)).toString();
            note(card, when <= System.currentTimeMillis() ? "已到重置时间，刷新以查看最新额度" : reset + " 重置", ui.muted);
        }
    }

    private void note(LinearLayout parent, String value, int color) {
        var label = ui.label(value, 13, color, false);
        ui.pad(label, 1, 7, 1, 0);
        parent.addView(label, -1, -2);
    }
}
