package com.ai.codex.nativechat;

import com.ai.codex.nativechat.transport.Protocol;
import com.ai.codex.nativechat.usage.Sub2Usage;
import com.ai.codex.nativechat.usage.TokenUsage;
import com.ai.codex.nativechat.usage.UsageStore;

import android.app.Dialog;
import android.view.Gravity;
import android.text.TextUtils;
import android.view.View;
import android.widget.LinearLayout;
import android.util.TypedValue;
import android.widget.ScrollView;
import android.widget.TextView;
import com.ai.codex.R;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import static com.ai.codex.nativechat.usage.TokenUsage.number;

/** Combines only device-side observations. A server's account totals are displayed separately. */
final class UsagePage {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private Dialog dialog, detail;
    private SettingsLayout page;
    private LinearLayout content, account;
    private ScrollView scroll;
    private View refresh;
    private UsageStore.Report report;
    private static final int[] PERIODS = {7, 30, 90, 0};
    private int period = 1, serial, request;
    private boolean expanded;
    private ChatSession.State state;

    UsagePage(NativeChatActivity host, ChatStyle ui) {
        this.host = host;
        this.ui = ui;
    }

    void open(ChatSession.State next) {
        if (dialog != null) return;
        state = next;
        dialog = new Dialog(host, ui.dark ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        page = new SettingsLayout(ui);
        page.title("用量统计", "返回设置", this::close);
        refresh = ui.icon(R.drawable.ic_chat_refresh, "重新读取用量", () -> refresh(true));
        page.top.addView(ui.icon(R.drawable.ic_chat_info, "查看统计说明", this::explain));
        page.top.addView(refresh);
        var body = ui.column();
        scroll = page.scroll(body);
        var tabs = new SettingsTabs(ui, new String[]{"7 天", "30 天", "90 天", "全部"}, period, nextPeriod -> {
            period = nextPeriod;
            expanded = false;
            if (report != null) render();
            scroll.scrollTo(0, 0);
        });
        var space = new LinearLayout.LayoutParams(-1, -2);
        space.bottomMargin = ui.dp(8);
        body.addView(tabs, space);
        content = ui.column();
        account = ui.column();
        body.addView(content, -1, -2);
        body.addView(account, -1, -2);
        dialog.setOnDismissListener(d -> { if (dialog == d) clear(); });
        page.show(dialog);
        var waiting = ui.card(content, 20);
        var spinner = new android.widget.ProgressBar(host);
        var size = new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24));
        size.gravity = Gravity.CENTER_HORIZONTAL;
        waiting.addView(spinner, size);
        page.note(waiting, "正在整理本机用量…", false).setGravity(Gravity.CENTER);
        refresh(false);
    }

    void close() {
        if (dialog == null) return;
        dialog.dismiss();
        clear();
    }

    private void clear() {
        if (detail != null) detail.dismiss();
        detail = null;
        serial++;
        request++;
        dialog = null;
        state = null;
        content = account = null;
        scroll = null;
        page = null;
        refresh = null;
        report = null;
        expanded = false;
    }

    void changed(ChatSession.State next) {
        if (dialog == null) return;
        var old = state;
        state = next;
        if (old.selection() != next.selection() || !old.profiles().active().id().equals(next.profiles().active().id())) {
            close();
            return;
        }
        if (old.activeCount() > next.activeCount() || !next.working() && !old.usage().equals(next.usage())) load(false);
        if (!old.account().type().equals(next.account().type()) || !old.account().email().equals(next.account().email())
                || !old.account().workspace().equals(next.account().workspace())
                || next.profiles().active().sub2api() && !old.account().quota().equals(next.account().quota())) accountUsage();
    }

    private void refresh(boolean force) {
        if (state.profiles().active().sub2api()) host.act(s -> s.account.readQuota(force));
        load(true);
        accountUsage();
    }

    private void load(boolean rescan) {
        int generation = ++serial;
        ui.enable(refresh, false);
        var store = UsageStore.get(host);
        // Draw the saved totals before checking for new CLI and background-agent rollouts.
        if (report == null && rescan) store.load(false, cached -> {
            if (dialog != null && generation == serial && !cached.days().isEmpty()) {
                report = cached;
                render();
            }
        });
        store.load(rescan, next -> {
            if (dialog == null || generation != serial) return;
            ui.enable(refresh, true);
            if (next.equals(report)) return;
            report = next;
            render();
            if (rescan && !next.error()) host.act(s -> s.workspace.usageImported());
        });
    }

    private void accountUsage() {
        int generation = ++request;
        account.removeAllViews();
        var gateway = state.account().quota().gateway();
        if (gateway != null) {
            page.section(account, "Sub2API  ·  当前密钥");
            page.row(account, state.profiles().active().label(), QuotaDialog.summary(state.account()), "详情", host::quota);
            gatewayStats("今日", gateway.today());
            gatewayStats("累计", gateway.total());
            page.note(account, "由站点单独统计，可能包含其他设备。上方时间筛选仅用于本机记录。", false);
            return;
        }
        if (state.profiles().active().api() || !CodexAccount.BROWSER.equals(state.account().type())) return;
        page.section(account, "当前账号");
        page.note(account, "正在读取账号用量…", false);
        host.act(s -> s.workspace.global("account/usage/read", Protocol.object(), (data, error) -> {
            var summary = data == null ? null : data.optJSONObject("summary");
            long total = summary == null ? -1 : summary.optLong("lifetimeTokens", -1);
            long peak = summary == null ? -1 : summary.optLong("peakDailyTokens", -1);
            host.runOnUiThread(() -> {
                if (generation != request || dialog == null) return;
                account.removeAllViews();
                page.section(account, "当前账号");
                if (total >= 0 || peak >= 0) {
                    String info = total >= 0 ? "累计 " + number(total) + " Token" : "账号用量";
                    String detail = peak >= 0 ? "单日峰值 " + number(peak) + " Token" : "";
                    page.row(account, info, detail, "额度", host::quota);
                    page.note(account, "服务端统计，可能包含其他设备。", false);
                } else page.row(account, "剩余额度", "账号暂未提供累计用量", "", host::quota);
            });
        }));
    }

    private void gatewayStats(String title, Sub2Usage.Stats stats) {
        if (stats == null) return;
        var counts = new ArrayList<String>();
        if (stats.tokens() != null) counts.add(number(stats.tokens()) + " Token");
        if (stats.requests() != null) counts.add(number(stats.requests()) + " 次请求");
        page.row(account, title, String.join("  ·  ", counts),
                stats.cost() == null ? "" : Sub2Usage.money(stats.cost()), null);
    }

    private void explain() {
        if (detail != null && detail.isShowing()) return;
        detail = ui.dialog("统计说明")
                .setMessage("本机用量按任务结束日期汇总，包含这台设备上所有账号和供应商的记录。分支中复制的任务只计一次。\n\n"
                        + "输入已包含缓存，输出已包含推理。输入预测上报的 Token 计入总量和模型排行，不增加任务数。供应商未上报的用量不会计入总数。账号累计用量由服务端单独提供。\n\n"
                        + "左右滑动折线查看某个时段，点排行里的模型可单独查看它的趋势。")
                .setPositiveButton("知道了", null).show();
    }

    private void render() {
        content.removeAllViews();
        if (report.error()) {
            empty("用量读取失败", "请检查可用存储空间后刷新。");
            return;
        }
        int days = PERIODS[period];
        var today = LocalDate.now();
        var first = days > 0 ? today.minusDays(days - 1)
                : report.days().isEmpty() ? today : report.days().get(0).date();
        var counts = TokenUsage.Counts.ZERO;
        int turns = 0, missing = 0;
        Map<String, Long> models = new HashMap<>();
        List<UsageStore.Day> filtered = new ArrayList<>();
        for (var day : report.days()) {
            if (day.date().isBefore(first) || day.date().isAfter(today)) continue;
            filtered.add(day);
            counts = counts.plus(day.counts());
            turns += day.turns();
            missing += day.missing();
            day.models().forEach((key, n) -> models.merge(key, n, Long::sum));
        }
        if (report.partial()) page.note(content, "部分历史记录暂时无法读取，请稍后刷新。", true);
        if (turns == 0) {
            empty(missing > 0 ? "任务未上报用量" : "这个时段暂无用量",
                    missing > 0 ? "此时段的任务没有返回 Token 统计。" : "完成任务后，趋势和模型排行会显示在这里。");
            return;
        }

        var hero = ui.card(content, 16);
        var heading = ui.row();
        heading.addView(ui.label("本机 Token 用量", 14, ui.muted, true), ui.flex());
        var tasks = ui.label(number(turns) + " 个任务", 12, ui.muted, false);
        heading.addView(tasks);
        hero.addView(heading, -1, -2);
        amount(hero, counts.tokens());
        addChart(hero, first, today, filtered, null);
        ui.divider(hero, 0);
        var metrics = ui.row();
        ui.pad(metrics, 0, 13, 0, 0);
        metrics.setBaselineAligned(false);
        metrics.addView(metric("输入", counts.input(), "含缓存", counts.cached()), ui.flex());
        var split = new View(host);
        split.setBackgroundColor(ui.line);
        var params = new LinearLayout.LayoutParams(Math.max(1, ui.dp(1) / 2), ui.dp(47));
        params.setMargins(ui.dp(8), 0, ui.dp(13), 0);
        metrics.addView(split, params);
        metrics.addView(metric("输出", counts.output(), "含推理", counts.reasoning()), ui.flex());
        hero.addView(metrics, -1, -2);
        if (missing > 0) page.note(content, "未计入 " + number(missing) + " 个未上报用量的任务。", false);

        var items = new ArrayList<>(models.entrySet());
        items.removeIf(e -> e.getValue() <= 0);
        items.sort(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry::getKey));
        var legend = ui.row();
        page.section(legend, "模型用量排行").setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        var count = ui.label(items.size() + " 个模型", 13, ui.muted, false);
        ui.pad(count, 0, 18, 4, 8);
        legend.addView(count);
        content.addView(legend, -1, -2);
        if (items.isEmpty()) {
            page.note(content, "暂无可排行的模型用量。", false);
            return;
        }
        var ranking = ui.card(content, 0);
        ranking.setClipToOutline(true);
        int visible = expanded ? items.size() : Math.min(6, items.size());
        long total = counts.tokens();
        for (int i = 0; i < visible; i++) {
            var item = items.get(i);
            if (i != 0) ui.divider(ranking, 15);
            rank(ranking, i + 1, item.getKey(), item.getValue(), total,
                    () -> modelPage(item.getKey(), item.getValue(), total, first, today, filtered));
        }
        if (items.size() > 6) {
            ui.divider(ranking, 15);
            ranking.addView(ui.action(expanded ? "收起排行" : "查看全部 " + items.size() + " 个模型", ui.accent, 0, () -> {
                expanded = !expanded;
                render();
            }), -1, -2);
        }
    }

    private void empty(String name, String text) {
        var box = ui.card(content, 24);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        var icon = ui.glyph(R.drawable.ic_chat_usage, ui.accent);
        icon.setBackground(ui.shape(ui.tint, 20, 0));
        ui.pad(icon, 13, 13, 13, 13);
        box.addView(icon, ui.dp(54), ui.dp(54));
        var title = ui.label(name, 17, ui.ink, true);
        ui.pad(title, 0, 15, 0, 5);
        box.addView(title);
        var hint = ui.label(text, 14, ui.muted, false);
        hint.setGravity(Gravity.CENTER);
        box.addView(hint, -1, -2);
    }

    private void amount(LinearLayout card, long n) {
        var value = ui.numeric(number(n), 34, ui.ink);
        value.setLetterSpacing(-.025f);
        value.setMaxLines(1);
        value.setAutoSizeTextTypeUniformWithConfiguration(14, 34, 1, TypedValue.COMPLEX_UNIT_SP);
        value.setGravity(Gravity.CENTER_VERTICAL);
        value.setContentDescription(number(n) + " Token");
        card.addView(value, -1, ui.dp(52));
    }

    private LinearLayout metric(String name, long n, String sub, long subset) {
        var column = ui.column();
        column.addView(ui.label(name, 13, ui.muted, false));
        var value = ui.numeric(number(n), 18, ui.ink);
        value.setMaxLines(1);
        value.setAutoSizeTextTypeUniformWithConfiguration(10, 18, 1, TypedValue.COMPLEX_UNIT_SP);
        value.setGravity(Gravity.CENTER_VERTICAL);
        column.addView(value, -1, ui.dp(29));
        column.addView(ui.label(sub + " " + number(subset), 12, ui.muted, false));
        return column;
    }

    private void addChart(LinearLayout card, LocalDate first, LocalDate last, List<UsageStore.Day> days, String model) {
        boolean monthly = ChronoUnit.DAYS.between(first, last) > 120;
        boolean yearly = ChronoUnit.YEARS.between(first, last) > 10;
        var points = new ArrayList<UsageChart.Point>();
        int i = 0;
        for (var date = yearly ? first.withDayOfYear(1) : monthly ? first.withDayOfMonth(1) : first;
                !date.isAfter(last);) {
            var next = yearly ? date.plusYears(1) : monthly ? date.plusMonths(1) : date.plusDays(1);
            int known = 0, missing = 0;
            long count = 0;
            while (i < days.size() && days.get(i).date().isBefore(next)) {
                var day = days.get(i++);
                count += model == null ? day.counts().tokens() : day.models().getOrDefault(model, 0L);
                known += day.turns();
                missing += day.missing();
            }
            String tick = yearly ? Integer.toString(date.getYear()) : monthly ? date.getYear() % 100 + "/" + date.getMonthValue()
                    : date.getMonthValue() + "/" + date.getDayOfMonth();
            String label = (first.getYear() == last.getYear() && !yearly ? "" : date.getYear() + "年")
                    + (yearly ? "" : date.getMonthValue() + "月" + (monthly ? "" : date.getDayOfMonth() + "日"));
            points.add(new UsageChart.Point(tick, label, known == 0 && missing > 0 ? -1 : count, missing));
            date = next;
        }
        var readout = ui.numeric("", 13, ui.accent);
        readout.setGravity(Gravity.CENTER_VERTICAL);
        var indicator = ui.row();
        var dot = new View(host);
        dot.setBackground(ui.shape(ui.accent, 4, 0));
        var size = new LinearLayout.LayoutParams(ui.dp(7), ui.dp(7));
        size.setMarginEnd(ui.dp(7));
        indicator.addView(dot, size);
        indicator.addView(readout, ui.flex());
        ui.pad(indicator, 1, 1, 0, 8);
        card.addView(indicator, -1, -2);
        card.addView(new UsageChart(ui, points, readout), -1, ui.dp(model == null ? 165 : 212));
        if (model == null) {
            var gap = new android.widget.Space(host);
            card.addView(gap, -1, ui.dp(10));
        }
    }

    private static String percentage(long value, long total) {
        double ratio = (double) value / Math.max(1, total);
        return ratio < .001 ? "<0.1%" : String.format(Locale.US, "%.1f%%", ratio * 100);
    }

    private void rank(LinearLayout ranking, int place, String model, long value, long total, Runnable action) {
        var row = ui.row();
        row.setFocusable(true);
        row.setBackground(ui.ripple(0, 0));
        row.setOnClickListener(v -> action.run());
        ui.pad(row, 14, 14, 12, 14);
        var index = ui.numeric(String.valueOf(place), 13, place == 1 ? ui.accent : ui.muted);
        index.setGravity(Gravity.CENTER);
        index.setBackground(ui.shape(place == 1 ? ui.tint : ui.paper, 9, 0));
        var size = new LinearLayout.LayoutParams(-2, -2);
        size.setMarginEnd(ui.dp(12));
        index.setMinWidth(ui.dp(30));
        index.setMinHeight(ui.dp(30));
        row.addView(index, size);
        var lines = ui.column();
        var head = ui.row();
        var name = ui.label(model, 15, ui.ink, true);
        ui.single(name);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        head.addView(name, ui.flex());
        var percent = ui.numeric(percentage(value, total), 13, ui.accent);
        ui.pad(percent, 7, 0, 0, 0);
        head.addView(percent);
        lines.addView(head, -1, -2);
        var bar = new LinearLayout.LayoutParams(-1, ui.dp(5));
        bar.setMargins(0, ui.dp(8), 0, ui.dp(6));
        lines.addView(new MeterBar(ui, (double) value / Math.max(1, total), ui.accent), bar);
        lines.addView(ui.numeric(number(value) + " Token", 13, ui.muted));
        row.addView(lines, ui.flex());
        var arrow = new LinearLayout.LayoutParams(ui.dp(17), ui.dp(17));
        arrow.setMarginStart(ui.dp(8));
        row.addView(page.chevron(), arrow);
        row.setContentDescription("第 " + place + " 名，" + model + "，" + number(value) + " Token，占 "
                + percentage(value, total) + "。查看趋势");
        ranking.addView(row, -1, -2);
    }

    private void modelPage(String model, long amount, long total, LocalDate first, LocalDate today,
                           List<UsageStore.Day> days) {
        if (detail != null && detail.isShowing()) return;
        var child = new Dialog(host, ui.dark ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        detail = child;
        var layout = new SettingsLayout(ui);
        layout.title("模型用量", "返回用量统计", child::dismiss);
        var body = ui.column();
        layout.scroll(body);
        var name = ui.label(model, 21, ui.ink, true);
        ui.pad(name, 3, 10, 3, 3);
        body.addView(name, -1, -2);
        layout.note(body, first + "  –  " + today, false);
        var card = ui.card(body, 16);
        card.addView(ui.label("Token 用量  ·  占总量 " + percentage(amount, total), 14, ui.muted, true));
        amount(card, amount);
        addChart(card, first, today, days, model);
        layout.note(body, "拖动折线查看各时段的用量。", false);
        child.setOnDismissListener(d -> { if (detail == d) detail = null; });
        layout.show(child);
    }
}
