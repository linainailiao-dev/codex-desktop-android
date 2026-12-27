package com.ai.codex.nativechat;

import android.graphics.Typeface;
import android.net.Uri;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import com.ai.codex.InputStreams;
import com.ai.codex.R;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Local, network-disabled xterm.js renderer. Web content uses a completely separate WebView. */
final class TerminalPanel {
    static final int KEY_BAR_COLOR = 0xff1c2028;
    private static final String ORIGIN = "https://terminal.invalid";
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final LinearLayout root;
    private final FrameLayout screen;
    private final TextView title, note;
    private final Runnable drain = this::pump;
    private TerminalSessions hub;
    private TerminalSessions.Shell shell;
    private WebView terminal;
    private WebMessagePort port;
    private boolean active, closed, pending, emptyByChoice;
    private long offset;
    private int rows = 18, cols = 48, generation;
    private String cwd = "";

    TerminalPanel(NativeChatActivity host, ChatStyle ui) {
        this.host = host;
        this.ui = ui;
        root = ui.column();
        var head = ui.row();
        ui.pad(head, 6, 0, 4, 0);
        title = ui.action("Bash ▾", ui.ink, 0, this::select);
        title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        ui.single(title);
        ui.adorn(title, R.drawable.ic_chat_terminal, true);
        head.addView(title, ui.flex());
        head.addView(ui.icon(R.drawable.ic_chat_plus, "新建终端", this::create));
        head.addView(ui.icon(R.drawable.ic_chat_more, "终端菜单", this::menu));
        root.addView(head, -1, ui.dp(44));
        screen = new FrameLayout(host);
        screen.setBackgroundColor(0xff13161c);
        root.addView(screen, new LinearLayout.LayoutParams(-1, 0, 1));
        note = ui.label("正在准备终端…", 14, 0xffc1cada, false);
        note.setGravity(Gravity.CENTER);
        screen.addView(note, -1, -1);
        var strip = new HorizontalScrollView(host);
        strip.setHorizontalScrollBarEnabled(false);
        strip.setFillViewport(true);
        strip.setBackgroundColor(KEY_BAR_COLOR);
        var keys = ui.row();
        String[] labels = {"输入", "Esc", "Tab", "Ctrl+C", "←", "↑", "↓", "→", "Ctrl+D", "Ctrl+L"};
        String[] codes = {"", "\033", "\t", "\003", "\033[D", "\033[A", "\033[B", "\033[C", "\004", "\014"};
        for (int i = 0; i < labels.length; i++) {
            String code = codes[i];
            var key = ui.action(labels[i], 0xffdde3ee, 0, () -> {
                if (code.isEmpty()) compose();
                else input(code);
            });
            ui.pad(key, 10, 0, 10, 0);
            key.setMinWidth(ui.dp(43));
            keys.addView(key);
        }
        strip.addView(keys, -2, -1);
        root.addView(strip, -1, ui.dp(42));
    }

    View view() { return root; }

    void changed(ChatSession.State state) {
        var next = host.terminals();
        if (hub != next) { bind(null); hub = next; emptyByChoice = false; }
        if (state == null || state.phase() == ChatSession.Phase.CONNECTING || state.phase() == ChatSession.Phase.OPENING)
            return;
        if (!cwd.equals(state.cwd())) {
            cwd = state.cwd();
            emptyByChoice = false;
            bind(null);
        }
        if (active && shell == null) connect();
    }

    void active(boolean show) {
        if (active == show) return;
        active = show;
        if (show) {
            if (terminal == null) load();
            else terminal.onResume();
            if (shell != null) shell.listen(drain);
            connect();
            send("fit");
            pump();
        } else {
            // Keep the PTY and byte offset, without scheduling a UI callback for hidden output.
            if (shell != null) shell.detach(drain);
            if (terminal != null) terminal.onPause();
        }
    }

    private String asset(String file) throws IOException {
        try (var in = host.getAssets().open("workbench/" + file)) {
            return new String(InputStreams.readAllBytes(in), StandardCharsets.UTF_8);
        }
    }

