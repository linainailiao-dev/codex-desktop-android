package com.ai.codex.nativechat;

import com.ai.codex.nativechat.timeline.Timeline;
import com.ai.codex.nativechat.usage.TokenUsage;

import android.graphics.Insets;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.AbsListView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import com.ai.codex.R;
import java.util.ArrayList;
import java.util.List;
import static android.view.View.GONE;
import static android.view.View.VISIBLE;

/** Phone and tablet layout built only from platform views. */
final class ChatScreen {
    record Draft(String text, List<String> files) {
        static final Draft EMPTY = new Draft("", List.of());
        boolean empty() { return text.isEmpty() && files.isEmpty(); }
        String message() {
            if (files.isEmpty()) return text;
            return text + (text.isEmpty() || text.endsWith("\n") ? "" : "\n") + String.join("\n", files);
        }
    }
    private final ArrayList<String> attachments = new ArrayList<>();
    private final ChatFileCards cards;
    private final HorizontalScrollView fileStrip;
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final LinearLayout page, bar, welcome, recent, composer, banner;
    private final TextView title, status, permissions, project, earlier, bannerText, retry, steer;
    final ModelPicker picker;
    private final ContextRing contextRing;
    private static final int RING_WIDTH = 42;
    private boolean canSteer;
    private final MessageList messages;
    private final ScrollView landing;
    private final ProgressBar progress;
    private final ImageButton history, create, attach, send, jump;
    final ImageButton menu;
    final EditText input;
    final ComposerHint predictions;
    final ChatSidebar sidebar;
    final Workbench workbench;
    private TextView signIn;
    private boolean ready, working, blocked, compact, moreTurns;
    private List<ChatSession.ThreadInfo> shortcuts = List.of();

    ChatScreen(NativeChatActivity host, ChatStyle ui) {
        this.host = host;
        this.ui = ui;
        page = ui.column();
        page.setFocusableInTouchMode(true);
        page.setBackgroundColor(ui.paper);
        bar = ui.row();
        ui.pad(bar, 6, 4, 6, 3);
        page.addView(bar, -1, -2);
        history = ui.icon(R.drawable.ic_chat_sidebar, "打开项目和历史对话", host::history);
        bar.addView(history);
        LinearLayout headings = ui.column();
        ui.pad(headings, 6, 0, 4, 0);
        headings.setOnClickListener(v -> host.history());
        headings.setOnLongClickListener(v -> host.manage(v, null));
        title = ui.label("原生 Codex", 17, ui.ink, true);
        ui.single(title);
        headings.addView(title);
        status = ui.label("正在连接…", 12, ui.muted, false);
        ui.single(status);
        headings.addView(status);
        bar.addView(headings, ui.flex());
        create = ui.icon(R.drawable.ic_chat_new_chat, "新建会话", host::newChat);
        bar.addView(create);
        menu = ui.icon(R.drawable.ic_chat_more, "更多", host::menu);
        bar.addView(menu);
        progress = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(ui.accent));
        page.addView(progress, -1, ui.dp(3));
        page.addView(new NetworkNotice(ui), -1, -2);
        retry = ui.label("", 13, ui.accent, true);
        retry.setBackgroundColor(ui.tint);
        retry.setGravity(Gravity.CENTER);
        retry.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.pad(retry, 12, 5, 12, 5);
        retry.setVisibility(GONE);
        page.addView(retry, -1, -2);
        earlier = ui.action("查看更早的消息", ui.accent, 0, () -> host.act(ChatSession::earlier));
        page.addView(earlier, -1, -2);

