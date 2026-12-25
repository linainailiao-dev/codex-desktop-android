package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.ProviderProfiles.*;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.PersistableBundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.ai.codex.R;
import java.util.List;

/** Full-screen navigation independent of general preferences. Browsing never changes the active channel. */
final class ProviderScreen {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private Dialog dialog;
    private AlertDialog child;
    private ProviderPage page;
    private ProviderEditor editor;
    private ChatSession.State state;
    private String channel = "";
    private int listY, detailY;
    private boolean modelPage, openBrowser, writing;
    private String checking = "", checkText = "";
    private boolean checkFailed;
    private long checkId;

    ProviderScreen(NativeChatActivity host, ChatStyle ui) {
        this.host = host;
        this.ui = ui;
    }

    ChatSession.State state() { return state; }
    boolean showing() { return dialog != null && dialog.isShowing(); }
    String route() { return channel; }

    void open(ChatSession.State current, String route) {
        if (showing()) return;
        state = current;
        channel = current.profiles().find(route) == null ? "" : route;
        page = new ProviderPage(host, ui, this::back);
        dialog = new Dialog(host, ui.dark ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar) {
            @Override public void onBackPressed() { back(); }
            @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
                return writing || super.dispatchTouchEvent(event);
            }
        };
        var window = dialog.getWindow();
        window.setDecorFitsSystemWindows(false);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.setContentView(page.root);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(d -> { if (d == dialog) close(); });
        dialog.show();
        window.setLayout(-1, -1);
        int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        if (window.getInsetsController() != null)
            window.getInsetsController().setSystemBarsAppearance(ui.dark ? 0 : bars, bars);
        page.root.requestApplyInsets();
        render(0);
    }

    void close() {
        if (dialog == null) return;
        if (child != null) child.dismiss();
        if (editor != null) editor.close();
        var old = dialog;
        dialog = null;
        old.dismiss();
        child = null;
        editor = null;
        page = null;
        state = null;
        openBrowser = modelPage = writing = false;
        checking = checkText = channel = "";
        checkId++;
        listY = detailY = 0;
    }

    void back() {
        if (writing) return;
        if (editor != null || modelPage) {
            if (editor != null) editor.close();
            editor = null;
            modelPage = false;
            render(channel.isEmpty() ? listY : detailY);
        } else if (!channel.isEmpty()) {
            checkId++;
            checking = checkText = channel = "";
            render(listY);
        } else close();
    }

    private void show(AlertDialog.Builder builder) {
        if (child != null) child.dismiss();
        child = builder.create();
        child.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        child.show();
    }

    void changed(ChatSession.State next) {
        if (next == null) { close(); return; }
        if (!showing()) return;
        var old = state;
        state = next;
        if (openBrowser && !next.account().busy()) {
            if (next.account().login() != null) {
                openBrowser = false;
                if (next.account().login().code().isEmpty()) launch(next.account().login());
            } else if (next.account().failed() || next.account().signedIn()) openBrowser = false;
        }
        if (old.profiles().equals(next.profiles()) && old.account().equals(next.account())
                && old.models() == next.models() && old.loadingModels() == next.loadingModels()
                && old.settings().equals(next.settings()) && old.canSwitchProvider() == next.canSwitchProvider()
                && old.phase() == next.phase() && old.model().equals(next.model())) return;
        if (!old.account().signedIn() && next.account().signedIn() && next.ready() && next.models().isEmpty())
            host.act(ChatSession::loadModels);
        if (!writing && editor == null && !modelPage) {
            render(page.scroll.getScrollY());
        }
    }

    private void render(int scrollY) {
        var entry = state.profiles().find(channel);
        if (channel.isEmpty()) list();
        else if (entry == null) {
            page.start("模型", null);
            if (state.profiles().error()) page.note(state.profiles().notice(), true);
            else page.note("正在读取渠道…", false);
        } else detail(entry);
        var surface = page;
        if (scrollY > 0) surface.scroll.post(() -> {
            if (page == surface && editor == null && !modelPage) surface.scroll.scrollTo(0, scrollY);
        });
    }

    private boolean active(Entry entry) { return state.profiles().active().id().equals(entry.id()); }
    private String title(Entry entry) {
        if (!entry.primary()) return entry.label();
        return active(entry) && CodexAccount.KEY.equals(state.account().type()) ? "OpenAI API" : "OpenAI";
    }

    private void list() {
        page.start("模型", null);
        if (state.profiles().error()) page.note(state.profiles().notice(), true);
        if (state.anyWorking()) page.note("任务运行时可查看渠道，全部结束后可切换账号。", false);
        page.section("订阅");
        var subscriptions = page.card();
        for (var item : state.profiles().entries()) {
            if (item.api()) continue;
            var account = state.account();
            boolean current = active(item);
            boolean login = current && account.loaded() && account.required() && !account.signedIn()
                    && state.settings().provider().equals("openai");
            String info = current && account.signedIn() ? account.title()
                    : item.primary() ? "ChatGPT 官方订阅 · 原有账号" : "ChatGPT";
            if (current && !state.settings().provider().equals("openai")) info = state.settings().provider();
            page.entry(subscriptions, title(item), info, current, login
                    ? account.login() == null ? "登录" : "继续登录" : "", () -> visit(item));
        }
        page.add(subscriptions, R.drawable.ic_chat_plus, "添加 ChatGPT 账号", () -> edit(null, false, false));
        page.section("官方 API");
        var official = page.card();
        for (var item : state.profiles().entries())
            if (OPENAI_URL.equals(item.endpoint())) apiRow(official, item);
        page.add(official, R.drawable.ic_chat_plus, "添加 OpenAI API Key", () -> edit(null, true, true));
        page.section("自定义");
        var custom = page.card();
        for (var item : state.profiles().entries())
            if (item.api() && !OPENAI_URL.equals(item.endpoint())) apiRow(custom, item);
        page.add(custom, R.drawable.ic_chat_plus, "添加渠道", () -> edit(null, true, false));
    }

    private void apiRow(LinearLayout card, Entry item) {
        page.entry(card, item.label(), "Responses · " + item.modelIds().size() + " 个模型",
                active(item), "", () -> visit(item));
    }

    private void visit(Entry entry) {
        if (writing) return;
        listY = page.scroll.getScrollY();
        channel = entry.id();
        detailY = 0;
        render(0);
        if (active(entry) && !entry.api()) host.act(s -> {
            if (s.account.state().signedIn()) s.account.readQuota(false);
            if (s.state().models().isEmpty() && s.account.state().signedIn()) s.loadModels();
        });
    }

    private void edit(Entry old, boolean api, boolean official) {
        if (writing || !canModify()) return;
        if (channel.isEmpty()) listY = page.scroll.getScrollY();
        else detailY = page.scroll.getScrollY();
        editor = new ProviderEditor(page, this, old, api, official);
    }

    private boolean canModify() {
        if (state.canSwitchProvider()) return true;
        ui.toast(state.account().login() != null ? "请先完成或取消登录" : "请等待当前任务和配置读取完成");
        return false;
    }

    private void detail(Entry item) {
        boolean active = active(item);
        page.start("", item.primary() ? null : () -> edit(item, item.api(), OPENAI_URL.equals(item.endpoint())));
        var row = ui.row();
        ui.pad(row, 6, 7, 5, 7);
        row.addView(page.avatar(title(item), 53));
        String sub = item.api() ? Uri.parse(item.endpoint()).getHost()
                : active && state.account().signedIn() ? state.account().title() : item.type();
        page.text(row, title(item), (active ? "当前使用 · " : "") + sub);
        page.content.addView(row, -1, -2);
        if (state.profiles().error()) page.note(state.profiles().notice(), true);
        if (active && state.phase() == ChatSession.Phase.CONNECTING) page.note("正在连接…", false);
        if (!active) {
            page.primary("使用此" + (item.api() ? "渠道" : "账号"), () -> switchTo(item, null));
            page.enableSave(state.canSwitchProvider());
        }
        if (item.api()) api(item);
        else if (active) accountRows(state.account(), state.settings());
        else page.note("切换到这个账号后，可登录、查看额度和选择默认模型。", false);
        boolean show = item.api() || active && (state.account().signedIn()
                || !state.account().required() || !state.settings().provider().equals("openai"));
        if (show) models(item);
        if (!item.primary() && (item.api() || active && state.account().loaded() && !state.account().signedIn()
                && !state.account().reading() && state.account().login() == null)) {
            page.destructive(item.api() ? "删除渠道" : "移除账号", () -> remove(item));
        }
    }

    private void metric(LinearLayout row, String value, String title) {
        var box = ui.column();
        box.addView(ui.label(value, 20, ui.ink, true));
        box.addView(ui.label(title, 13, ui.muted, false));
        row.addView(box, ui.flex());
    }

    private void api(Entry item) {
        var stats = ui.row();
        ui.pad(stats, 7, 10, 0, 3);
        metric(stats, String.valueOf(item.modelIds().size()), "模型");
        metric(stats, "Responses", "协议");
        page.content.addView(stats, -1, -2);
        page.section("连接");
        var card = page.card();
        page.row(card, R.drawable.ic_channel_link, "Base URL", item.endpoint(), "", null);
        page.row(card, R.drawable.ic_channel_key, "API Key", "", "已保存",
                () -> edit(item, true, OPENAI_URL.equals(item.endpoint())));
        page.row(card, R.drawable.ic_channel_probe, checking.equals(item.id()) ? "正在连接…" : "测试连接",
                "", "", () -> check(item));
        if (!checkText.isBlank()) page.note(checkText, checkFailed);
    }

    private void check(Entry item) {
        if (!checking.isEmpty() || writing) return;
        checking = item.id();
        checkText = "";
        long attempt = ++checkId;
        render(page.scroll.getScrollY());
        host.discover(item, item.endpoint(), ProviderSecrets.KEEP, result -> {
            if (!showing() || attempt != checkId || !channel.equals(item.id())) return;
            checking = "";
            checkFailed = !result.error().isEmpty();
            checkText = checkFailed ? result.error() : "模型列表连接成功 · " + result.items().size() + " 个模型";
            if (editor == null && !modelPage) render(page.scroll.getScrollY());
        });
    }

    private void models(Entry item) {
        var models = active(item) ? state.models() : ProviderProfiles.catalog(item, List.of());
        page.section("模型 · " + models.size());
        var card = page.card();
        if (models.isEmpty()) {
            page.add(card, R.drawable.ic_chat_refresh, state.loadingModels() ? "正在读取模型…" : "重新获取模型",
                    () -> host.act(ChatSession::loadModels));
            return;
        }
        String configured = active(item) ? state.settings().get(ChatSettings.MODEL) : "";
        var current = active(item) ? state.currentModel() : null;
        for (var model : models) {
            var spec = item.spec(model.id());
            String info = model.id() + (spec.context() == 0 ? "" : " · 上下文 " + ProviderModelForm.tokens(spec.context()))
                    + (model.efforts().isEmpty() ? "" : " · 思考");
            boolean selected = active(item) && (configured.isEmpty() ? model.preferred() : configured.equals(model.id()));
            page.row(card, R.drawable.ic_channel_chip, model.name().isBlank() ? model.id() : model.name(),
                    info, model.equals(current) ? (selected ? "当前 · 默认" : "当前") : selected ? "默认" : "", () -> {
                        if (writing) return;
                        detailY = page.scroll.getScrollY();
                        modelPage = true;
                        new ProviderModelForm(page, this, item, model, selected);
                    });
        }
        if (active(item) && !item.api())
            page.add(card, R.drawable.ic_chat_reset, "跟随后端默认模型", () -> {
                if (!canModify()) return;
                String version = state.settings().version();
                host.act(s -> s.saveModel(version, "", ""));
            });
        if (active(item) && !state.settings().status().isEmpty())
            page.note(state.settings().status(), state.settings().failed());
    }

    private void accountRows(CodexAccount.State account, ChatSettings.State config) {
        boolean enable = state.settingsReady() && config.loaded() && !config.loading() && !account.reading();
        page.section("账号");
        var card = page.card();
        if (!account.status().isEmpty()) page.note(account.status(), account.failed());
        if (state.profiles().active().primary() && (config.providers().size() > 1 || !config.provider().equals("openai"))) {
            var row = page.row(card, R.drawable.ic_chat_settings, "原有配置中的服务商", config.provider(), "", this::provider);
            ui.enable(row, enable && config.canChangeProvider() && account.login() == null);
        }
        var pendingLogin = account.login();
        if (pendingLogin != null) {
            if (!pendingLogin.code().isEmpty()) {
                page.row(card, R.drawable.ic_chat_copy, pendingLogin.code(), "仅在自己发起的官方登录页面输入",
                        "复制", () -> copyCode(pendingLogin));
            }
            page.add(card, R.drawable.ic_channel_link, "在浏览器中继续登录", () -> launch(pendingLogin));
            page.add(card, R.drawable.ic_chat_close, "取消登录", () -> host.act(s -> s.account.cancel()));
        } else if (account.signedIn()) {
            String details = String.join("  ", account.planName(), account.workspace()).strip();
            page.row(card, R.drawable.ic_chat_profile, account.title(), details, "", null);
            page.row(card, R.drawable.ic_chat_history, "剩余额度", QuotaDialog.summary(account), "", host::quota);
            var signOut = page.row(card, 0, "退出登录", "", "", () -> show(ui.dialog("退出当前账号？")
                    .setMessage(state.profiles().active().primary() ? "原有账号与桌面版共用登录。退出后需要重新登录。"
                            : "其他账号和会话记录会保留。退出后可移除这个账号。")
                    .setNegativeButton("取消", null).setPositiveButton("退出", (d, i) -> host.act(s -> {
                        if (s.state().settingsReady()) s.account.logout();
                    }))));
            ui.enable(signOut, enable);
        } else if (!account.loaded()) {
            page.row(card, R.drawable.ic_chat_refresh, account.reading() ? "正在读取账号…" : "重新读取账号",
                    "", "", () -> host.act(s -> s.account.refresh()));
        } else if (!config.provider().equals("openai") || "api".equals(config.get("forced_login_method"))) {
            page.row(card, R.drawable.ic_channel_key, "当前配置未开启 ChatGPT 登录", "可在模型页添加独立账号", "", null);
        } else {
            var browser = page.row(card, R.drawable.ic_chat_profile, "使用 ChatGPT 登录", "在浏览器中授权", "登录",
                    () -> authenticate(CodexAccount.BROWSER));
            var device = page.row(card, R.drawable.ic_channel_key, "使用设备码登录", "", "",
                    () -> authenticate(CodexAccount.DEVICE));
            ui.enable(browser, enable);
            ui.enable(device, enable);
        }
        if (account.busy()) page.note("正在处理账号请求…", false);
    }

    void save(Entry entry, ProviderSecrets input) {
        commit(Action.SAVE, entry, input, null);
    }

    private void remove(Entry item) {
        if (writing || !canModify()) return;
        show(ui.dialog("移除 " + item.label() + "？")
                .setMessage((item.api() ? "会删除本机保存的渠道密钥和请求头。" : "")
                        + (active(item) ? "移除后将使用原有账号。" : "") + "项目和会话记录会保留。")
                .setNegativeButton("取消", null).setPositiveButton("移除",
                        (d, i) -> commit(Action.REMOVE, item, ProviderSecrets.KEEP, null)));
    }

    private void switchTo(Entry item, Choice choice) {
        if (writing || !canModify()) return;
        String target = item.api() ? item.endpoint() : item.label();
        show(ui.dialog("切换到 " + item.label() + "？")
                .setMessage("项目和会话保持不变。继续发消息时，" + target + " 会收到当前对话所需的上下文。")
                .setNegativeButton("取消", null).setPositiveButton("切换", (d, i) -> {
                    boolean modified = !item.equals(state.profiles().find(item.id()));
                    commit(modified ? Action.SAVE_AND_USE : Action.USE, item, ProviderSecrets.KEEP, choice);
                }));
    }

    void choose(Entry item, String id, String level) {
        if (writing || !canModify()) return;
        var choice = new Choice(item.id(), id, level);
        if (!active(item)) { switchTo(item, choice); return; }
        if (!item.equals(state.profiles().active())) {
            commit(Action.SAVE_AND_USE, item, ProviderSecrets.KEEP, choice);
            return;
        }
        if (!state.settings().editable()) { ui.toast("当前配置不可写，请刷新后重试"); return; }
        host.act(s -> s.applyChoice(choice));
        modelPage = false;
        render(detailY);
    }

    private void commit(Action action, Entry item, ProviderSecrets input, Choice choice) {
        if (writing || !canModify()) return;
        writing = true;
        checkId++;
        checking = checkText = "";
        var current = dialog;
        page.enableSave(false);
        host.profile(action, item, input, choice, error -> {
            if (current != dialog) return;
            writing = false;
            if (!error.isEmpty()) {
                page.enableSave(true);
                ui.toast(error);
                return;
            }
            if (editor != null) editor.close();
            editor = null;
            modelPage = false;
            channel = action == Action.REMOVE ? "" : item.id();
            if (action == Action.SAVE) ui.toast("已保存");
            if (action == Action.REMOVE) ui.toast("已移除");
            render(channel.isEmpty() ? listY : 0);
        });
    }

    private void copyCode(CodexAccount.Login pending) {
        if (state == null || pending != state.account().login()) return;
        ClipData clip = ClipData.newPlainText("Codex", pending.code());
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
        clip.getDescription().setExtras(extras);
        host.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
        if (android.os.Build.VERSION.SDK_INT < 33) ui.toast("设备码已复制");
    }

    private void launch(CodexAccount.Login pending) {
        if (state == null || pending != state.account().login() || !CodexAccount.allowedUrl(pending.url())) return;
        try {
            host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(pending.url())).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (RuntimeException missing) { ui.toast("无法打开浏览器，请检查默认浏览器设置"); }
    }

    private void authenticate(String method) {
        if (state == null || state.profiles().api() || state.account().signedIn()) return;
        openBrowser = CodexAccount.BROWSER.equals(method);
        host.act(s -> {
            if (s.state().settingsReady() && !s.account.state().signedIn())
                s.account.begin(method, "", s.settings.state());
        });
    }

    private void provider() {
        var items = state.settings().providers();
        String current = state.settings().provider();
        var labels = new String[items.size()];
        int selected = -1;
        for (int i = 0; i < items.size(); i++) {
            var provider = items.get(i);
            labels[i] = provider.name() + (provider.name().equals(provider.id()) ? "" : " · " + provider.id());
            if (current.equals(provider.id())) selected = i;
        }
        show(ui.dialog("已配置的服务商").setSingleChoiceItems(labels, selected, (d, i) -> {
            d.dismiss();
            var selectedProvider = items.get(i);
            if (!current.equals(selectedProvider.id())) show(ui.dialog("切换到 " + selectedProvider.name() + "？")
                    .setMessage("新对话将使用该服务商。请确认你信任此服务商，并重新检查默认模型。")
                    .setNegativeButton("取消", null).setPositiveButton("切换", (confirm, code) ->
                            host.act(s -> s.settings.setProvider(selectedProvider))));
        }).setNegativeButton("取消", null));
    }
}