    private void load() {
        final WebView web;
        try { web = new WebView(host); }
        catch (RuntimeException missing) { note.setText("请启用 Android 系统 WebView 后重试"); return; }
        terminal = web;
        web.setSaveEnabled(false);
        web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        web.setBackgroundColor(0xff13161c);
        var settings = web.getSettings();
        settings.setBlockNetworkLoads(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setJavaScriptEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) { return true; }
            @Override public void onPageFinished(WebView v, String url) {
                if (closed || v != terminal || port != null) return;
                var pair = web.createWebMessageChannel();
                port = pair[0];
                port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                    @Override public void onMessage(WebMessagePort p, WebMessage data) {
                        if (!closed && p == port && data.getData() != null) received(data.getData());
                    }
                });
                web.postWebMessage(new WebMessage("start", new WebMessagePort[]{pair[1]}), Uri.parse(ORIGIN));
                note.setVisibility(View.GONE);
                connect();
                pump();
            }
            @Override public boolean onRenderProcessGone(WebView v, android.webkit.RenderProcessGoneDetail detail) {
                dispose(v);
                note.setText("终端显示已停止，点按重新连接");
                note.setVisibility(View.VISIBLE);
                note.setOnClickListener(button -> { if (terminal == null) load(); });
                return true;
            }
        });
        screen.addView(web, 0, new FrameLayout.LayoutParams(-1, -1));
        new Thread(() -> {
            try {
                String html = asset("terminal.html").replace("/*XTERM_STYLE*/", asset("xterm.css"))
                        .replace("/*XTERM_SCRIPT*/", asset("xterm.js")).replace("/*FIT_SCRIPT*/", asset("addon-fit.js"));
                host.runOnUiThread(() -> {
                    if (!closed && web == terminal)
                        web.loadDataWithBaseURL(ORIGIN + "/", html, "text/html", "UTF-8", null);
                });
            } catch (IOException missing) {
                host.runOnUiThread(() -> note.setText("无法加载终端组件"));
            }
        }, "terminal-assets").start();
    }

    private void received(String data) {
        if (data.isEmpty()) return;
        String body = data.substring(1);
        switch (data.charAt(0)) {
            case 's' -> {
                var fields = body.split(",");
                if (fields.length != 2) return;
                try {
                    rows = Math.max(1, Math.min(1000, Integer.parseInt(fields[0])));
                    cols = Math.max(2, Math.min(1000, Integer.parseInt(fields[1])));
                } catch (NumberFormatException invalid) { return; }
                if (shell != null) shell.resize(rows, cols);
            }
            case 'a' -> {
                if (body.equals(Integer.toString(generation))) { pending = false; pump(); }
            }
            case 'i' -> { if (active) input(body); }
            case 'b' -> {
                if (active && shell != null) try { shell.input(Base64.decode(body, Base64.DEFAULT)); }
                catch (IllegalArgumentException ignored) { }
            }
            case 'c' -> { if (active && !body.isEmpty()) ui.copy(body); }
        }
    }

    private void connect() {
        if (!active || port == null || hub == null || !hub.ready() || cwd.isEmpty()) return;
        var selected = hub.current(cwd);
        if (selected == null && !emptyByChoice) create();
        else if (shell != selected) bind(selected);
    }

    private void create() {
        if (hub == null || !hub.ready() || cwd.isEmpty() || port == null) {
            ui.toast("请等待终端准备完成");
            return;
        }
        emptyByChoice = false;
        bind(hub.create(cwd, rows, cols));
    }

    private void bind(TerminalSessions.Shell next) {
        if (shell != null) shell.detach(drain);
        shell = next;
        pending = false;
        offset = 0;
        send("reset:" + (++generation));
        if (shell != null) {
            if (active) shell.listen(drain);
            shell.resize(rows, cols);
        }
        pump();
    }

    private void send(String data) { if (port != null) port.postMessage(new WebMessage(data)); }

    private void pump() {
        if (!active || port == null || closed) return;
        if (shell == null) { title.setText(emptyByChoice ? "点 ＋ 新建终端" : "Bash ▾"); return; }
        String path = new java.io.File(cwd).getName();
        String label = "bash " + shell.number + " ▾  ·  " + (shell.ended ? "已退出" : path);
        if (!label.contentEquals(title.getText())) title.setText(label);
        if (pending) return;
        var chunk = shell.read(offset);
        if (chunk == null) return;
        offset = chunk.next();
        if (chunk.skipped()) send("reset:" + (++generation));
        pending = true;
        send("out:" + Base64.encodeToString(chunk.bytes(), Base64.NO_WRAP));
    }

    private void input(String command) {
        if (shell == null || shell.ended) { ui.toast("请新建终端"); return; }
        if (!shell.input(command.getBytes(StandardCharsets.UTF_8))) ui.toast("终端输入过长或繁忙");
    }

    private void compose() {
        var line = new EditText(host);
        line.setTypeface(Typeface.MONOSPACE);
        line.setHint("输入命令");
        line.setSingleLine();
        line.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        line.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        line.setSaveEnabled(false);
        var target = shell;
        Runnable submit = () -> {
            if (shell == target && active) input(line.getText().toString() + "\r");
        };
        var dialog = ui.dialog("发送到终端").setView(line).setNegativeButton("取消", null)
                .setPositiveButton("发送", (d, i) -> submit.run()).create();
        line.setOnEditorActionListener((v, action, event) -> { submit.run(); dialog.dismiss(); return true; });
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        line.requestFocus();
        dialog.show();
    }

    private void select() {
        if (hub == null) return;
        var sessions = hub.list(cwd);
        if (sessions.isEmpty()) { create(); return; }
        String[] names = new String[sessions.size()];
        for (int i = 0; i < names.length; i++) {
            var item = sessions.get(i);
            names[i] = "bash " + item.number + (item.ended ? " · 已退出" : "");
        }
        ui.dialog(cwd).setSingleChoiceItems(names, sessions.indexOf(shell), (d, i) -> {
            var chosen = sessions.get(i);
            if (hub != null && hub.list(cwd).contains(chosen)) { hub.select(chosen); bind(chosen); }
            d.dismiss();
        }).show();
    }

    private void menu() {
        var popup = new PopupMenu(host, title, Gravity.END);
        popup.getMenu().add("复制终端输出").setOnMenuItemClickListener(item -> { send("copy"); return true; });
        popup.getMenu().add("清屏").setOnMenuItemClickListener(item -> { send("clear"); return true; });
        popup.getMenu().add("关闭当前终端").setOnMenuItemClickListener(item -> {
            var target = shell;
            if (target != null) ui.dialog("关闭 bash " + target.number + "？").setMessage("这个终端里运行的命令将停止。")
                    .setNegativeButton("取消", null).setPositiveButton("关闭", (d, i) -> {
                        if (shell != target || hub == null) return;
                        hub.close(target);
                        emptyByChoice = hub.current(cwd) == null;
                        bind(hub.current(cwd));
                    }).show();
            return true;
        });
        popup.show();
    }

    private void dispose(WebView view) {
        if (port != null) port.close();
        port = null;
        bind(null);
        terminal = null;
        screen.removeView(view);
        view.destroy();
    }

    void release() {
        closed = true;
        if (terminal != null) dispose(terminal);
    }
}
