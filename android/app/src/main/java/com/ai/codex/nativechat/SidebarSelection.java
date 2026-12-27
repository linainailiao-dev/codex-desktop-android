package com.ai.codex.nativechat;

import android.app.AlertDialog;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.ai.codex.R;
import com.ai.codex.nativechat.ChatSession.ThreadInfo;
import java.io.File;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Drawer-local selection. Row positions and duplicate conversation titles are never identifiers. */
final class SidebarSelection {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final Runnable redraw;
    private final Set<String> ids = new LinkedHashSet<>();
    private static final class Group {
        final List<String> members = new ArrayList<>();
        int selected;
    }
    private final Map<String, Group> groups = new HashMap<>();
    private final ArrayList<String> matches = new ArrayList<>();
    private final ArrayList<ThreadInfo> selected = new ArrayList<>();
    private final TextView cancel, count, all, scope, review, pin, unpin, copy, delete;
    private ChatSession.BatchAction pending;
    private int revision;
    final LinearLayout header, info, tools;
    private AlertDialog confirm;
    private ChatSession.State state;
    private boolean active, reviewing;

    SidebarSelection(NativeChatActivity host, ChatStyle ui, Runnable redraw) {
        this.host = host;
        this.ui = ui;
        this.redraw = redraw;

        header = ui.row();
        cancel = ui.action("取消", ui.ink, 0, this::cancel);
        cancel.setContentDescription("退出多选");
        header.addView(cancel);
        count = ui.label("", 17, ui.ink, true);
        count.setGravity(Gravity.CENTER);
        count.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.single(count);
        header.addView(count, ui.flex());
        all = ui.action("全选", ui.accent, 0, () -> toggle(matches));
        header.addView(all);

        info = ui.row();
        scope = ui.label("", 12, ui.muted, false);
        ui.pad(scope, 10, 0, 0, 0);
        ui.single(scope);
        info.addView(scope, ui.flex());
        review = ui.action("仅看已选", ui.accent, 0, () -> {
            reviewing = !reviewing;
            redraw.run();
        });
        info.addView(review);
        tools = ui.row();
        tools.setBaselineAligned(false);
        pin = action("置顶", R.drawable.ic_chat_pin, ui.ink, () -> pin(true));
        unpin = action("取消置顶", R.drawable.ic_chat_unpin, ui.ink, () -> pin(false));
        copy = action("复制标题", R.drawable.ic_chat_copy, ui.ink, this::copy);
        delete = action("删除", R.drawable.ic_chat_delete, ui.danger, this::confirmDelete);
        delete.setFilterTouchesWhenObscured(true);
        header.setVisibility(View.GONE);
        info.setVisibility(View.GONE);
        tools.setVisibility(View.GONE);
    }

    private TextView action(String text, int icon, int color, Runnable click) {
        var item = ui.action(text, color, 0, click);
        item.setTextSize(12);
        ui.pad(item, 0, 7, 0, 7);
        var drawable = host.getDrawable(icon).mutate();
        drawable.setTint(color);
        drawable.setBounds(0, 0, ui.dp(21), ui.dp(21));
        item.setCompoundDrawables(null, drawable, null, null);
        item.setCompoundDrawablePadding(ui.dp(4));
        item.setContentDescription("批量" + text);
        tools.addView(item, ui.flex());
        return item;
    }

    boolean active() { return active; }
    boolean reviewing() { return reviewing; }
    boolean checked(String id) { return ids.contains(id); }
    ArrayList<String> snapshot() { return new ArrayList<>(ids); }

    void start(List<String> initial, boolean reviewOnly) {
        reset();
        active = true;
        ids.addAll(initial);
        reviewing = reviewOnly && !ids.isEmpty();
    }

    void reset() {
        if (confirm != null) confirm.dismiss();
        confirm = null;
        ids.clear();
        selected.clear();
        matches.clear();
        groups.clear();
        state = null;
        active = reviewing = false;
        pending = null;
        revision++;
    }

