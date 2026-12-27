package com.ai.codex.nativechat;

import com.ai.codex.nativechat.files.ChatFiles;
import com.ai.codex.nativechat.files.ViewerSource;
import com.ai.codex.nativechat.files.ViewerSyntax;
import com.ai.codex.nativechat.timeline.Timeline;

import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import com.ai.codex.R;
import io.github.rosemoe.sora.event.LayoutStateChangeEvent;
import io.github.rosemoe.sora.event.PublishSearchResultEvent;
import io.github.rosemoe.sora.lang.styling.Styles;
import io.github.rosemoe.sora.lang.styling.line.LineStyles;
import io.github.rosemoe.sora.lang.styling.color.ConstColor;
import io.github.rosemoe.sora.lang.styling.line.LineBackground;
import io.github.rosemoe.sora.lang.styling.line.LineGutterBackground;
import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.EditorSearcher;
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme;
import io.github.rosemoe.sora.widget.schemes.SchemeDarcula;
import io.github.rosemoe.sora.widget.schemes.SchemeGitHub;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import static io.github.rosemoe.sora.widget.schemes.EditorColorScheme.*;

/** Sora is created only after a file has been requested. This panel never opens a write descriptor. */
final class FilePanel {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final LinearLayout panel, bar, jumpBar, findBar;
    private final ProjectBrowser browser;
    private final FrameLayout viewport;
    private final ScrollView home;
    private final TextView name, meta, jump, note, matches;
    private final ImageButton back, search, menu, previous, next;
    private final EditText term;
    private final ChatFileCards recent;
    private final TextView empty;
    private final java.util.concurrent.ExecutorService io =
            Executors.newSingleThreadExecutor(r -> new Thread(r, "source-reader"));
    private final Runnable position = this::align;
    private final Runnable refreshDirectory = this::refreshDirectory;
    private final Runnable query = this::search;
    private ChatSession.State state;
    private List<Timeline.Row> displayed;
    private Future<?> read;
    private CodeEditor editor;
    private ViewerSource document;
    private String path = "", restoredPath = "", restoredThread = "", problem = "";
    private List<ChatFiles.Spot> targets = List.of();
    private int revision, selected, pendingLine, restoredLine, markStart, markEnd;
    private boolean active, released, busy, wrap, conversation;