        FrameLayout viewport = new FrameLayout(host);
        page.addView(viewport, new LinearLayout.LayoutParams(-1, 0, 1));
        messages = new MessageList(ui, this::quote);
        messages.agentLinks(this::showAgents);
        viewport.addView(messages, -1, -1);
        jump = ui.icon(R.drawable.ic_chat_down, "回到最新消息", messages::latest);
        jump.setBackground(ui.ripple(ui.surface, 24));
        jump.setElevation(ui.dp(3));
        FrameLayout.LayoutParams jumpParams = new FrameLayout.LayoutParams(ui.dp(46), ui.dp(46),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        jumpParams.bottomMargin = ui.dp(8);
        viewport.addView(jump, jumpParams);
        jump.setVisibility(GONE);
        messages.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int state) { }
            @Override public void onScroll(AbsListView v, int first, int visible, int total) {
                jump.setVisibility(total > 0 && v.canScrollVertically(1) ? VISIBLE : GONE);
            }
        });
        landing = new ScrollView(host);
        landing.setFillViewport(true);
        welcome = ui.column();
        welcome.setGravity(Gravity.CENTER_VERTICAL);
        ui.pad(welcome, 24, 14, 24, 20);
        landing.addView(welcome, -1, -2);
        viewport.addView(landing, -1, -1);
        recent = ui.column();

        banner = ui.row();
        banner.setBackground(ui.ripple(ui.tint, 12));
        ui.pad(banner, 14, 9, 14, 9);
        bannerText = ui.label("", 14, ui.accent, true);
        bannerText.setMaxLines(3);
        banner.addView(bannerText, ui.flex());
        banner.setFocusable(true);
        banner.setOnClickListener(v -> host.banner());
        LinearLayout.LayoutParams bannerParams = new LinearLayout.LayoutParams(-1, -2);
        bannerParams.setMargins(ui.dp(14), 0, ui.dp(14), ui.dp(6));
        page.addView(banner, bannerParams);

        composer = ui.column();
        ui.pad(composer, 12, 2, 12, 0);
        project = ui.action("", ui.muted, 0, host::projectMenu);
        ui.single(project);
        project.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        ui.adorn(project, R.drawable.ic_chat_folder, true);
        composer.addView(project, -2, -2);
        LinearLayout card = ui.column();
        card.setBackground(ui.shape(ui.surface, 25, ui.line));
        ui.pad(card, 6, 4, 6, 5);
        composer.addView(card, -1, -2);
        fileStrip = new HorizontalScrollView(host);
        fileStrip.setHorizontalScrollBarEnabled(false);
        fileStrip.setVisibility(GONE);
        ui.pad(fileStrip, 4, 4, 4, 2);
        cards = new ChatFileCards(ui, path -> {
            attachments.remove(path);
            showFiles();
        });
        fileStrip.addView(cards, -2, -2);
        card.addView(fileStrip, -1, -2);
        input = new EditText(host);
        input.setBackground(null);
        input.setSaveEnabled(false);
        input.setTextSize(16);
        input.setHint("给 Codex 发送消息");
        input.setTextColor(ui.ink);
        input.setHintTextColor(ui.muted);
        input.setMaxLines(5);
        input.setMinHeight(ui.dp(46));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        predictions = new ComposerHint(host, ui, input, () -> !attachments.isEmpty());
        ui.pad(input, 12, 9, 12, 6);
        LinearLayout editor = ui.row();
        editor.addView(input, ui.flex());
        steer = ui.action("插话", ui.paper, ui.accent, host::steer);
        steer.setContentDescription("向当前任务发送插话");
        steer.setVisibility(GONE);
        editor.addView(steer, -2, -2);
        card.addView(editor, -1, -2);
        LinearLayout controls = ui.row();
        card.addView(controls, -1, -2);
        attach = ui.icon(R.drawable.ic_chat_clip, "选择文件，长按引用文件夹或应用内文件", () -> host.pick(false));
        attach.setOnLongClickListener(v -> { host.attachmentMenu(); return true; });
        controls.addView(attach);
        permissions = ui.action("默认权限", ui.ink, 0, host::permissions);
        ui.single(permissions);
        ui.pad(permissions, 4, 4, 4, 4);
        permissions.setMaxWidth(ui.dp(132));
        permissions.setCompoundDrawablePadding(ui.dp(2));
        permissions.setFilterTouchesWhenObscured(true);
        var permissionParams = new LinearLayout.LayoutParams(-2, -2);
        permissionParams.setMarginEnd(ui.dp(4));
        controls.addView(permissions, permissionParams);
        picker = new ModelPicker(host, ui, page);
        LinearLayout chooser = ui.row();
        chooser.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        chooser.addView(picker.button, -2, -2);
        LinearLayout.LayoutParams pickerRoom = ui.flex();
        controls.addView(chooser, pickerRoom);
        chooser.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol) picker.available(r - l);
        });
        contextRing = new ContextRing(ui, host::contextUsage);
        controls.addView(contextRing, ui.dp(RING_WIDTH), ui.dp(46));
        controls.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol) fitControls(r - l);
        });
        send = ui.icon(R.drawable.ic_chat_up, "发送", host::sendOrStop);
        send.setBackground(ui.ripple(ui.ink, 23));
        send.setColorFilter(ui.paper);
        controls.addView(send, ui.dp(46), ui.dp(46));
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                predictions.edited();
                sendState();
            }
        });
        input.setOnKeyListener((view, key, event) -> {
            if (predictions.enter(event)) return true;
            if (key != KeyEvent.KEYCODE_ENTER || !event.isCtrlPressed()) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                if (working && canSteer) host.steer();
                else if (!working && send.isEnabled()) host.sendOrStop();
            }
            return true;
        });
        page.addView(composer, -1, -2);
        workbench = new Workbench(host, ui, page, input, this::quote, picker::close);
        installInsets();
        // Keep the popup in this window so an open keyboard and the unsent draft stay in place.
        FrameLayout root = new FrameLayout(host);
        root.addView(workbench, -1, -1);
        root.addView(picker, -1, -1);
        sidebar = new ChatSidebar(host, ui, root);
        workbench.requestApplyInsets();
    }

    private void installInsets() {
        var window = host.getWindow();
        window.setDecorFitsSystemWindows(false);
        window.setNavigationBarContrastEnforced(false);
        if (Build.VERSION.SDK_INT < 35) {
            window.setNavigationBarColor(android.graphics.Color.TRANSPARENT);
            window.setNavigationBarDividerColor(android.graphics.Color.TRANSPARENT);
            window.setStatusBarColor(android.graphics.Color.TRANSPARENT);
        }
        if (Build.VERSION.SDK_INT >= 35)
            page.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_HIGH);
        workbench.setOnApplyWindowInsetsListener((view, frame) -> {
            Insets insets = frame.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.mandatorySystemGestures());
            int available = view.getWidth() - insets.left - insets.right;
            int inset = Math.max(0, (available - ui.dp(780)) / 2);
            page.setPadding(insets.left + inset, insets.top, insets.right + inset, 0);
            workbench.insets(insets, frame.getInsets(WindowInsets.Type.ime()).bottom);
            fitHeight();
            return frame;
        });
        page.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol) workbench.requestApplyInsets();
            fitHeight();
        });
    }

    private void showAgents(Timeline.Row row) {
        picker.close();
        workbench.openAgent(row);
    }

    void closeModelPicker() { picker.close(); }

    void backgrounded() {
        // Leave the draft and selection intact, but don't let Android restore a focused editor.
        predictions.focus(false);
        sidebar.backgrounded();
        workbench.backgrounded();
        if (!input.hasFocus()) return;
        page.requestFocus();
        var controller = page.getWindowInsetsController();
        if (controller != null) controller.hide(WindowInsets.Type.ime());
    }

    Draft draft() { return new Draft(input.getText().toString(), List.copyOf(attachments)); }

    void draft(Draft next) {
        attachments.clear();
        attachments.addAll(next.files());
        input.setText(next.text());
        input.setSelection(input.length());
        showFiles();
    }

    void addFiles(List<String> selection, boolean[] folders) {
        var files = new ArrayList<>(attachments);
        var text = new StringBuilder(input.getText());
        for (int i = 0; i < selection.size(); i++) {
            String path = selection.get(i);
            if (folders != null && i < folders.length && folders[i]) {
                if (text.length() > 0 && text.charAt(text.length() - 1) != '\n') text.append('\n');
                text.append(path).append('\n');
            } else if (!files.contains(path)) files.add(path);
        }
        var next = new Draft(text.toString(), files);
        if (files.size() > 64 || next.message().length() > 64000) {
            ui.toast("单条消息最多引用 64 个文件和 64000 个字符，请分批发送");
            return;
        }
        draft(next);
        fileStrip.post(() -> fileStrip.fullScroll(View.FOCUS_RIGHT));
    }

    private void showFiles() {
        predictions.edited();
        cards.bind(attachments);
        fileStrip.setVisibility(attachments.isEmpty() ? GONE : VISIBLE);
        sendState();
    }

    private void fitControls(int width) {
        width -= ui.dp(RING_WIDTH);
        boolean tight = width < ui.dp(334);
        permissions.setTextSize(tight ? 12 : 13);
        permissions.setMaxWidth(Math.min(ui.dp(118), Math.max(ui.dp(60), width - ui.dp(96 + 142))));
        permissionIcons(width);
        picker.fit(width);
    }

    private void permissionIcons(int width) {
        int color = permissions.getCurrentTextColor();
        var shield = host.getDrawable(R.drawable.ic_chat_shield).mutate();
        shield.setBounds(0, 0, ui.dp(17), ui.dp(17));
        shield.setTint(color);
        var arrow = host.getDrawable(R.drawable.ic_chat_chevron).mutate();
        arrow.setBounds(0, 0, ui.dp(16), ui.dp(16));
        arrow.setTint(color);
        boolean room = width >= ui.dp(382) && host.getResources().getConfiguration().fontScale <= 1.18f;
        permissions.setCompoundDrawablesRelative(room ? shield : null, null, width >= ui.dp(346) ? arrow : null, null);
    }

    private void showAccess(ChatSession.State state) {
        var access = state.access();
        var mode = access.current();
        int color = mode == ChatAccess.Mode.FULL ? ui.danger :
                mode == ChatAccess.Mode.AUTO || access.queued() != null ? ui.accent : ui.ink;
        permissions.setTextColor(color);
        set(permissions, access.applying() || access.queued() != null ? "切换中…" : mode.label);
        permissions.setContentDescription("权限模式，当前" + access.current().label
                + (access.queued() == null ? "" : "，切换到" + access.queued().label));
        permissionIcons(((View) permissions.getParent()).getWidth() - ui.dp(RING_WIDTH));
    }

    private void fitHeight() {
        int available = page.getHeight() - page.getPaddingTop() - page.getPaddingBottom();
        if (available <= 0) return;
        boolean narrow = available < ui.dp(360);
        compact = available < ui.dp(270);
        int lines = compact ? 1 : narrow ? 2 : 5;
        if (input.getMaxLines() != lines) input.setMaxLines(lines);
        if (bannerText.getMaxLines() != (narrow ? 1 : 3)) bannerText.setMaxLines(narrow ? 1 : 3);
        project.setVisibility(narrow ? GONE : VISIBLE);
        bar.setVisibility(compact ? GONE : VISIBLE);
        earlier.setVisibility(moreTurns && !compact ? VISIBLE : GONE);
    }

    private void quote(String text) {
        if (text.isBlank() || !input.isEnabled()) return;
        String lines = (input.length() == 0 ? "" : "\n") + "> " + text.strip().replace("\n", "\n> ") + "\n";
        if (input.length() + lines.length() > 64000) { ui.toast("引用太长，请选择一部分文字"); return; }
        input.append(lines);
        input.setSelection(input.length());
        input.requestFocus();
        host.getSystemService(android.view.inputmethod.InputMethodManager.class)
                .showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
    }

    private void buildWelcome(String error) {
        signIn = null;
        welcome.removeAllViews();
        ImageView mark = new ImageView(host);
        mark.setImageResource(R.drawable.ic_chat_native);
        welcome.addView(mark, ui.dp(54), ui.dp(54));
        TextView headline = ui.label(error.isEmpty() ? "今天要做什么？" : "暂时无法连接", 25, ui.ink, true);
        ui.pad(headline, 0, 16, 0, 10);
        welcome.addView(headline);
        if (!error.isEmpty()) {
            TextView detail = ui.label(error, 15, ui.muted, false);
            ui.pad(detail, 0, 0, 0, 18);
            welcome.addView(detail);
            welcome.addView(ui.action("重新连接", ui.paper, ui.ink, host::connect), -1, -2);
            welcome.addView(ui.action("打开桌面版", ui.accent, 0, host::desktop), -1, -2);
            return;
        }
        signIn = ui.action("登录或添加模型渠道", ui.accent, ui.tint, host::providers);
        welcome.addView(signIn, -1, -2);
        for (String text : List.of("梳理项目结构和启动流程", "检查最近的修改，找出潜在问题", "运行测试并分析失败原因")) {
            TextView suggestion = ui.action(text, ui.ink, 0, () -> {
                if (input.length() == 0) input.setText(text);
                else input.getText().append("\n").append(text);
                input.setSelection(input.length());
                input.requestFocus();
                host.getSystemService(android.view.inputmethod.InputMethodManager.class)
                        .showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            });
            suggestion.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            ui.pad(suggestion, 0, 6, 0, 6);
            ui.adorn(suggestion, R.drawable.ic_chat_up, true);
            welcome.addView(suggestion, -1, -2);
        }
        welcome.addView(recent, -1, -2);
    }

    private void recent(List<ChatSession.ThreadInfo> rows) {
        if (shortcuts.equals(rows)) return;
        shortcuts = rows;
        recent.removeAllViews();
        if (rows.isEmpty()) return;
        TextView label = ui.label("继续上次的工作", 13, ui.muted, true);
        ui.pad(label, 0, 20, 0, 5);
        recent.addView(label);
        for (int i = 0; i < Math.min(3, rows.size()); i++) {
            ChatSession.ThreadInfo item = rows.get(i);
            TextView button = ui.action(item.title(), ui.ink, ui.surface, () -> host.open(item));
            ui.single(button);
            button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            ui.adorn(button, item.pinned() ? R.drawable.ic_chat_pin
                    : item.branch() ? R.drawable.ic_chat_fork : R.drawable.ic_chat_history, true);
            button.setOnLongClickListener(v -> host.manage(v, item));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = ui.dp(6);
            recent.addView(button, params);
        }
    }

    private String previousError, previousThread = "";
    private ChatSession.State previous;

    private String statusLine(ChatSession.State s, String line) {
        int waiting = s.waitingCount() - (s.tasks().get(s.threadId()) == ChatWorkspace.Task.WAITING ? 1 : 0);
        if (waiting > 0) return "后台 " + waiting + " 个待确认  ·  " + line;
        return line;
    }

    void show(ChatSession.State s, String error, boolean exiting) {
        boolean failed = !error.isEmpty();
        boolean connected = !failed && s != null && !exiting;
        ChatSession.State old = previous;
        previous = connected ? s : null;
        sidebar.changed(previous);
        workbench.changed(previous);
        predictions.update(previous);
        boolean allowSteer = connected && !s.steerTurn().isEmpty();
        if (canSteer != allowSteer) {
            canSteer = allowSteer;
            sendState();
        }
        picker.changed(connected ? s : null);
        contextRing.show(connected ? s.usage() : TokenUsage.Context.EMPTY);
        if (contextRing.isEnabled() != connected) ui.enable(contextRing, connected);
        // Most running frames only contain text deltas. Refresh the controls
        // when a next-turn setting changes, otherwise leave the editor alone.
        if (connected && old != null && s.phase() == ChatSession.Phase.RUNNING && old.phase() == s.phase()
                && old.selection() == s.selection() && old.threadId().equals(s.threadId()) && old.title().equals(s.title())
                && old.prompt() == s.prompt() && old.message().equals(s.message())
                && old.access().equals(s.access()) && old.retry().equals(s.retry())
                && old.model().equals(s.model()) && old.effort().equals(s.effort())
                && old.loadingModels() == s.loadingModels() && old.fast() == s.fast()
                && old.tasks().equals(s.tasks()) && old.canNavigate() == s.canNavigate()
                && old.steerTurn().equals(s.steerTurn())) {
            if (s.prompt() == null && s.access().queued() == null) set(status, statusLine(s, s.progress()));
            messages.update(s.rows(), false);
            return;
        }
        ready = connected && s.ready();
        boolean wasWorking = working;
        working = connected && s.working();
        blocked = exiting || (s != null && s.phase() == ChatSession.Phase.STOPPING);
        if (!error.equals(previousError)) {
            buildWelcome(error);
            previousError = error;
        }
        set(title, connected && !s.title().isEmpty() ? s.title() : "原生 Codex");
        String retryText = connected ? s.retry() : "";
        set(retry, retryText);
        retry.setVisibility(retryText.isEmpty() ? GONE : VISIBLE);
        String line = exiting ? "正在安全退出…" : failed ? "连接已断开" : !connected ? "正在准备本地运行环境…"
                : s.access().applying() ? "正在确认权限模式…"
                : s.access().queued() != null ? "正在停止本轮，切换到「" + s.access().queued().label + "」后继续"
                : s.prompt() != null ? "等待你的确认"
                : s.loadingEarlier() ? "读取消息中…" :
                switch (s.phase()) {
                    case CONNECTING -> "正在连接本地后端…";
                    case OPENING -> "正在打开会话…";
                    case EDITING -> "正在更新会话…";
                    case SENDING -> s.progress().isEmpty() ? "正在发送…" : s.progress();
                    case RUNNING -> s.progress();
                    case STOPPING -> "正在停止…";
                    case READY -> "本地后端已连接";
                    case FAILED -> "连接已断开";
                };
        set(status, connected ? statusLine(s, line) : line);
        status.setTextColor(failed ? ui.danger : working ? ui.accent : ui.muted);
        progress.setVisibility(!failed && !ready ? VISIBLE : View.INVISIBLE);
        ui.enable(history, connected);
        ui.enable(create, connected && s.canNavigate());
        ui.enable(project, connected && s.canNavigate());
        ui.enable(attach, ready || allowSteer);
        ui.enable(permissions, connected && s.canChangeAccess());
        if (connected && (old == null || !s.access().equals(old.access()))) showAccess(s);
        boolean empty = !connected || (s.rows().isEmpty() && s.threadId().isEmpty() && !working);
        if (signIn != null) signIn.setVisibility(connected && !s.profiles().api() && s.account().loaded() && s.account().required()
                && !s.account().signedIn() ? VISIBLE : GONE);
        // Avoid flashing new-chat suggestions while the startup selection is still resolving.
        boolean opening = !failed && (s == null || s.phase() == ChatSession.Phase.CONNECTING
                || s.phase() == ChatSession.Phase.OPENING);
        landing.setVisibility(empty && !opening ? VISIBLE : GONE);
        messages.setVisibility(empty ? GONE : VISIBLE);
        moreTurns = connected && s.moreTurns();
        earlier.setVisibility(moreTurns && !compact ? VISIBLE : GONE);
        ui.enable(earlier, ready);
        composer.setVisibility(failed ? GONE : VISIBLE);
        if (input.isEnabled() == exiting) input.setEnabled(!exiting);
        String note = connected ? s.prompt() != null ? s.prompt().title + "   ·   查看" : s.message() : "";
        banner.setVisibility(note.isEmpty() ? GONE : VISIBLE);
        set(bannerText, note);
        if (connected) {
            if (empty && !opening) recent(s.history());
            boolean reset = old == null || old.selection() != s.selection() || !s.threadId().equals(previousThread)
                    || old.loadingEarlier() && !s.loadingEarlier() && old.rows().isEmpty();
            messages.update(s.rows(), reset);
            previousThread = s.threadId();
            set(project, s.projectName());
            project.setContentDescription("选择项目   " + s.cwd());
        }
        if (wasWorking != working) {
            send.setImageResource(working ? R.drawable.ic_chat_stop : R.drawable.ic_chat_up);
            send.setContentDescription(working ? "停止生成" : "发送");
        }
        sendState();
    }

    private void set(TextView label, String text) {
        if (!text.contentEquals(label.getText())) label.setText(text);
    }

    private void sendState() {
        boolean typed = !attachments.isEmpty() || !input.getText().toString().isBlank();
        steer.setVisibility(canSteer && typed ? VISIBLE : GONE);
        ui.enable(send, !blocked && (working || (ready && typed)));
    }
}