    void cancel() {
        reset();
        redraw.run();
    }

    int groupState(String id) {
        var group = groups.get(id);
        if (group == null) return -1;
        return group.selected == 0 ? 0 : group.selected == group.members.size() ? 2 : 1;
    }

    void group(String project) {
        var group = groups.get(project);
        if (group != null) toggle(group.members);
    }

    void chat(String id) { toggle(List.of(id)); }

    private void toggle(List<String> target) {
        if (!active || pending != null || target.isEmpty()) return;
        if (ids.containsAll(target)) {
            // AbstractSet.removeAll(list) searches the entire list when the sizes are equal.
            for (String id : target) ids.remove(id);
        } else ids.addAll(target);
        if (ids.isEmpty()) reviewing = false;
        redraw.run();
    }

    List<SidebarRows.Row> bind(ChatSession.State current, SidebarRows.Page page, boolean filtering) {
        if (!active) return page.rows();
        state = current;
        selected.clear();
        int pinned = 0;
        for (var chat : current.history()) if (ids.contains(chat.id())) {
            selected.add(chat);
            if (chat.pinned()) pinned++;
        }
        if (selected.size() < ids.size() && !current.loadingHistory()) {
            ids.clear();
            for (var chat : selected) ids.add(chat.id());
        }
        if (ids.isEmpty()) reviewing = false;
        groups.clear();
        matches.clear();
        int here = 0;
        var checkedRows = new ArrayList<SidebarRows.Row>();
        for (var row : page.matching()) {
            String id = row.thread().id();
            boolean checked = ids.contains(id);
            if (reviewing && !checked) continue;
            matches.add(id);
            if (checked) here++;
            if (row.project() != null) {
                var group = groups.computeIfAbsent(row.project().id(), ignored -> new Group());
                group.members.add(id);
                if (checked) group.selected++;
            }
            if (reviewing) checkedRows.add(new SidebarRows.Row(SidebarRows.Kind.CHAT,
                    row.label(), row.project(), row.thread(), false));
        }
        int n = selected.size();
        boolean idle = pending == null;
        cancel.setText(idle ? "取消" : "返回");
        count.setText(idle ? (n == 0 ? "选择会话" : "已选 " + n + " 条")
                : pending == ChatSession.BatchAction.DELETE ? "正在删除…" : "正在保存…");
        boolean full = !matches.isEmpty() && here == matches.size();
        all.setText(full ? "取消全选" : "全选");
        all.setContentDescription((full ? "取消选择" : "选择") + (filtering ? "全部匹配会话" : "所有已加载会话"));
        ui.enable(all, idle && !matches.isEmpty());
        scope.setText(reviewing ? "点按会话可取消选择" : filtering
                ? "匹配 " + matches.size() + " 条" + (n > here ? " · 另选 " + (n - here) + " 条" : "")
                : "已加载 " + matches.size() + " 条 · 含折叠项目");
        review.setText(reviewing ? "返回列表" : "仅看已选");
        ui.enable(review, idle && n != 0);
        ui.enable(pin, idle && n > pinned);
        ui.enable(unpin, idle && pinned > 0);
        ui.enable(copy, idle && n != 0);
        ui.enable(delete, idle && n != 0);
        return reviewing ? checkedRows : page.rows();
    }

    private void copy() {
        if (selected.isEmpty()) return;
        var labels = new ArrayList<String>();
        for (var item : selected) labels.add(item.title());
        ui.copy(String.join("\n", labels));
    }

    private void pin(boolean enabled) {
        if (!active || selected.isEmpty()) return;
        submit(enabled ? ChatSession.BatchAction.PIN : ChatSession.BatchAction.UNPIN, List.copyOf(selected));
    }