    FilePanel(NativeChatActivity host, ChatStyle ui) {
        this.host = host;
        this.ui = ui;
        panel = ui.column();
        panel.setBackgroundColor(ui.paper);
        panel.setFocusableInTouchMode(true);
        bar = ui.row();
        ui.pad(bar, 4, 1, 5, 1);
        back = ui.icon(R.drawable.ic_chat_back, "返回文件列表", this::back);
        bar.addView(back);
        var titles = ui.column();
        titles.setOnClickListener(v -> { if (document != null) goToLine(); });
        name = ui.label("文件", 16, ui.ink, true);
        meta = ui.label("", 12, ui.muted, false);
        ui.single(name);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        ui.single(meta);
        titles.addView(name);
        titles.addView(meta);
        bar.addView(titles, ui.flex());
        bar.addView(ui.icon(R.drawable.ic_chat_folder, "在项目目录中定位", this::locate));
        search = ui.icon(R.drawable.ic_chat_search, "搜索文件内容", this::showSearch);
        menu = ui.icon(R.drawable.ic_chat_more, "文件菜单", this::menu);
        bar.addView(search);
        bar.addView(menu);
        panel.addView(bar, -1, ui.dp(54));

        jumpBar = ui.row();
        jumpBar.setBackgroundColor(ui.tint);
        jump = ui.action("", ui.accent, 0, () -> jump(selected));
        ui.single(jump);
        jump.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        jumpBar.addView(jump, ui.flex());
        previous = ui.icon(R.drawable.ic_chat_up, "上一处改动", () -> jump(selected - 1));
        next = ui.icon(R.drawable.ic_chat_down, "下一处改动", () -> jump(selected + 1));
        jumpBar.addView(previous);
        jumpBar.addView(next);
        panel.addView(jumpBar, -1, ui.dp(42));

        findBar = ui.row();
        findBar.setBackgroundColor(ui.surface);
        term = new EditText(host);
        term.setTextSize(14);
        term.setBackground(null);
        term.setTextColor(ui.ink);
        term.setHintTextColor(ui.muted);
        term.setHint("搜索文件内容");
        term.setSaveEnabled(false);
        term.setSingleLine();
        term.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        term.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        ui.pad(term, 14, 0, 4, 0);
        term.setOnEditorActionListener((v, action, key) -> { hideInput(); navigate(true); return true; });
        term.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { }
            public void afterTextChanged(Editable s) {
                term.removeCallbacks(query);
                if (findBar.getVisibility() == View.VISIBLE) term.postDelayed(query, 180);
            }
        });
        findBar.addView(term, ui.flex());
        matches = ui.numeric("", 12, ui.muted);
        findBar.addView(matches);
        findBar.addView(ui.icon(R.drawable.ic_chat_up, "上一个匹配", () -> navigate(false)));
        findBar.addView(ui.icon(R.drawable.ic_chat_down, "下一个匹配", () -> navigate(true)));
        findBar.addView(ui.icon(R.drawable.ic_chat_close, "结束查找", this::closeSearch));
        findBar.setVisibility(View.GONE);
        panel.addView(findBar, -1, ui.dp(45));
        ui.divider(panel, 0);

        viewport = new FrameLayout(host);
        panel.addView(viewport, new LinearLayout.LayoutParams(-1, 0, 1));
        browser = new ProjectBrowser(host, ui, io, () -> {
            conversation = true;
            render();
        });
        viewport.addView(browser, -1, -1);
        home = new ScrollView(host);
        var list = ui.column();
        ui.pad(list, 14, 14, 14, 12);
        recent = new ChatFileCards(ui, null);
        list.addView(recent, -1, -2);
        empty = ui.label("会话里的文件和代码改动会显示在这里", 14, ui.muted, false);
        ui.pad(empty, 4, 10, 0, 8);
        list.addView(empty);
        home.addView(list, -1, -2);
        viewport.addView(home, -1, -1);
        note = ui.label("", 14, ui.muted, false);
        note.setGravity(Gravity.CENTER);
        ui.pad(note, 16, 8, 16, 8);
        viewport.addView(note, -1, -1);
        render();
    }

    View view() { return panel; }

    private void locate() {
        if (path.isEmpty()) { host.pickSource(); return; }
        conversation = false;
        if (!browser.locate(path)) ui.toast("文件位于当前项目之外");
        showList();
    }

    private CodeEditor createEditor() {
        var code = new CodeEditor(host);
        code.setEditable(false);
        code.setSoftKeyboardEnabled(false);
        code.setUndoEnabled(false);
        code.setLineNumberEnabled(true);
        code.setPinLineNumber(true);
        code.setScalable(true);
        code.setCursorAnimationEnabled(false);
        code.setHighlightCurrentLine(false);
        code.setHighlightCurrentBlock(false);
        code.setTextSize(14f);
        code.setLineSpacing(ui.dp(3), 1f);
        code.setTabWidth(4);
        code.setDividerMargin(ui.dp(9));
        code.setEdgeEffectColor(ui.accent);
        code.setSaveEnabled(false);
        code.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        EditorColorScheme palette = ui.dark ? new SchemeDarcula() : new SchemeGitHub();
        palette.setColor(WHOLE_BACKGROUND, ui.paper);
        palette.setColor(TEXT_NORMAL, ui.ink);
        palette.setColor(LINE_NUMBER_BACKGROUND, ui.surface);
        palette.setColor(LINE_NUMBER, ui.muted);
        palette.setColor(LINE_DIVIDER, ui.line);
        palette.setColor(LINE_NUMBER_CURRENT, ui.accent);
        ViewerSyntax.palette(palette, ui.dark);
        palette.setColor(MATCHED_TEXT_BACKGROUND, ui.dark ? 0xff735122 : 0xffffe5a5);
        code.setColorScheme(palette);
        code.subscribeEvent(LayoutStateChangeEvent.class, (event, unsubscribe) -> {
            busy = event.isLayoutBusy();
            if (!busy) schedulePosition();
        });
        code.getSearcher().setCyclicJumping(true);
        code.subscribeEvent(PublishSearchResultEvent.class, (event, unsubscribe) -> {
            if (editor == code && !released && code.getSearcher().hasQuery()
                    && findBar.getVisibility() == View.VISIBLE) navigate(true);
        });
        code.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t != ob - ot || r - l != or - ol) schedulePosition();
        });
        code.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) pendingLine = 0;
            return false;
        });
        viewport.addView(code, 0, new FrameLayout.LayoutParams(-1, -1));
        return code;
    }

    void active(boolean shown) {
        if (active == shown) return;
        active = shown;
        if (shown) { render(); schedulePosition(); }
        else {
            browser.active(false);
            if (term.hasFocus()) hideInput();
        }
    }

    void changed(ChatSession.State nextState) {
        if (nextState == null || nextState.phase() == ChatSession.Phase.CONNECTING
                || nextState.phase() == ChatSession.Phase.OPENING) return;
        var old = state;
        state = nextState;
        if (old == null || !old.cwd().equals(state.cwd()) || !old.projectId().equals(state.projectId())
                || !old.threadId().isEmpty() && !old.threadId().equals(state.threadId())) {
            panel.removeCallbacks(refreshDirectory);
            displayed = null;
            conversation = false;
            recent.bind(ChatFiles.NONE);
            home.scrollTo(0, 0);
            browser.project(state.cwd());
            if (!path.isEmpty()) showList();
            else render();
        } else if (active && !conversation && path.isEmpty()) {
            if (old.working() && !state.working()) {
                panel.removeCallbacks(refreshDirectory);
                browser.refresh();
            } else if (old.rows() != state.rows()) {
                // Check just the tail, without re-enumerating directories for token deltas.
                int size = state.rows().size();
                for (int i = size - 1; i >= Math.max(0, size - 10); i--) {
                    var row = state.rows().get(i);
                    if (i < old.rows().size() && old.rows().get(i) == row) continue;
                    if (!row.streaming() && row.tool() && !row.files().paths().isEmpty()) {
                        panel.removeCallbacks(refreshDirectory);
                        panel.postDelayed(refreshDirectory, 180);
                        break;
                    }
                }
            }
        }
        if (!restoredPath.isEmpty() && (restoredThread.isEmpty() || !state.threadId().isEmpty())) {
            if (restoredThread.equals(state.threadId())) {
                var spots = new ArrayList<ChatFiles.Spot>();
                if (restoredLine > 0) spots.add(new ChatFiles.Spot(restoredLine, restoredLine, "", 0));
                open(restoredPath, spots);
            }
            restoredPath = restoredThread = "";
        }
        if (active && conversation && path.isEmpty()) refreshList();
    }

    private void refreshDirectory() { browser.refresh(); }

    private void refreshList() {
        var rows = state == null ? List.<Timeline.Row>of() : state.rows();
        if (rows == displayed) return;
        var previous = displayed;
        displayed = rows;
        if (com.ai.codex.nativechat.collections.VersionedList.samePrefix(previous, rows)) {
            int last = rows.size() - 1;
            if (previous.get(last).files().equals(rows.get(last).files())) return;
        }
        var entries = new LinkedHashMap<String,List<ChatFiles.Spot>>();
        for (int i = rows.size() - 1; i >= 0 && entries.size() < 20; i--) {
            var files = rows.get(i).files();
            for (String p : files.paths()) {
                if (entries.size() == 20) break;
                if (ViewerSource.supports(p) || !files.locations().getOrDefault(p, List.of()).isEmpty()) {
                    var spots = files.locations().getOrDefault(p, List.of());
                    entries.merge(p, spots, (a,b) -> a.isEmpty() ? b : a);
                }
            }
        }
        recent.bind(new ChatFiles("", List.copyOf(entries.keySet()), entries));
        empty.setVisibility(entries.isEmpty() ? View.VISIBLE : View.GONE);
    }

    void open(String file, List<ChatFiles.Spot> locations) {
        if (released) return;
        closeSearch();
        cancelRead();
        path = file;
        targets = List.copyOf(locations);
        document = null;
        selected = markStart = markEnd = pendingLine = 0;
        problem = "";
        render();
        int ticket = revision;
        var requested = targets;
        var app = host.getApplicationContext();
        read = io.submit(() -> {
            try {
                var source = ViewerSource.load(app, file, requested);
                host.runOnUiThread(() -> {
                    if (released || ticket != revision) return;
                    read = null;
                    document = source;
                    if (editor == null) editor = createEditor();
                    editor.setWordwrap(wrap);
                    editor.setText(source.content(), true, null);
                    render();
                    if (!source.spots().isEmpty()) jump(0);
                    else mark(1, 0);
                    if (source.missing()) ui.toast("部分位置已变化，无法精确定位");
                    else if (source.moved()) ui.toast("文件已有变化，已按代码内容定位");
                });
            } catch (IOException | RuntimeException e) {
                host.runOnUiThread(() -> {
                    if (released || ticket != revision) return;
                    read = null;
                    problem = e instanceof IOException ? e.getMessage() : "无法读取此文件";
                    render();
                });
            }
        });
    }

    private void render() {
        boolean file = !path.isEmpty(), loaded = document != null;
        boolean searching = findBar.getVisibility() == View.VISIBLE;
        boolean browsing = !file && !conversation;
        browser.active(active && browsing && !released);
        browser.setVisibility(browsing ? View.VISIBLE : View.GONE);
        bar.setVisibility(browsing ? View.GONE : View.VISIBLE);
        name.setText(file ? new File(path).getName() : "会话文件");
        meta.setText(!file ? "最近提到和修改的文件" : !loaded ? "只读预览" : "只读预览 · " + document.encoding());
        back.setContentDescription(file && conversation ? "返回会话文件" : "返回项目目录");
        menu.setVisibility(file ? View.VISIBLE : View.GONE);
        search.setVisibility(loaded ? View.VISIBLE : View.GONE);
        home.setVisibility(!file && conversation ? View.VISIBLE : View.GONE);
        note.setVisibility(file && !loaded ? View.VISIBLE : View.GONE);
        note.setText(problem.isEmpty() ? "正在读取文件…" : problem);
        if (editor != null) editor.setVisibility(loaded ? View.VISIBLE : View.GONE);
        jumpBar.setVisibility(loaded && !searching && !document.spots().isEmpty() ? View.VISIBLE : View.GONE);
        if (!file && conversation && active) refreshList();
    }

    private void jump(int index) {
        if (document == null || document.spots().isEmpty()) return;
        int count = document.spots().size();
        selected = Math.floorMod(index, count);
        var spot = document.spots().get(selected);
        jump.setText(spot.label() + (count > 1 ? "   ·   " + (selected + 1) + " / " + count : "   ·   定位"));
        previous.setVisibility(count > 1 ? View.VISIBLE : View.GONE);
        next.setVisibility(previous.getVisibility());
        mark(spot.first(), spot.last());
    }

    private void mark(int first, int last) {
        markStart = last > 0 ? first : 0;
        markEnd = last;
        pendingLine = first;
        var styles = document.styles() == null ? new Styles() : document.styles();
        // Already sorted. Avoid quadratic insertion into Sora's line style list for large patches.
        styles.lineStyles = null;
        if (markStart > 0) {
            var highlight = new ConstColor(ui.dark ? 0xff243c5e : 0xffdfeeff);
            var gutter = new ConstColor(ui.dark ? 0xff365687 : 0xffc4ddff);
            styles.lineStyles = new ArrayList<>();
            for (int line = markStart - 1; line < markEnd; line++) {
                var colors = new LineStyles(line);
                colors.addStyle(new LineBackground(line, highlight));
                colors.addStyle(new LineGutterBackground(line, gutter));
                styles.lineStyles.add(colors);
            }
        }
        editor.setStyles(styles);
        schedulePosition();
    }

    private void schedulePosition() {
        if (editor == null || !active || pendingLine == 0 || released) return;
        editor.removeCallbacks(position);
        editor.postOnAnimation(position);
    }

    private void align() {
        if (!active || document == null || editor == null || busy || pendingLine <= 0
                || editor.getWidth() == 0 || editor.getHeight() == 0) return;
        int line = Math.max(0, Math.min(pendingLine - 1, editor.getLineCount() - 1));
        editor.setSelection(line, 0, false);
        var offset = editor.getLayout().getCharLayoutOffset(line, 0);
        int y = Math.max(0, Math.min(editor.getScrollMaxY(), (int) offset[0] - editor.getHeight() / 3));
        var scroller = editor.getScroller();
        scroller.startScroll(0, y, 0, 0, 0);
        scroller.abortAnimation();
        editor.invalidate();
    }

    private void showSearch() {
        if (findBar.getVisibility() == View.VISIBLE) { closeSearch(); return; }
        findBar.setVisibility(View.VISIBLE);
        jumpBar.setVisibility(View.GONE);
        term.requestFocus();
        term.post(() -> {
            if (term.hasFocus() && term.getWindowInsetsController() != null)
                term.getWindowInsetsController().show(WindowInsets.Type.ime());
        });
    }

    private void hideInput() {
        if (!term.hasFocus()) return;
        panel.requestFocus();
        var ime = panel.getWindowInsetsController();
        if (ime != null) ime.hide(WindowInsets.Type.ime());
    }

    private void closeSearch() {
        hideInput();
        findBar.setVisibility(View.GONE);
        term.removeCallbacks(query);
        term.setText("");
        matches.setText("");
        if (editor != null && editor.getSearcher().hasQuery()) editor.getSearcher().stopSearch();
        render();
    }

    private void search() {
        String value = term.getText().toString();
        if (editor == null || document == null || released) return;
        if (value.isEmpty()) {
            if (editor.getSearcher().hasQuery()) editor.getSearcher().stopSearch();
            matches.setText("");
        } else {
            pendingLine = 0;
            matches.setText("…");
            editor.getSearcher().search(value, new EditorSearcher.SearchOptions(true, false));
        }
    }

    private void navigate(boolean forward) {
        if (editor == null || !editor.getSearcher().hasQuery()) return;
        var finder = editor.getSearcher();
        if (forward) finder.gotoNext(); else finder.gotoPrevious();
        int count = finder.getMatchedPositionCount();
        matches.setText(count == 0 ? "无结果" : (finder.getCurrentMatchedPositionIndex() + 1) + "/" + count);
    }

    private void goToLine() {
        var line = new EditText(host);
        line.setInputType(InputType.TYPE_CLASS_NUMBER);
        line.setHint("1 – " + editor.getLineCount());
        line.setSingleLine();
        var target = document;
        var d = ui.dialog("跳转到行").setView(line).setNegativeButton("取消", null).setPositiveButton("跳转", null).create();
        d.show();
        line.requestFocus();
        d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (document != target) { d.dismiss(); return; }
            int n;
            try { n = Integer.parseInt(line.getText().toString()); }
            catch (NumberFormatException invalid) { n = -1; }
            if (n < 1 || n > editor.getLineCount()) { line.setError("请输入有效行号"); return; }
            d.dismiss();
            closeSearch();
            mark(n, n);
        });
    }

    private void menu() {
        var pop = new PopupMenu(host, menu);
        var entries = pop.getMenu();
        if (document != null) {
            entries.add("跳转到行").setOnMenuItemClickListener(i -> { goToLine(); return true; });
            entries.add("自动换行").setCheckable(true).setChecked(wrap).setOnMenuItemClickListener(i -> {
                wrap = !wrap;
                editor.setWordwrap(wrap);
                return true;
            });
        }
        entries.add("重新读取").setOnMenuItemClickListener(i -> { open(path, targets); return true; });
        entries.add("复制路径").setOnMenuItemClickListener(i -> { ui.copy(path); return true; });
        entries.add("用其他应用打开").setOnMenuItemClickListener(i -> {
            ChatFileCards.external(ui, menu, path); return true;
        });
        pop.show();
    }

    boolean back() {
        if (findBar.getVisibility() == View.VISIBLE) { closeSearch(); return true; }
        if (!path.isEmpty()) { showList(); return true; }
        if (conversation) { conversation = false; render(); return true; }
        return browser.back();
    }

    private void showList() {
        closeSearch();
        cancelRead();
        path = problem = "";
        targets = List.of();
        document = null;
        markStart = markEnd = pendingLine = 0;
        if (editor != null) { editor.setText(""); editor.setStyles(null); }
        render();
    }

    private void cancelRead() {
        revision++;
        if (read != null) read.cancel(true);
        read = null;
        if (editor != null) editor.removeCallbacks(position);
    }

    void save(Bundle out) {
        browser.save(out);
        out.putBoolean("files-wrap", wrap);
        if (state == null || path.isEmpty()) return;
        out.putString("files-path", path);
        out.putString("files-owner", state.threadId());
        out.putInt("files-line", markStart);
    }

    void restore(Bundle in) {
        browser.restore(in);
        wrap = in.getBoolean("files-wrap", false);
        restoredPath = in.getString("files-path", "");
        restoredThread = in.getString("files-owner", "");
        restoredLine = in.getInt("files-line", 0);
    }

    void release() {
        released = true;
        panel.removeCallbacks(refreshDirectory);
        browser.active(false);
        cancelRead();
        term.removeCallbacks(query);
        io.shutdownNow();
        if (editor != null) editor.release();
        editor = null;
        document = null;
    }
}
