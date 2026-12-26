package com.ai.codex.nativechat;

import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import androidx.drawerlayout.widget.DrawerLayout;
import com.ai.codex.R;
import java.io.File;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** A single activity and input connection. Sliding the drawer never recreates the chat. */
final class ChatSidebar {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final DrawerLayout drawer;
    private final LinearLayout panel, head, find, actions, footer;
    private final SidebarSelection selection;
    private Bundle restore;
    private boolean hideHeader, hideActions;
    private final EditText search;
    private final ListView list;
    private final TextView create, profile, detail, quotaText;
    private final LinearLayout add, quota;
    private final ImageButton clear;
    private final Rows rows = new Rows();
    private final Set<String> expanded = new HashSet<>();
    private final Set<String> collapsedMatches = new HashSet<>();
    private int beforeReview, reviewOffset;
    private SidebarRows.Page page;
    private ChatSession.State state;
    private boolean dirty = true, compact;
    private Runnable removeBack;

    ChatSidebar(NativeChatActivity host, ChatStyle ui, View content) {
        this.host = host;
        this.ui = ui;
        selection = new SidebarSelection(host, ui, this::selectionChanged);
        drawer = new DrawerLayout(host) {
            @Override public boolean onKeyUp(int code, android.view.KeyEvent event) {
                if (code == android.view.KeyEvent.KEYCODE_BACK && selection.active() && visible()) {
                    if (!event.isCanceled()) back();
                    return true;
                }
                return super.onKeyUp(code, event);
            }
        };
        drawer.addView(content, new DrawerLayout.LayoutParams(-1, -1));
        drawer.setDrawerTitle(Gravity.START, "项目和历史对话");
        drawer.setScrimColor(0x66000000);
        drawer.setDrawerElevation(ui.dp(8));
        panel = ui.column();
        panel.setFocusableInTouchMode(true);
        panel.setBackgroundColor(ui.paper);
        drawer.addView(panel, new DrawerLayout.LayoutParams(ui.dp(366), -1, Gravity.START));
        head = ui.row();
        TextView title = ui.label("Codex", 20, ui.ink, true);
        ui.pad(title, 10, 0, 0, 0);
        head.addView(title, ui.flex());
        var multi = ui.action("多选", ui.accent, 0, () -> select(null));
        multi.setContentDescription("多选会话");
        head.addView(multi);
        head.addView(ui.icon(R.drawable.ic_chat_refresh, "刷新项目和历史对话", () -> host.act(s -> {
            s.history(false);
            s.catalog.fetch(false);
            s.account.readQuota(true);
        })));
        head.addView(ui.icon(R.drawable.ic_chat_sidebar, "收起侧边栏", this::close));
        panel.addView(head, -1, ui.dp(54));

        panel.addView(selection.header, -1, ui.dp(54));
        find = ui.row();
        find.setBackground(ui.shape(ui.surface, 16, 0));
        ui.pad(find, 14, 0, 2, 0);
        search = new EditText(host);
        search.setHint("搜索项目和历史对话");
        search.setContentDescription("搜索项目和历史对话");
        search.setTextSize(15);
        search.setSingleLine();
        search.setFilters(new InputFilter[]{new InputFilter.LengthFilter(160)});
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        search.setTextColor(ui.ink);
        search.setHintTextColor(ui.muted);
        search.setBackground(null);
        ui.adorn(search, R.drawable.ic_chat_search, true);
        find.addView(search, ui.flex());
        clear = ui.icon(R.drawable.ic_chat_close, "清空搜索", () -> search.setText(""));
        clear.setVisibility(View.GONE);
        find.addView(clear);
        panel.addView(find, -1, ui.dp(46));
        create = ui.action("新建对话", ui.ink, 0, () -> { close(); host.newChat(); });
        create.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        ui.adorn(create, R.drawable.ic_chat_new_chat, true);
        actions = ui.row();
        actions.addView(create, ui.flex());
        ui.single(create);
        // Align the whole icon/label pair at the end, keeping the entire half-row tappable.
        add = ui.row();
        add.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        add.setMinimumHeight(ui.dp(46));
        ui.pad(add, 12, 4, 12, 4);
        add.setBackground(ui.ripple(0, 16));
        add.setFocusable(true);
        add.setOnClickListener(v -> { close(); host.addProject(); });
        TextView addLabel = ui.label("添加项目", 14, ui.accent, true);
        ui.single(addLabel);
        ui.adorn(addLabel, R.drawable.ic_chat_plus, true);
        add.addView(addLabel, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actions.addView(add, ui.flex());
        panel.addView(actions, -1, ui.dp(52));
        panel.addView(selection.info, -1, -2);
        View separator = new View(host);
        separator.setBackgroundColor(ui.line);
        panel.addView(separator, -1, ui.dp(1));

        list = new ListView(host);
        list.setDivider(new android.graphics.drawable.ColorDrawable(0));
        list.setDividerHeight(ui.dp(4));
        list.setClipToPadding(false);
        ui.pad(list, 0, 0, 0, 10);
        list.setSelector(android.R.color.transparent);
        list.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        list.setAdapter(rows);
        panel.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        View line = new View(host);
        line.setBackgroundColor(ui.line);
        panel.addView(line, -1, ui.dp(1));
        quota = ui.row();
        quota.setMinimumHeight(ui.dp(44));
        ui.pad(quota, 10, 5, 6, 5);
        quota.setBackground(ui.ripple(0, 13));
        quota.setOnClickListener(v -> host.quota());
        quota.setFocusable(true);
        quota.addView(ui.label("剩余额度", 13, ui.muted, true));
        quotaText = ui.label("", 12, ui.ink, true);
        ui.single(quotaText);
        quotaText.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        ui.pad(quotaText, 6, 0, 4, 0);
        quota.addView(quotaText, ui.flex());
        var arrow = new android.widget.ImageView(host);
        arrow.setImageResource(R.drawable.ic_chat_chevron);
        arrow.setColorFilter(ui.muted);
        arrow.setRotation(-90);
        quota.addView(arrow, ui.dp(17), ui.dp(17));
        quota.setVisibility(View.GONE);
        panel.addView(quota, -1, -2);
        footer = ui.row();
        footer.setBackground(ui.ripple(0, 16));
        footer.setOnClickListener(v -> { close(); host.providers(); });
        footer.setFocusable(true);
        footer.setContentDescription("模型与供应商");
        var avatar = ui.icon(R.drawable.ic_chat_profile, "账号", () -> footer.performClick());
        avatar.setBackground(ui.ripple(ui.tint, 24));
        avatar.setColorFilter(ui.accent);
        footer.addView(avatar, ui.dp(42), ui.dp(42));
        LinearLayout who = ui.column();
        ui.pad(who, 10, 0, 6, 0);
        profile = ui.label("登录 Codex", 15, ui.ink, true);
        detail = ui.label("模型与供应商", 12, ui.muted, false);
        ui.single(profile);
        ui.single(detail);
        who.addView(profile);
        who.addView(detail);
        footer.addView(who, ui.flex());
        footer.addView(ui.icon(R.drawable.ic_chat_settings, "设置", () -> { close(); host.settings(); }));
        panel.addView(footer, -1, ui.dp(67));
        panel.addView(selection.tools, -1, -2);
        panel.setOnApplyWindowInsetsListener((view, window) -> {
            Insets insets = window.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
            view.setPadding(insets.left + ui.dp(12), insets.top, ui.dp(12), insets.bottom);
            int height = view.getHeight() - insets.top - insets.bottom;
            boolean typing = window.isVisible(WindowInsets.Type.ime());
            hideHeader = typing && height < ui.dp(300);
            hideActions = typing && height < ui.dp(400);
            compact = height < ui.dp(415);
            chrome();
            return window;
        });
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { }
            public void afterTextChanged(Editable s) {
                clear.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
                collapsedMatches.clear();
                rebuild();
                list.setSelection(0);
            }
        });
        search.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            hideIme();
            return true;
        });
        drawer.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            @Override public void onDrawerSlide(View view, float offset) {
                if (view == panel && offset > 0 && dirty) rebuild();
            }
            @Override public void onDrawerOpened(View view) {
                if (view != panel) return;
                if (dirty) rebuild();
                host.act(s -> s.account.readQuota(false));
                panel.requestApplyInsets();
                if (Build.VERSION.SDK_INT >= 33 && removeBack == null) {
                    android.window.OnBackInvokedDispatcher dispatcher = host.getOnBackInvokedDispatcher();
                    android.window.OnBackInvokedCallback callback = ChatSidebar.this::back;
                    dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
                    removeBack = () -> dispatcher.unregisterOnBackInvokedCallback(callback);
                }
            }
            @Override public void onDrawerClosed(View view) {
                if (view != panel) return;
                release();
                if (search.hasFocus()) hideIme();
            }
        });
        host.setContentView(drawer);
    }

    void release() {
        if (removeBack != null) removeBack.run();
        removeBack = null;
        if (selection.active()) {
            selection.reset();
            dirty = true;
            chrome();
        }
    }

    private void chrome() {
        boolean multi = selection.active();
        head.setVisibility(multi || hideHeader ? View.GONE : View.VISIBLE);
        selection.header.setVisibility(multi && !hideHeader ? View.VISIBLE : View.GONE);
        find.setVisibility(selection.reviewing() ? View.GONE : View.VISIBLE);
        actions.setVisibility(multi || hideActions ? View.GONE : View.VISIBLE);
        selection.info.setVisibility(multi && !hideActions ? View.VISIBLE : View.GONE);
        footer.setVisibility(multi || hideActions ? View.GONE : View.VISIBLE);
        selection.tools.setVisibility(multi && !hideActions ? View.VISIBLE : View.GONE);
        showQuota();
    }

    private void selectionChanged() {
        if (search.hasFocus()) hideIme();
        boolean wasReview = find.getVisibility() == View.GONE;
        if (!wasReview && selection.reviewing()) {
            beforeReview = list.getFirstVisiblePosition();
            reviewOffset = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
        }
        if (!dirty && page != null && selection.active() && selection.header.getVisibility() == View.VISIBLE
                && wasReview == selection.reviewing()) {
            // Toggling a checkbox does not change the project grouping or the search results.
            rows.items = selection.bind(state, page, !wasReview && !search.getText().toString().isBlank());
            rows.notifyDataSetChanged();
        } else rebuild();
        chrome();
        if (!wasReview && selection.reviewing()) list.setSelection(0);
        else if (wasReview && !selection.reviewing()) list.setSelectionFromTop(
                Math.max(0, Math.min(beforeReview, rows.getCount() - 1)), reviewOffset);
    }

    void select(ChatSession.ThreadInfo item) {
        if (state == null || selection.active()) return;
        if (!visible()) {
            if (search.length() > 0) search.setText("");
            open();
        }
        if (item != null && !item.pinned()) {
            for (var row : SidebarRows.page(state, "", expanded).matching()) {
                if (row.thread().id().equals(item.id()) && row.project() != null) expanded.add(row.project().id());
            }
        }
        selection.start(item == null ? List.of() : List.of(item.id()), false);
        selectionChanged();
        if (item != null) {
            for (int i = 0; i < rows.items.size(); i++) {
                var thread = rows.items.get(i).thread();
                if (thread != null && item.id().equals(thread.id())) {
                    if (i < list.getFirstVisiblePosition() || i > list.getLastVisiblePosition())
                        list.setSelection(Math.max(0, i - 1));
                    break;
                }
            }
        }
    }

    void back() {
        if (selection.active()) selection.cancel();
        else close();
    }

    void save(Bundle out) {
        if (!selection.active()) return;
        var saved = new Bundle();
        saved.putStringArrayList("ids", selection.snapshot());
        saved.putStringArrayList("projects", new java.util.ArrayList<>(expanded));
        saved.putStringArrayList("collapsed", new java.util.ArrayList<>(collapsedMatches));
        saved.putString("search", search.getText().toString());
        saved.putBoolean("review", selection.reviewing());
        out.putBundle("sidebar-selection", saved);
    }

    void restore(Bundle saved) {
        restore = saved.getBundle("sidebar-selection");
    }

    private void hideIme() {
        host.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(panel.getWindowToken(), 0);
        panel.requestFocus();
    }

    void backgrounded() {
        if (search.hasFocus()) hideIme();
    }

    void open() {
        if (state == null) return;
        hideIme();
        if (restore != null) {
            var ids = restore.getStringArrayList("ids");
            var projects = restore.getStringArrayList("projects");
            if (projects != null) { expanded.clear(); expanded.addAll(projects); }
            search.setText(restore.getString("search", ""));
            var folded = restore.getStringArrayList("collapsed");
            if (folded != null) collapsedMatches.addAll(folded);
            if (ids != null) selection.start(ids, restore.getBoolean("review"));
            restore = null;
            selectionChanged();
        }
        if (dirty) rebuild();
        drawer.openDrawer(panel);
    }

    void close() {
        if (search.hasFocus()) hideIme();
        drawer.closeDrawer(panel);
    }

    boolean visible() { return drawer.isDrawerVisible(panel); }

    private void showQuota() {
        boolean show = !selection.active() && !compact && state != null && (state.account().signedIn() || state.account().quota().gateway() != null);
        quota.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        var account = state.account();
        String summary = QuotaDialog.summary(account);
        quotaText.setText(summary);
        quotaText.setTextColor(account.quota().blocked() ? ui.danger : ui.ink);
        quota.setContentDescription("剩余额度，" + summary + "，查看详情和重置时间");
    }

    void changed(ChatSession.State next) {
        ChatSession.State old = state;
        state = next;
        if (next == null || next.phase() == ChatSession.Phase.CONNECTING) {
            state = null;
            selection.reset();
            chrome();
            drawer.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, Gravity.START);
            page = null;
            rows.items = List.of();
            rows.notifyDataSetChanged();
            dirty = true;
            return;
        }
        if (old == null) drawer.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, Gravity.START);
        if (old == null || !old.account().equals(next.account()) || !old.profiles().equals(next.profiles())) {
            var account = next.account();
            var active = next.profiles().active();
            profile.setText(active.primary() ? account.title() : active.label());
            detail.setText(active.api() ? active.type() + "  ·  模型" : account.login() != null ? "继续登录" : account.planName().isEmpty() ?
                    "模型与供应商" : account.planName() + "  ·  模型");
            showQuota();
            if (visible() && (account.signedIn() || active.sub2api()) && (old == null
                    || !old.profiles().active().id().equals(active.id())
                    || account.signedIn() && !old.account().signedIn()
                    || !old.account().email().equals(account.email()) || !old.account().workspace().equals(account.workspace())))
                host.act(s -> s.account.readQuota(false));
        }
        if (old != null && visible() && !next.message().isEmpty() && !next.message().equals(old.message()))
            ui.toast(next.message());
        if (old != null && next.history() == old.history() && next.projects().equals(old.projects())
                && next.loadingHistory() == old.loadingHistory() && next.moreHistory() == old.moreHistory()
                && next.threadId().equals(old.threadId()) && next.projectId().equals(old.projectId())
                && next.tasks().equals(old.tasks()) && next.canNavigate() == old.canNavigate()
                && (!selection.active() || next.ready() == old.ready())) return;
        ui.enable(create, next.canNavigate());
        ui.enable(add, next.canNavigate() && !next.projects().loading());
        if (old == null || !old.projectId().equals(next.projectId())) {
            if (!next.projectId().isEmpty()) expanded.add(next.projectId());
        }
        dirty = true;
        if (visible()) rebuild();
    }

    private void rebuild() {
        if (state == null) return;
        boolean review = selection.reviewing();
        String query = review ? "" : search.getText().toString();
        page = SidebarRows.page(state, query, expanded, collapsedMatches);
        rows.items = selection.bind(state, page, !query.isBlank());
        if (review && !selection.reviewing()) {
            // The last selected chat can disappear while the history is refreshed.
            chrome();
            query = search.getText().toString();
            page = SidebarRows.page(state, query, expanded, collapsedMatches);
            rows.items = selection.bind(state, page, !query.isBlank());
        }
        rows.notifyDataSetChanged();
        dirty = false;
    }

    private final class Rows extends BaseAdapter {
        private List<SidebarRows.Row> items = List.of();
        @Override public int getCount() { return items.size(); }
        @Override public SidebarRows.Row getItem(int pos) { return items.get(pos); }
        @Override public long getItemId(int pos) { return pos; }
        @Override public int getViewTypeCount() { return SidebarRows.Kind.values().length; }
        @Override public int getItemViewType(int position) { return getItem(position).kind().ordinal(); }

        @Override public View getView(int position, View convert, ViewGroup parent) {
            var item = getItem(position);
            return switch (item.kind()) {
                case CHAT -> chat(item, convert);
                case PROJECT -> project(item.project(), convert);
                case MORE_CHATS -> ui.action(item.label(), ui.accent, 0, () -> host.act(s -> s.history(true)));
                case MORE_PROJECTS -> ui.action(item.label(), ui.accent, 0,
                        () -> host.act(s -> s.catalog.fetch(s.catalog.state().error().isEmpty())));
                default -> {
                    boolean header = item.kind() == SidebarRows.Kind.HEADER;
                    TextView text = ui.label(item.label(), 13, ui.muted, header);
                    if (header) text.setAccessibilityHeading(true);
                    ui.pad(text, 10, header ? 14 : 7, 10, header ? 4 : 9);
                    yield text;
                }
            };
        }

        private View project(ProjectCatalog.Project item, View convert) {
            LinearLayout row;
            if (convert instanceof LinearLayout old) row = old;
            else {
                row = ui.row();
                row.addView(ui.icon(R.drawable.ic_chat_chevron, "", () -> { }), ui.dp(38), ui.dp(48));
                TextView label = ui.label("", 15, ui.ink, true);
                ui.single(label);
                ui.adorn(label, R.drawable.ic_chat_folder, true);
                row.addView(label, ui.flex());
                row.addView(ui.icon(R.drawable.ic_chat_new_chat, "", () -> { }));
                var mark = new SidebarSelection.Mark(ui);
                mark.setBackground(ui.ripple(0, 24));
                mark.setFocusable(true);
                row.addView(mark, ui.dp(46), ui.dp(48));
                row.setFocusable(true);
            }
            boolean active = item.id().equals(state.projectId());
            boolean filtering = !search.getText().toString().isBlank();
            boolean showing = filtering ? !collapsedMatches.contains(item.id()) : expanded.contains(item.id());
            boolean running = false;
            if (!showing) for (var chat : state.history()) {
                var task = state.tasks().get(chat.id());
                if (chat.pinned() || task == null || !task.active()) continue;
                if (chat.projectId().isEmpty() ? item.roots().contains(chat.cwd()) : item.id().equals(chat.projectId())) {
                    running = true;
                    break;
                }
            }
            row.setBackground(ui.ripple(0, 12));
            ImageButton arrow = (ImageButton) row.getChildAt(0);
            arrow.setRotation(showing ? 0 : -90);
            arrow.setContentDescription((showing ? "收起 " : "展开 ") + item.name());
            arrow.setOnClickListener(v -> row.performClick());
            row.setOnClickListener(v -> {
                if (filtering && selection.active()) {
                    if (!collapsedMatches.add(item.id())) collapsedMatches.remove(item.id());
                } else if (filtering) { search.setText(""); expanded.add(item.id()); }
                else if (!expanded.add(item.id())) expanded.remove(item.id());
                rebuild();
            });
            row.setOnLongClickListener(v -> {
                if (selection.active()) selection.group(item.id());
                else host.projectDetails(item);
                return true;
            });
            TextView label = (TextView) row.getChildAt(1);
            label.setText(item.name());
            label.setTextColor(active || running ? ui.accent : ui.ink);
            label.setContentDescription(item.name() + (running ? "，有任务运行中" : ""));
            ui.adorn(label, R.drawable.ic_chat_folder, true);
            View start = row.getChildAt(2);
            start.setVisibility(selection.active() ? View.GONE : View.VISIBLE);
            var mark = (SidebarSelection.Mark) row.getChildAt(3);
            mark.setVisibility(selection.active() ? View.VISIBLE : View.GONE);
            if (selection.active()) {
                int status = selection.groupState(item.id());
                mark.bind(Math.max(status, 0));
                mark.setContentDescription((status == 2 ? "取消选择" : "全选") + item.name() + "下的匹配会话");
                mark.setOnClickListener(v -> selection.group(item.id()));
                ui.enable(mark, status >= 0);
            }
            ui.enable(start, state.canNavigate());
            start.setContentDescription("在 " + item.name() + " 中新建对话");
            start.setOnClickListener(v -> { close(); host.useProject(item); });
            return row;
        }

        private View chat(SidebarRows.Row item, View convert) {
            ChatRow row = convert instanceof ChatRow old ? old : new ChatRow();
            row.bind(item);
            return row;
        }
    }

    private final class ChatRow extends LinearLayout {
        final TextView title = ui.label("", 15, ui.ink, false);
        final TextView subtitle = ui.label("", 12, ui.muted, false);
        final android.graphics.Paint rail = new android.graphics.Paint();
        final SidebarSelection.Mark mark = new SidebarSelection.Mark(ui);
        boolean nested;

        ChatRow() {
            super(host);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setFocusable(true);
            setWillNotDraw(false);
            rail.setColor(ui.line);
            rail.setStrokeWidth(Math.max(1, ui.dp(1)));
            ui.single(title);
            ui.single(subtitle);
            ui.pad(subtitle, 0, 3, 0, 0);
            mark.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(mark, ui.dp(38), ui.dp(32));
            var labels = ui.column();
            labels.addView(title, -1, -2);
            labels.addView(subtitle, -1, -2);
            addView(labels, ui.flex());
        }

        @Override protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            if (nested) canvas.drawLine(ui.dp(19), 0, ui.dp(19), getHeight(), rail);
        }

        void bind(SidebarRows.Row item) {
            var chat = item.thread();
            boolean current = state.threadId().equals(chat.id());
            var task = state.tasks().get(chat.id());
            boolean active = task != null && task.active();
            boolean multi = selection.active();
            boolean highlight = multi ? selection.checked(chat.id()) : current;
            nested = !multi && item.nested();
            mark.setVisibility(multi ? VISIBLE : GONE);
            if (multi) mark.bind(highlight ? 2 : 0);
            setMinimumHeight(multi ? ui.dp(48) : 0);
            setBackground(new android.graphics.drawable.InsetDrawable(
                    ui.ripple(highlight ? ui.tint : 0, 12), nested ? ui.dp(28) : 0, 0, 0, 0));
            ui.pad(this, multi ? 0 : nested ? 40 : 11, 9, 11, 9);
            title.setText(chat.title());
            title.setTextColor(highlight || active ? ui.accent : ui.ink);
            if (chat.pinned()) ui.adorn(title, R.drawable.ic_chat_pin, true);
            else title.setCompoundDrawablesRelative(null, null, null, null);
            var parts = new java.util.ArrayList<String>();
            if (task != null) parts.add(task.label);
            subtitle.setTextColor(task == ChatWorkspace.Task.FAILED ? ui.danger : task == null ? ui.muted : ui.accent);
            if (chat.branch()) parts.add("分支");
            if (chat.time() > 0) parts.add(android.text.format.DateFormat.format("MM-dd HH:mm",
                    new Date(chat.time() * 1000L)).toString());
            String path = item.project() == null ? new File(chat.cwd()).getName() : item.project().name();
            if (!nested && !path.isEmpty()) parts.add(path);
            String details = String.join("  ·  ", parts);
            subtitle.setText(details);
            subtitle.setVisibility(details.isEmpty() ? GONE : VISIBLE);
            setContentDescription((chat.pinned() ? "已置顶，" : "") + chat.title() + "，" + details
                    + (multi ? "" : "，长按管理"));
            setStateDescription(multi ? highlight ? "已选择" : "未选择" : null);
            setSelected(highlight);
            setOnClickListener(v -> {
                if (selection.active()) { selection.chat(chat.id()); return; }
                if (state == null || !state.canNavigate()) ui.toast("正在处理请求，请稍后再切换");
                else { close(); host.open(chat); }
            });
            setOnLongClickListener(v -> selection.active() ? performClick() : host.manage(v, chat));
        }

        @Override public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            if (selection.active()) {
                info.setClassName("android.widget.CheckBox");
                info.setCheckable(true);
                info.setChecked(isSelected());
            }
        }
    }
}