    private void submit(ChatSession.BatchAction action, List<ThreadInfo> items) {
        if (pending != null || !active || state == null) return;
        int request = ++revision;
        long generation = state.selection();
        pending = action;
        redraw.run();
        var owner = new java.lang.ref.WeakReference<>(this);
        host.batch(generation, action, items, (success, text) -> {
            SidebarSelection target = owner.get();
            if (target == null || target.host.isFinishing() || target.host.isDestroyed()) return;
            if (target.revision == request) {
                target.pending = null;
                if (success) target.cancel();
                else target.redraw.run();
            }
            target.ui.toast(text);
        });
    }

    private void confirmDelete() {
        if (!active || state == null || selected.isEmpty() || confirm != null) return;
        if (!state.ready()) { ui.toast("请等待当前操作完成后再删除"); return; }
        var targets = new ArrayList<ThreadInfo>();
        for (var item : selected) {
            var task = state.tasks().get(item.id());
            if (task == null || !task.active()) targets.add(item);
        }
        if (targets.isEmpty()) { ui.toast("所选会话正在运行，暂时无法删除"); return; }
        int skipped = selected.size() - targets.size();
        var body = new StringBuilder();
        if (skipped > 0) body.append("已排除 ").append(skipped).append(" 条运行中的会话。\n\n");
        body.append("将从本应用的 Codex 历史中永久删除以下会话，桌面版也会受影响。项目文件会保留。此操作无法撤销。");
        for (var item : targets) {
            body.append("\n\n").append("「").append(item.title()).append("」");
            String folder = new File(item.cwd()).getName();
            if (!folder.isEmpty()) body.append("\n").append(folder);
            if (item.time() > 0) body.append(folder.isEmpty() ? "\n" : " · ").append(
                    android.text.format.DateFormat.format("yyyy-MM-dd HH:mm:ss", new Date(item.time() * 1000L)));
        }
        var confirmed = List.copyOf(targets);
        confirm = ui.dialog("删除 " + confirmed.size() + " 条会话？")
                .setMessage(body).setNegativeButton("取消", null)
                .setPositiveButton("删除会话", (dialog, which) -> {
                    if (!active || dialog != confirm) return;
                    submit(ChatSession.BatchAction.DELETE, confirmed);
                }).create();
        confirm.setOnDismissListener(d -> { if (confirm == d) confirm = null; });
        confirm.show();
        var button = confirm.getButton(AlertDialog.BUTTON_POSITIVE);
        button.setTextColor(ui.danger);
        button.setFilterTouchesWhenObscured(true);
    }

    /** Tri-state project control. Chat rows use the same mark as a non-interactive indicator. */
    static final class Mark extends View {
        private final ChatStyle ui;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path check = new Path();
        private int value;
        Mark(ChatStyle ui) {
            super(ui.activity);
            this.ui = ui;
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            check.moveTo(-ui.dp(5), 0);
            check.lineTo(-ui.dp(1), ui.dp(4));
            check.lineTo(ui.dp(5), -ui.dp(4));
        }
        void bind(int state) {
            value = state;
            setStateDescription(state == 2 ? "已选择" : state == 1 ? "部分选择" : "未选择");
            invalidate();
        }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName("android.widget.CheckBox");
            info.setCheckable(true);
            info.setChecked(value == 2);
        }
        @Override protected void onDraw(Canvas canvas) {
            canvas.translate(getWidth() / 2f, getHeight() / 2f);
            paint.setStrokeWidth(value == 0 ? ui.dp(3) / 2f : ui.dp(2));
            paint.setStyle(value == 0 ? Paint.Style.STROKE : Paint.Style.FILL);
            paint.setColor(value == 0 ? ui.muted : ui.accent);
            canvas.drawCircle(0, 0, ui.dp(10), paint);
            if (value != 0) {
                paint.setColor(ui.paper);
                paint.setStyle(Paint.Style.STROKE);
                if (value == 2) canvas.drawPath(check, paint);
                else canvas.drawLine(-ui.dp(5), 0, ui.dp(5), 0, paint);
            }
        }
    }
}
