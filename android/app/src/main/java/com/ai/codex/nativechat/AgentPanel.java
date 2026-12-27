package com.ai.codex.nativechat;

import com.ai.codex.nativechat.timeline.Timeline;

import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import com.ai.codex.R;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;

/** Read-only agent tab of the workbench. */
final class AgentPanel {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final LinearLayout panel, empty;
    private final TextView heading, subtitle, hint, activity, earlier, emptyTitle, emptyNote;
    private final ImageButton back, refresh;
    private final ProgressBar progress;
    private final ListView list;
    private final Rows rows = new Rows();
    private final MessageList messages;
    private final Runnable poll = this::refresh;
    private final LinkedHashMap<String, AgentThreads.Part> turns = new LinkedHashMap<>();
    private ChatSession.State state;
    // Keep the last verified list usable while a refresh is in flight.
    private AgentThreads reader, pending;
    private AgentThreads.Agent selected;
    private Timeline.Row event;
    private String target = "", cursor = "", status = "", error = "";
    private String restoreRoot = "", restoreAgent = "";
    private int revision;
    private boolean open, paused, loading, moreLoaded;
    AgentPanel(NativeChatActivity host, ChatStyle ui, Consumer<String> quote) {
        this.host = host;
        this.ui = ui;
        panel = ui.column();
        panel.setBackgroundColor(ui.paper);
        panel.setAccessibilityPaneTitle("子代理会话");

        var header = ui.row();
        ui.pad(header, 4, 5, 4, 5);
        back = ui.icon(R.drawable.ic_chat_back, "返回子代理列表", this::back);
        header.addView(back);
        var titles = ui.column();
        heading = ui.label("子代理", 18, ui.ink, true);
        subtitle = ui.label("", 12, ui.muted, false);
        ui.single(heading);
        ui.single(subtitle);
        titles.addView(heading);
        titles.addView(subtitle);
        header.addView(titles, ui.flex());
        refresh = ui.icon(R.drawable.ic_chat_refresh, "刷新子代理会话", this::refresh);
        header.addView(refresh);
        panel.addView(header, -1, -2);
        progress = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(ui.accent));
        panel.addView(progress, -1, ui.dp(2));
        ui.divider(panel, 0);
        hint = ui.label("", 13, ui.danger, false);
        ui.pad(hint, 16, 10, 16, 6);
        panel.addView(hint, -1, -2);
        activity = ui.action("查看子任务详情", ui.accent, ui.tint,
                this::showEvent);
        activity.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        ui.single(activity);
        ui.adorn(activity, R.drawable.ic_chat_info, true);
        var inset = new LinearLayout.LayoutParams(-1, -2);
        inset.setMargins(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(4));
        panel.addView(activity, inset);
        earlier = ui.action("查看更早的消息", ui.accent, 0, () -> read(true));
        panel.addView(earlier, -1, -2);

