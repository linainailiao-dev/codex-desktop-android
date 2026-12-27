package com.ai.codex.nativechat;

import com.ai.codex.nativechat.transport.Protocol;

import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import com.ai.codex.R;
import java.net.URI;
import java.util.ArrayList;

/** In-app previews. No terminal channel, file access or JavaScript interfaces on this WebView. */
final class BrowserPanel {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final LinearLayout root, controls;
    private final FrameLayout viewport;
    private final EditText address;
    private final ProgressBar progress;
    private final ImageButton previous, next, reload;
    private final TextView count;
    private final ScrollView home;
    private final ArrayList<Tab> tabs = new ArrayList<>();
    private Tab tab;
    private boolean active, released;

    private static final class Tab {
        WebView page;
        String url = "", title = "";
    }

    BrowserPanel(NativeChatActivity host, ChatStyle ui) {
        this.host = host;
        this.ui = ui;
        root = ui.column();
        root.setFocusableInTouchMode(true);
        var row = ui.row();
        row.setBackground(ui.shape(ui.surface, 15, 0));
        ui.pad(row, 12, 0, 0, 0);
        row.addView(ui.glyph(R.drawable.ic_chat_web, ui.muted), ui.dp(18), ui.dp(18));
        address = new EditText(host);
        address.setBackground(null);
        address.setTextColor(ui.ink);
        address.setHintTextColor(ui.muted);
        address.setTextSize(14);
        address.setSingleLine();
        address.setHint("输入网址或 localhost:端口");
        address.setContentDescription("浏览器地址栏");
        address.setSelectAllOnFocus(true);
        address.setSaveEnabled(false);
        address.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        address.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        ui.pad(address, 7, 0, 0, 0);
        row.addView(address, new LinearLayout.LayoutParams(0, -1, 1));
        reload = ui.icon(R.drawable.ic_chat_refresh, "刷新网页", this::go);
        row.addView(reload);
        var margin = new LinearLayout.LayoutParams(-1, ui.dp(43));
        margin.setMargins(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(5));
        root.addView(row, margin);
        address.setOnFocusChangeListener((v, editing) -> {
            reload.setImageResource(editing ? R.drawable.ic_chat_up : R.drawable.ic_chat_refresh);
            reload.setContentDescription(editing ? "前往网址" : "刷新网页");
            if (!editing) update();
        });
        address.setOnEditorActionListener((v, action, key) -> {
            if (action == EditorInfo.IME_ACTION_GO || key != null && key.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
                if (key == null || key.getAction() == KeyEvent.ACTION_DOWN) go();
                return true;
            }
            return false;
        });
        progress = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(ui.accent));
        root.addView(progress, -1, ui.dp(2));
        viewport = new FrameLayout(host);
        root.addView(viewport, new LinearLayout.LayoutParams(-1, 0, 1));
        home = new ScrollView(host);
        home.setFillViewport(true);
        var shortcuts = ui.column();
        shortcuts.setGravity(Gravity.CENTER);
        ui.pad(shortcuts, 12, 12, 12, 12);
        shortcuts.addView(ui.label("本地预览", 17, ui.ink, true));
        var note = ui.label("先在终端启动服务，再选择端口或输入网址", 13, ui.muted, false);
        note.setGravity(Gravity.CENTER);
        ui.pad(note, 0, 6, 0, 12);
        shortcuts.addView(note);
        var ports = ui.row();
        for (int port : new int[]{3000, 5173, 8080}) {
            var link = ui.action(":" + port, ui.accent, ui.tint, () -> preview("http://localhost:" + port));
            var slot = ui.flex();
            slot.setMargins(ui.dp(3), 0, ui.dp(3), 0);
            ports.addView(link, slot);
        }
        shortcuts.addView(ports, -1, -2);
        home.addView(shortcuts, -1, -2);
        viewport.addView(home, -1, -1);
        controls = ui.row();
        previous = ui.icon(R.drawable.ic_chat_back, "后退", this::back);
        next = ui.icon(R.drawable.ic_chat_back, "前进", () -> { if (tab.page != null) tab.page.goForward(); });
        next.setRotation(180);
        controls.addView(previous, ui.flex());
        controls.addView(next, ui.flex());
        controls.addView(ui.icon(R.drawable.ic_chat_plus, "新建网页", this::add), ui.flex());
        count = ui.action("1", ui.ink, 0, this::pages);
        controls.addView(count, ui.flex());
        controls.addView(ui.icon(R.drawable.ic_chat_more, "浏览器菜单", this::menu), ui.flex());
        root.addView(controls, -1, ui.dp(46));
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                controls.setVisibility(b - t < ui.dp(174) ? View.GONE : View.VISIBLE));
        add();
    }

    View view() { return root; }

    static boolean local(Uri uri) {
        String host = uri.getHost();
        return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host)
                || "[::1]".equals(host) || "::1".equals(host) || "0.0.0.0".equals(host);
    }

    private static Uri parse(String raw) {
        try {
            String value = raw.strip();
            if (value.isEmpty() || value.length() > 8192 || value.indexOf('\\') >= 0) return null;
            if (!value.contains("://")) {
                var guess = Uri.parse("http://" + value);
                value = (local(guess) ? "http://" : "https://") + value;
            }
            URI strict = URI.create(value);
            if (strict.getRawUserInfo() != null || strict.getHost() == null
                    || strict.getPort() > 65535 || strict.getPort() == 0) return null;
            var uri = Uri.parse(strict.toASCIIString()).normalizeScheme();
            if (!"https".equals(uri.getScheme()) && !("http".equals(uri.getScheme()) && local(uri))) return null;
            if ("0.0.0.0".equals(uri.getHost())) {
                uri = uri.buildUpon().encodedAuthority("127.0.0.1" + (uri.getPort() < 0 ? "" : ":" + uri.getPort())).build();
            }
            return uri;
        } catch (IllegalArgumentException bad) { return null; }
    }

    private void go() {
        String text = address.getText().toString();
        if (!text.isBlank() && (!text.equals(tab.url) || tab.page == null)) preview(text);
        else if (tab.page != null) { dismiss(); tab.page.reload(); }
        else address.requestFocus();
    }

    private void dismiss() {
        root.requestFocus();
        var ime = root.getWindowInsetsController();
        if (ime != null) ime.hide(WindowInsets.Type.ime());
    }

    void fromChat(Uri target) {
        if ("http".equalsIgnoreCase(target.getScheme()) && !local(target)) {
            target = target.buildUpon().scheme("https").build();
            ui.toast("已改用 HTTPS 打开");
        }
        preview(target.toString());
    }

    void preview(String target) {
        var uri = parse(target);
        if (uri == null) { ui.toast("请输入 HTTPS 网址或本机 HTTP 地址"); return; }
        dismiss();
        if (tab.page == null && !createView(tab)) return;
        tab.url = uri.toString();
        home.setVisibility(View.GONE);
        update();
        tab.page.loadUrl(tab.url);
    }

    private boolean createView(Tab owner) {
        final WebView web;
        try { web = new WebView(host); }
        catch (RuntimeException error) { ui.toast("请先启用 Android 系统 WebView"); return false; }
        owner.page = web;
        web.setSaveEnabled(false);
        web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        var settings = web.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setGeolocationEnabled(false);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView v, int n) {
                if (v != tab.page || released) return;
                progress.setProgress(n);
                progress.setVisibility(n == 100 ? View.INVISIBLE : View.VISIBLE);
            }
            @Override public void onReceivedTitle(WebView v, String title) {
                owner.title = title == null ? "" : Protocol.limit(title, 80);
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                if (parse(request.getUrl().toString()) == null) {
                    ui.toast("仅支持 HTTPS 网页和本机预览");
                    return true;
                }
                return false;
            }
            @Override public void onPageStarted(WebView v, String url, Bitmap icon) { location(url); }
            @Override public void doUpdateVisitedHistory(WebView v, String url, boolean reload) { location(url); }
            @Override public void onPageFinished(WebView v, String url) { location(url); }
            private void location(String url) {
                if (released || owner.page != web || url == null || parse(url) == null) return;
                owner.url = url;
                if (tab == owner) update();
            }
            @Override public boolean onRenderProcessGone(WebView v, android.webkit.RenderProcessGoneDetail detail) {
                if (owner.page == v) {
                    destroy(owner);
                    if (!released && tab == owner) { update(); ui.toast("网页已停止，点刷新重新加载"); }
                }
                return true;
            }
        });
        viewport.addView(web, -1, -1);
        return true;
    }

    private void update() {
        if (tab == null || released) return;
        var web = tab.page;
        if (!address.hasFocus() && !tab.url.contentEquals(address.getText())) {
            address.setText(tab.url);
            address.setSelection(0);
        }
        home.setVisibility(web == null ? View.VISIBLE : View.GONE);
        count.setText("▢ " + tabs.size());
        count.setContentDescription("网页标签 · " + tabs.size());
        ui.enable(previous, web != null && web.canGoBack());
        ui.enable(next, web != null && web.canGoForward());
        if (web == null || web.getProgress() >= 100) progress.setVisibility(View.INVISIBLE);
    }

    boolean back() {
        if (address.hasFocus()) { dismiss(); return true; }
        if (tab.page == null || !tab.page.canGoBack()) return false;
        tab.page.goBack();
        return true;
    }

    private void add() {
        var next = new Tab();
        tabs.add(next);
        show(next);
    }

    private void show(Tab chosen) {
        if (tab != null && tab.page != null) {
            tab.page.onPause();
            tab.page.setVisibility(View.GONE);
        }
        if (address.hasFocus()) dismiss();
        tab = chosen;
        if (tab.page != null) {
            tab.page.setVisibility(View.VISIBLE);
            if (active) tab.page.onResume();
        }
        update();
    }

    private void pages() {
        var labels = new String[tabs.size()];
        for (int i = 0; i < labels.length; i++) {
            var item = tabs.get(i);
            labels[i] = item.title.isBlank() ? item.url.isBlank() ? "本地预览" : item.url : item.title;
        }
        ui.dialog("网页标签").setSingleChoiceItems(labels, tabs.indexOf(tab),
                (d, i) -> { d.dismiss(); show(tabs.get(i)); }).show();
    }

    private void menu() {
        var popup = new PopupMenu(host, count, Gravity.END);
        if (!tab.url.isEmpty()) {
            popup.getMenu().add("复制网址").setOnMenuItemClickListener(item -> { ui.copy(tab.url); return true; });
            popup.getMenu().add("在系统浏览器打开").setOnMenuItemClickListener(item -> {
                try { host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(tab.url)).addCategory(Intent.CATEGORY_BROWSABLE)); }
                catch (RuntimeException error) { ui.toast("无法打开系统浏览器"); }
                return true;
            });
        }
        popup.getMenu().add("关闭当前网页").setOnMenuItemClickListener(item -> {
            int index = tabs.indexOf(tab);
            tabs.remove(index);
            destroy(tab);
            if (tabs.isEmpty()) add();
            else show(tabs.get(Math.min(index, tabs.size() - 1)));
            return true;
        });
        popup.show();
    }

    void active(boolean shown) {
        if (active == shown) return;
        active = shown;
        if (tab.page != null) {
            if (shown) tab.page.onResume();
            else tab.page.onPause();
        }
    }

    // Restore the address after rotation without automatically replaying a network request.
    void save(Bundle out) {
        if (!tab.url.isEmpty() && tab.url.length() <= 4096) out.putString("workbench-page", tab.url);
    }

    void restore(Bundle in) {
        String url = in.getString("workbench-page", "");
        if (parse(url) != null) { tab.url = url; update(); }
    }

    private void destroy(Tab item) {
        var page = item.page;
        item.page = null;
        if (page != null) { viewport.removeView(page); page.destroy(); }
    }

    void release() {
        released = true;
        for (var item : tabs) destroy(item);
        tabs.clear();
    }
}
