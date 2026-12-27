package com.ai.codex.nativechat;

import com.ai.codex.nativechat.provider.BpsGrant;
import com.ai.codex.nativechat.provider.ProviderDiscovery;
import com.ai.codex.nativechat.provider.ProviderJson;
import com.ai.codex.nativechat.provider.ProviderProfiles;

import android.content.ClipboardManager;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import java.util.function.Function;

/** User-initiated import. No document paths, grants, clipboard values or credentials enter saved UI state. */
final class ProviderImport {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final ProviderScreen owner;
    private int request;

    ProviderImport(ProviderScreen owner, NativeChatActivity host, ChatStyle ui) {
        this.owner = owner;
        this.host = host;
        this.ui = ui;
    }

    void cancel() { request++; }

    void account() { source("从 JSON 添加账号", ProviderJson::parse, selection -> select(selection, this::open)); }

    void excel(Consumer<BpsGrant> done) {
        source("导入 Excel 授权 JSON", ProviderJson::parse, selection -> {
            var excel = new java.util.ArrayList<ProviderJson.Account>();
            for (var account : selection.accounts())
                if (account.login() != null && account.login().excel() != null) excel.add(account);
            int skipped = selection.skipped() + selection.accounts().size() - excel.size();
            select(new ProviderJson.Selection(excel, skipped,
                    "未找到 Excel 授权。请选择本账号的 Excel 登录 JSON，普通 Codex 文件不能替代独立授权。"),
                    account -> done.accept(account.login().excel()));
        });
    }

    void models(Consumer<ProviderDiscovery.Result> result) {
        source("导入模型目录", text -> ProviderDiscovery.parse(text, ""), result);
    }

    private <T> void source(String title, Function<String, T> parse, Consumer<T> done) {
        int id = ++request;
        owner.show(ui.dialog(title).setItems(new String[]{"选择 JSON 文件", "粘贴剪贴板中的 JSON"}, (d, position) -> {
            if (id != request || !owner.showing()) return;
            if (position == 0) {
                host.pickAccountJson(uri -> read(id, uri, null, parse, done));
                return;
            }
            try {
                var clip = host.getSystemService(ClipboardManager.class).getPrimaryClip();
                var text = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
                if (text == null || text.length() == 0) { ui.toast("剪贴板中没有 JSON 文本"); return; }
                if (text.length() > ProviderJson.MAX_BYTES) { ui.toast("JSON 不能超过 2 MB"); return; }
                read(id, null, text.toString(), parse, done);
            } catch (SecurityException denied) { ui.toast("无法读取剪贴板，请选择 JSON 文件"); }
        }).setNegativeButton("取消", null));
    }

    private String document(Uri uri) throws IOException {
        if (!"content".equals(uri.getScheme())) throw new IOException();
        try (var input = host.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException();
            byte[] buffer = new byte[8192];
            var bytes = new ByteArrayOutputStream();
            for (int n; (n = input.read(buffer)) != -1;) {
                if (n > ProviderJson.MAX_BYTES - bytes.size()) throw new IOException();
                bytes.write(buffer, 0, n);
            }
            return bytes.toString(StandardCharsets.UTF_8.name());
        }
    }

    private <T> void read(int id, Uri uri, String value, Function<String, T> parse, Consumer<T> done) {
        if (id != request || !owner.showing()) return;
        var page = owner.state();
        long selection = page.selection();
        new Thread(() -> {
            try {
                String text = value != null ? value : document(uri);
                var result = parse.apply(text.startsWith("\uFEFF") ? text.substring(1) : text);
                host.runOnUiThread(() -> {
                    if (id != request || !owner.showing() || host.isFinishing() || host.isDestroyed()) return;
                    if (selection != owner.state().selection()) { ui.toast("会话已切换，请重新选择文件"); return; }
                    done.accept(result);
                });
            } catch (IOException | RuntimeException | StackOverflowError invalid) {
                host.runOnUiThread(() -> {
                    if (id == request && owner.showing()) ui.toast("读取失败，请选择不超过 2 MB 的 UTF-8 JSON 文件");
                });
            }
        }, "provider-json").start();
    }

    private void select(ProviderJson.Selection selection, Consumer<ProviderJson.Account> picked) {
        var accounts = selection.accounts();
        if (accounts.isEmpty()) {
            owner.show(ui.dialog("没有可添加的账号").setMessage(selection.message()).setPositiveButton("知道了", null));
            return;
        }
        if (accounts.size() == 1 && selection.skipped() == 0) { picked.accept(accounts.get(0)); return; }
        String[] options = new String[accounts.size()];
        for (int i = 0; i < options.length; i++) {
            var row = accounts.get(i);
            options[i] = (i + 1) + ".  " + (row.label().isBlank() ? row.kind() : row.label() + "  ·  " + row.kind());
        }
        String title = "选择要添加的账号" + (selection.skipped() == 0 ? "" : " · 跳过 " + selection.skipped() + " 项");
        owner.show(ui.dialog(title).setItems(options, (d, i) -> picked.accept(accounts.get(i))).setNegativeButton("取消", null));
    }

    private void open(ProviderJson.Account account) {
        if (account.login() != null) { owner.importAccount(account, false, false); return; }
        if (ProviderProfiles.OPENAI_URL.equals(account.endpoint())) {
            owner.importAccount(account, true, false);
            return;
        }
        String[] options = account.endpoint().isBlank()
                ? new String[]{"Sub2API 站点", "自定义渠道", "OpenAI 官方 API"}
                : new String[]{"Sub2API 站点", "自定义渠道"};
        owner.show(ui.dialog("选择密钥所属的供应商").setItems(options,
                (d, index) -> owner.importAccount(account, index == 2, index == 0)).setNegativeButton("取消", null));
    }
}