        list = new ListView(host);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        ui.pad(list, 10, 6, 10, 14);
        list.setAdapter(rows);
        list.setOnItemClickListener((parent, view, pos, id) -> select(rows.getItem(pos)));
        panel.addView(list, -1, -1);
        messages = new MessageList(ui, quote);
        messages.agentLinks(this::open);
        panel.addView(messages, -1, -1);
        empty = ui.column();
        empty.setGravity(Gravity.CENTER);
        ui.pad(empty, 24, 8, 24, 36);
        empty.addView(ui.glyph(R.drawable.ic_chat_agents, ui.muted), ui.dp(34), ui.dp(34));
        emptyTitle = ui.label("", 16, ui.ink, true);
        emptyTitle.setGravity(Gravity.CENTER);
        ui.pad(emptyTitle, 0, 14, 0, 6);
        empty.addView(emptyTitle);
        emptyNote = ui.label("", 14, ui.muted, false);
        emptyNote.setGravity(Gravity.CENTER);
        empty.addView(emptyNote);
        panel.addView(empty, -1, -1);
        render();

    }

    View view() { return panel; }

    void active(boolean showing) {
        if (open == showing) return;
        open = showing;
        panel.removeCallbacks(poll);
        if (showing) { render(); refresh(); }
    }

    private void showEvent() {
        if (event != null) messages.inspect(event);
    }

    void open(Timeline.Row row) {
        if (state == null) return;
        event = row;
        target = row != null && row.agentIds().size() == 1 ? row.agentIds().get(0) : "";
        clearSelection();
        render();
        if (open) refresh();
    }

    boolean back() {
        if (selected == null && target.isEmpty()) return false;
        target = "";
        event = null;
        clearSelection();
        render();
        refresh();
        return true;
    }

    void save(Bundle out) {
        if (state == null || state.threadId().isEmpty()) return;
        out.putString("agents-parent", state.threadId());
        out.putString("agents-selection", selected == null ? target : selected.id());
    }

    void restore(Bundle saved) {
        restoreRoot = saved.getString("agents-parent", "");
        restoreAgent = saved.getString("agents-selection", "");
    }

    void changed(ChatSession.State next) {
        if (next != null && next.phase() == ChatSession.Phase.CONNECTING) next = null;
        var old = state;
        state = next;
        boolean switched = old != null && (next == null || !old.threadId().equals(next.threadId())
                || old.selection() != next.selection());
        if (switched) release();
        if (next == null) { render(); return; }
        if (!restoreRoot.isEmpty() && next.phase() != ChatSession.Phase.OPENING && !next.threadId().isEmpty()) {
            if (restoreRoot.equals(next.threadId())) target = restoreAgent;
            restoreRoot = restoreAgent = "";
        }
        if (open && (old == null || switched || old.working() != next.working()) && !loading) {
            render();
            refresh();
        }
    }

    void backgrounded() {
        paused = true;
        panel.removeCallbacks(poll);
    }

    void foregrounded() {
        paused = false;
        if (open && !loading) refresh();
    }

    private void clearSelection() {
        revision++;
        if (pending != null) pending.cancel();
        pending = null;
        panel.removeCallbacks(poll);
        selected = null;
        turns.clear();
        cursor = status = error = "";
        moreLoaded = loading = false;
        messages.update(List.of(), true);
    }

    void release() {
        if (reader != null) reader.cancel();
        reader = null;
        event = null;
        target = "";
        clearSelection();
        rows.set(List.of());
        render();
    }

    private void refresh() {
        if (!open || paused || loading || state == null || state.threadId().isEmpty()) return;
        if (selected != null) { read(false); return; }
        var source = pending = new AgentThreads(state.threadId());
        int ticket = start();
        String wanted = target;
        host.act(session -> source.list(session, wanted, index -> host.runOnUiThread(() -> {
            if (ticket != revision) return;
            pending = null;
            loading = false;
            error = index.error();
            if (!error.isEmpty() && index.agents().isEmpty() && !rows.items.isEmpty()) {
                source.cancel();
                finish();
                return;
            }
            if (reader != null) reader.cancel();
            reader = source;
            var entries = new ArrayList<>(index.agents());
            entries.sort(Comparator.comparing((AgentThreads.Agent a) -> !related(a))
                    .thenComparing(Comparator.comparingLong(AgentThreads.Agent::updated).reversed()));
            rows.set(List.copyOf(entries));
            if (!wanted.isEmpty()) {
                for (var agent : entries) if (agent.id().equals(wanted)) { select(agent); return; }
                error = event == null ? "暂未找到对应会话，请刷新重试" : "暂未找到对应会话，可刷新重试或查看子任务详情";
            }
            finish();
        })));
    }

    private boolean related(AgentThreads.Agent a) {
        return event != null && event.agentIds().contains(a.id());
    }

    private void select(AgentThreads.Agent agent) {
        if (reader == null) return;
        clearSelection();
        if (!related(agent)) event = null;
        target = "";
        selected = agent;
        status = agent.status();
        messages.assistantName(agent.name());
        read(false);
    }

    private int start() {
        panel.removeCallbacks(poll);
        loading = true;
        error = "";
        render();
        return ++revision;
    }

    private void read(boolean earlierPage) {
        if (loading || selected == null || reader == null || paused || !open) return;
        int ticket = start();
        var source = reader;
        String id = selected.id(), from = earlierPage ? cursor : "";
        host.act(session -> source.read(session, id, from, page -> host.runOnUiThread(() -> {
            if (ticket != revision) return;
            loading = false;
            error = page.error();
            if (error.isEmpty()) {
                if (!earlierPage) status = page.status();
                if (earlierPage || !moreLoaded) cursor = page.next();
                if (earlierPage) moreLoaded = true;
                merge(page.parts(), earlierPage);
            }
            finish();
        })));
    }

    private void merge(List<AgentThreads.Part> parts, boolean earlierPage) {
        if (parts.isEmpty() || parts.stream().allMatch(part -> part.equals(turns.get(part.id())))) return;
        boolean reset = turns.isEmpty();
        var previous = earlierPage ? new LinkedHashMap<>(turns) : null;
        if (earlierPage) turns.clear();
        for (var part : parts) {
            if (!part.equals(turns.get(part.id()))) turns.put(part.id(), part);
        }
        if (earlierPage) turns.putAll(previous);
        var combined = new ArrayList<Timeline.Row>();
        for (var part : turns.values()) combined.addAll(part.rows());
        messages.update(List.copyOf(combined), reset);
    }

    private void finish() {
        render();
        if (!paused && open && state != null && (state.working() || (selected == null
                ? rows.items.stream().anyMatch(AgentThreads.Agent::active) : "运行中".equals(status))))
            panel.postDelayed(poll, selected != null && error.isEmpty() ? 3000 : 5500);
    }

    private void render() {
        boolean detail = selected != null;
        boolean hasContent = detail ? messages.getCount() > 0 : !rows.items.isEmpty();
        back.setVisibility(detail || !target.isEmpty() ? View.VISIBLE : View.GONE);
        heading.setText(detail ? selected.name() : "子代理");
        heading.setPadding(back.getVisibility() == View.GONE ? ui.dp(12) : 0, 0, 0, 0);
        subtitle.setPadding(heading.getPaddingLeft(), 0, 0, 0);
        String model = detail && !selected.model().isEmpty() ? " · " + selected.model() : "";
        subtitle.setText(detail ? status + " · 只读" + model : rows.items.isEmpty()
                ? "当前会话" : "当前会话 · " + rows.items.size() + " 个子代理");
        progress.setVisibility(loading ? View.VISIBLE : View.INVISIBLE);
        ui.enable(refresh, !loading && state != null && !state.threadId().isEmpty());
        hint.setText(error);
        hint.setVisibility(error.isEmpty() ? View.GONE : View.VISIBLE);
        activity.setVisibility(event == null ? View.GONE : View.VISIBLE);
        if (event != null) activity.setText(event.title() + " · 详情 ›");
        earlier.setVisibility(detail && !cursor.isEmpty() ? View.VISIBLE : View.GONE);
        ui.enable(earlier, !loading);
        messages.setVisibility(detail && hasContent ? View.VISIBLE : View.GONE);
        list.setVisibility(!detail && hasContent ? View.VISIBLE : View.GONE);
        empty.setVisibility(hasContent ? View.GONE : View.VISIBLE);
        if (hasContent) return;
        boolean waiting = loading || !open && state != null && !state.threadId().isEmpty();
        emptyTitle.setText(waiting ? "正在读取…" : !error.isEmpty() ? "暂时无法显示"
                : detail ? "暂无消息" : "暂无子代理");
        emptyNote.setText(waiting || !error.isEmpty() ? "" : detail
                ? "这条会话还没有可查看的消息。" : "当前会话的子代理会显示在这里。");
    }

    private final class Rows extends BaseAdapter {
        private List<AgentThreads.Agent> items = List.of();
        private final java.text.DateFormat stamp = new java.text.SimpleDateFormat("MM-dd HH:mm",
                java.util.Locale.getDefault());

        private List<String> highlighted = List.of();

        void set(List<AgentThreads.Agent> next) {
            var matches = event == null ? List.<String>of() : event.agentIds();
            if (matches.equals(highlighted) && items.equals(next)) return;
            highlighted = matches;
            items = next;
            notifyDataSetChanged();
        }

        @Override public int getCount() { return items.size(); }
        @Override public AgentThreads.Agent getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            var cell = recycled instanceof Cell view ? view : new Cell();
            var item = getItem(position);
            boolean match = related(item);
            cell.body.setBackground(ui.ripple(match ? ui.tint : ui.surface, 16));
            cell.name.setText(item.name());
            cell.badge.setText(item.status());
            cell.badge.setTextColor(item.active() ? ui.accent : "异常".equals(item.status()) ? ui.danger : ui.muted);
            var details = new java.util.StringJoiner(" · ");
            if (match) details.add("本次任务");
            if (!item.model().isEmpty()) details.add(item.model());
            if (item.updated() > 0) details.add(stamp.format(new Date(item.updated() * 1000L)));
            cell.info.setText(details.toString());
            cell.info.setVisibility(details.length() == 0 ? View.GONE : View.VISIBLE);
            return cell;
        }
    }

    private final class Cell extends LinearLayout {
        final LinearLayout body = ui.row();
        final TextView name = ui.label("", 15, ui.ink, true);
        final TextView badge = ui.label("", 12, ui.muted, true);
        final TextView info = ui.label("", 12, ui.muted, false);

        Cell() {
            super(host);
            ui.pad(this, 0, 4, 0, 4);
            addView(body, -1, -2);
            ui.pad(body, 13, 13, 10, 13);
            body.setMinimumHeight(ui.dp(68));
            var labels = ui.column();
            var title = ui.row();
            ui.single(name);
            title.addView(name, ui.flex());
            ui.pad(badge, 6, 0, 0, 0);
            title.addView(badge);
            labels.addView(title, -1, -2);
            info.setMaxLines(2);
            info.setEllipsize(android.text.TextUtils.TruncateAt.END);
            ui.pad(info, 0, 5, 0, 0);
            labels.addView(info, -1, -2);
            body.addView(labels, ui.flex());
            var arrow = ui.glyph(R.drawable.ic_chat_chevron, ui.muted);
            arrow.setRotation(-90);
            body.addView(arrow, ui.dp(20), ui.dp(20));
        }
    }
}
