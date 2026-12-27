package com.ai.codex.nativechat;

import com.ai.codex.nativechat.provider.Model;
import com.ai.codex.nativechat.provider.ProviderJson;
import com.ai.codex.nativechat.provider.ProviderProfiles;
import com.ai.codex.nativechat.provider.ProviderSecrets;

import static com.ai.codex.nativechat.provider.ProviderProfiles.*;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.PersistableBundle;
import android.view.WindowManager;
import com.ai.codex.R;
import java.util.List;

/** Full-screen navigation independent of general preferences. Browsing never changes the active channel. */
final class ProviderScreen {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    final ProviderImport imports;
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
    private long checkId, renderId;

    ProviderScreen(NativeChatActivity host, ChatStyle ui) {
        this.host = host;
        this.ui = ui;
        imports = new ProviderImport(this, host, ui);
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
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(d -> { if (d == dialog) close(); });
        page.show(dialog);
        render(0);
    }

    void close() {
        if (dialog == null) return;
        imports.cancel();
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
        imports.cancel();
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

    void show(AlertDialog.Builder builder) {
        if (child != null) child.dismiss();
        child = builder.create();
        child.setOnDismissListener(d -> { if (d == child) child = null; });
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
                && old.canEditCatalog() == next.canEditCatalog()
                && old.anyWorking() == next.anyWorking() && old.phase() == next.phase() && old.model().equals(next.model())) return;
        if (!old.account().signedIn() && next.account().signedIn() && next.ready() && next.models().isEmpty())
            host.act(ChatSession::loadModels);
        if (writing) return;
        if (editor != null) editor.updateSave();
        else if (!modelPage) render(page.scroll.getScrollY());
    }

    private void render(int scrollY) {
        var entry = state.profiles().find(channel);
        if (channel.isEmpty()) list();
        else if (entry == null) {
            page.start("模型与供应商");
            if (state.profiles().error()) page.note(state.profiles().notice(), true);
            else page.note("正在读取渠道…", false);
        } else detail(entry);
        var surface = page;
        long revision = ++renderId;
        if (scrollY > 0) surface.scroll.post(() -> {
            if (page == surface && revision == renderId && editor == null && !modelPage)
                surface.scroll.scrollTo(0, scrollY);
        });
    }

    private boolean active(Entry entry) { return state.profiles().active().id().equals(entry.id()); }
    private String title(Entry entry) {
        if (!entry.primary()) return entry.label();
        return active(entry) && CodexAccount.KEY.equals(state.account().type()) ? "OpenAI API" : "OpenAI";
    }

    private void list() {
        page.start("模型与供应商");
        var refresh = ui.icon(R.drawable.ic_chat_refresh, "刷新账号和模型", this::refresh);
        ui.enable(refresh, !state.account().reading() && !state.account().busy() && !state.settings().loading()
                && !state.loadingModels() && state.account().login() == null);
        page.top.addView(refresh);
        if (state.profiles().error()) page.note(state.profiles().notice(), true);
        if (state.anyWorking()) page.note("任务运行中可添加模型和渠道，切换渠道需等任务结束。", false);
        else if (state.account().login() != null) page.note("请先完成或取消当前账号的登录。", false);
        page.section("订阅");
        for (var item : state.profiles().entries()) {
            if (item.keyed()) continue;
            if (item.direct()) {
                entry(item, item.expired() ? "BPS 直连 · 授权已过期" : "BPS 直连 · " + item.modelIds().size() + " 个模型");
                continue;
            }
            var account = state.account();
            boolean current = active(item);
            String info = item.primary() ? "ChatGPT 原有账号" : "ChatGPT";
            if (current) {
                if (!state.settings().provider().equals("openai")) info = state.settings().provider();
                else if (account.login() != null) info = "继续登录 ChatGPT";
                else if (account.loaded() && account.required() && !account.signedIn()) info = "点此登录 ChatGPT";
                else info = account.title();
            }
            entry(item, item.hasBpsGrant() ? info + " · BPS 已关闭" : info);
        }
        add("添加 ChatGPT 账号", "使用浏览器或设备码登录", false, false);
        var json = page.row("从 JSON 添加账号", "选择文件或粘贴 · ChatGPT、Excel / BPS、API Key", "",
                () -> { if (canEditCatalog()) imports.account(); });
        json.setFilterTouchesWhenObscured(true);
        ui.enable(json, state.canEditCatalog());
        page.section("官方 API");
        for (var item : state.profiles().entries())
            if (!item.sub2api() && OPENAI_URL.equals(item.endpoint())) apiRow(item);
        add("添加 OpenAI API Key", "连接 OpenAI 官方接口", true, true);
        page.section("Sub2API");
        for (var item : state.profiles().entries()) if (item.sub2api()) apiRow(item);
        var gateway = page.row("添加 Sub2API", "使用站点地址和 API Key 连接网关", "",
                () -> edit(null, true, false, true));
        ui.enable(gateway, state.canEditCatalog());
        page.section("自定义");
        for (var item : state.profiles().entries())
            if (item.keyed() && !item.sub2api() && !OPENAI_URL.equals(item.endpoint())) apiRow(item);
        add("添加渠道", "连接兼容 Responses API 的供应商", true, false);
    }

    private void refresh() {
        host.act(s -> {
            s.settings.refresh();
            s.account.refresh();
            if (s.state().profiles().api() || s.account.state().signedIn() || !s.account.state().required())
                s.loadModels();
        });
    }

    private void entry(Entry item, String info) {
        boolean current = active(item);
        if (current && (item.api() || state.account().signedIn()) && !state.model().isBlank())
            info += " · " + state.model();
        var remove = item.primary() ? null : ui.icon(R.drawable.ic_channel_trash,
                deleteLabel(item) + "「" + item.label() + "」", () -> remove(item));
        if (remove != null) {
            remove.setColorFilter(ui.danger);
            remove.setFilterTouchesWhenObscured(true);
            ui.enable(remove, state.canSwitchProvider());
        }
        page.row(page.content, title(item), info, current ? "当前" : "", () -> visit(item), remove);
    }

    private void apiRow(Entry item) {
        entry(item, (item.bps() ? "BPS 兼容 · " : "") + Uri.parse(item.endpoint()).getHost()
                + " · " + item.modelIds().size() + " 个模型");
    }

    private void add(String label, String detail, boolean api, boolean official) {
        var row = page.row(label, detail, "", () -> edit(null, api, official));
        ui.enable(row, state.canEditCatalog());
    }

    private void visit(Entry entry) {
        if (writing) return;
        imports.cancel();
        listY = page.scroll.getScrollY();
        channel = entry.id();
        detailY = 0;
        render(0);
        if (active(entry) && entry.sub2api()) host.act(s -> s.account.readQuota(false));
        if (active(entry) && !entry.api()) host.act(s -> {
            if (s.account.state().signedIn()) s.account.readQuota(false);
            if (s.state().models().isEmpty() && s.account.state().signedIn()) s.loadModels();
        });
    }

    private void edit(Entry old, boolean api, boolean official) {
        edit(old, api, official, old != null && old.sub2api());
    }

    private void edit(Entry old, boolean api, boolean official, boolean gateway) {
        if (writing || !canEditCatalog()) return;
        if (old != null && active(old) && !state.canSwitchProvider()) {
            if (old.api()) addModels(old);
            else ui.toast("请等待当前任务结束后修改登录设置");
            return;
        }
        if (channel.isEmpty()) listY = page.scroll.getScrollY();
        else detailY = page.scroll.getScrollY();
        imports.cancel();
        editor = new ProviderEditor(page, this, old, api, official, gateway, false);
    }

    private void addModels(Entry entry) {
        if (writing || !canEditCatalog() || !entry.api()) return;
        if (entry.modelIds().size() >= 100) { ui.toast("每个渠道最多添加 100 个模型"); return; }
        detailY = page.scroll.getScrollY();
        imports.cancel();
        editor = new ProviderEditor(page, this, entry, true, false, entry.sub2api(), true);
    }

    private boolean canEditCatalog() {
        if (state.canEditCatalog()) return true;
        ui.toast("请等待连接或登录操作完成");
        return false;
    }

    void importAccount(ProviderJson.Account input, boolean official, boolean gateway) {
        if (editor != null || !channel.isEmpty() || writing || !canEditCatalog()) return;
        edit(null, input.login() == null, official, gateway);
        if (editor != null) editor.applyImport(input, official);
    }

    private boolean canModify() {
        if (state.canSwitchProvider()) return true;
        ui.toast(state.account().login() != null ? "请先完成或取消登录" : "请等待当前任务和配置读取完成");
        return false;
    }

    private void detail(Entry item) {
        boolean active = active(item);
        page.start(title(item));
        if (!item.primary()) {
            if (!active || state.canSwitchProvider()) {
                page.edit(item.keyed() ? "编辑渠道" : "编辑账号",
                        () -> edit(item, item.keyed(), OPENAI_URL.equals(item.endpoint())));
            }
            var remove = ui.action("删除", ui.danger, 0, () -> remove(item));
            remove.setContentDescription(deleteLabel(item));
            remove.setFilterTouchesWhenObscured(true);
            ui.enable(remove, state.canSwitchProvider());
            page.top.addView(remove);
        }
        if (state.profiles().error()) page.note(state.profiles().notice(), true);
        if (active && state.phase() == ChatSession.Phase.CONNECTING) page.note("正在连接…", false);
        else if (state.anyWorking()) page.note("任务运行中可添加模型，修改当前连接需等任务结束。", false);
        if (!active) {
            page.primary("使用此" + (item.keyed() ? "渠道" : "账号"), () -> switchTo(item));
            page.enableSave(state.canSwitchProvider());
        }
        if (!item.primary() && !item.keyed()) {
            page.section("连接");
            var route = page.row("BPS 直连", item.expired() ? "授权已过期，点按更新 JSON"
                    : item.direct() ? "bps.openai.com" + BpsEditor.until(item.bpsExpires())
                    : item.hasBpsGrant() ? "已保存授权，点按重新开启" : "可使用此账号或导入 Excel 授权 JSON",
                    item.direct() ? "开启" : "关闭", () -> edit(item, false, false));
            ui.enable(route, state.canSwitchProvider());
            if (item.direct()) page.note("使用独立的 BPS 连接。切换协议后建议新建对话。", false);
        }
        if (item.keyed()) api(item);
        else if (!item.direct() && active) accountRows(state.account(), state.settings());
        else if (!item.direct()) page.note("切换到这个账号后，可登录、查看额度和选择默认模型。", false);
        boolean show = item.api() || active && (state.account().signedIn()
                || !state.account().required() || !state.settings().provider().equals("openai"));
        if (show) models(item);
    }

    private void api(Entry item) {
        page.section(active(item) ? "连接 · 当前渠道" : "连接");
        page.row("Base URL", item.endpoint(), "", null);
        Runnable editConnection = active(item) && !state.canSwitchProvider() ? null
                : () -> edit(item, true, OPENAI_URL.equals(item.endpoint()));
        page.row("API Key", item.hasHeaders() ? "已保存密钥和请求头" : "已保存", "", editConnection);
        var test = page.row(checking.equals(item.id()) ? "正在连接…" : "测试连接",
                checkText.isBlank() ? "读取此渠道的模型列表" : checkFailed ? "" : checkText, "", () -> check(item));
        ui.enable(test, checking.isEmpty());
        if (checkFailed && !checkText.isBlank()) page.note(checkText, true);
        if (item.sub2api()) {
            if (item.bps()) page.row("BPS 兼容模式", "HTTP 流式对话 · 上游路由由站点决定", "开启", editConnection);
            if (active(item))
                page.row("Sub2API 用量与余额", QuotaDialog.summary(state.account()), "", host::quota);
            else page.note("使用此渠道后，可从这里或聊天框的圆环查看余额和限额。", false);
        }
    }

    private void check(Entry item) {
        if (!checking.isEmpty() || writing) return;
        checking = item.id();
        checkText = "";
        long attempt = ++checkId;
        render(page.scroll.getScrollY());
        host.discover(item, item.endpoint(), ProviderSecrets.KEEP, false, result -> {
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
        if (item.api()) {
            var add = page.action("添加模型", ui.accent, () -> addModels(item));
            ui.enable(add, state.canEditCatalog());
        } else if (active(item) && !models.isEmpty()) {
            var reload = page.action(state.loadingModels() ? "正在读取模型…" : "刷新模型列表", ui.accent,
                    () -> host.act(ChatSession::loadModels));
            ui.enable(reload, state.canChooseModel() && !state.loadingModels());
        }
        if (models.isEmpty()) {
            var retry = page.action(state.loadingModels() ? "正在读取模型…" : "重新获取模型",
                    ui.accent, () -> host.act(ChatSession::loadModels));
            ui.enable(retry, !state.loadingModels());
            return;
        }
        String configured = active(item) ? state.settings().get(ChatSettings.MODEL) : "";
        var current = active(item) ? state.currentModel() : null;
        if (active(item)) {
            String label = configured.isEmpty() ? "跟随后端" : configured;
            for (var option : models) if (option.id().equals(configured) && !option.name().isBlank()) label = option.name();
            var defaults = page.row("默认模型", label, "", () -> defaultModel(item, models, configured));
            ui.enable(defaults, state.canSwitchProvider() && state.settings().editable());
        }
        for (var model : models) {
            var spec = item.spec(model.id());
            String label = model.name().isBlank() ? model.id() : model.name();
            var info = new java.util.StringJoiner(" · ");
            if (!label.equals(model.id())) info.add(model.id());
            if (spec.context() > 0) info.add("上下文 " + ProviderModelForm.tokens(spec.context()));
            if (!spec.preferredEffort().isEmpty() && model.efforts().contains(spec.preferredEffort()))
                info.add("思考强度 " + SettingsSheet.effort(spec.preferredEffort()));
            else if (!model.efforts().isEmpty()) info.add("支持思考强度");
            boolean selected = active(item) && (configured.isEmpty() ? model.preferred() : configured.equals(model.id()));
            String status = model.equals(current) ? (selected ? "当前 · 默认" : "当前") : selected ? "默认" : "";
            page.row(label, info.toString(), status, () -> {
                if (writing) return;
                detailY = page.scroll.getScrollY();
                modelPage = true;
                new ProviderModelForm(page, this, item, model);
            });
        }
        if (active(item) && !state.settings().status().isEmpty())
            page.note(state.settings().status(), state.settings().failed());
    }

    private void defaultModel(Entry item, List<Model> models, String configured) {
        if (writing || !canModify() || !active(item)) return;
        int offset = item.api() ? 0 : 1;
        var labels = new String[models.size() + offset];
        if (offset != 0) labels[0] = "跟随后端默认模型";
        int selected = configured.isEmpty() && offset != 0 ? 0 : -1;
        for (int i = 0; i < models.size(); i++) {
            var option = models.get(i);
            labels[i + offset] = option.name().isBlank() || option.name().equals(option.id())
                    ? option.id() : option.name() + " · " + option.id();
            if (configured.equals(option.id())) selected = i + offset;
        }
        var version = state.settings().version();
        show(ui.dialog("选择默认模型").setSingleChoiceItems(labels, selected, (dialog, index) -> {
            dialog.dismiss();
            if (!showing() || !canModify() || !item.equals(state.profiles().active())) return;
            var model = index < offset ? null : models.get(index - offset);
            String id = model == null ? "" : model.id();
            if (id.equals(configured)) return;
            String effort = item.spec(id).preferredEffort();
            String level = model != null && model.efforts().contains(effort) ? effort : "";
            host.act(s -> s.saveModel(version, id, level));
        }).setNegativeButton("取消", null));
    }

    private void accountRows(CodexAccount.State account, ChatSettings.State config) {
        boolean enable = state.settingsReady() && config.loaded() && !config.loading() && !account.reading();
        page.section("当前账号");
        if (!account.status().isEmpty()) page.note(account.status(), account.failed());
        if (state.profiles().active().primary() && (config.providers().size() > 1 || !config.provider().equals("openai"))) {
            var row = page.row("原有配置中的服务商", config.provider(), "", this::provider);
            ui.enable(row, enable && config.canChangeProvider() && account.login() == null);
        }
        var pendingLogin = account.login();
        if (pendingLogin != null) {
            if (!pendingLogin.code().isEmpty()) {
                page.row(pendingLogin.code(), "仅在自己发起的官方登录页面输入",
                        "复制", () -> copyCode(pendingLogin));
            }
            page.action("在浏览器中继续登录", ui.accent, () -> launch(pendingLogin));
            page.action("取消登录", ui.danger, () -> host.act(s -> s.account.cancel()));
        } else if (account.signedIn()) {
            String details = String.join("  ", account.planName(), account.workspace()).strip();
            page.row(account.title(), details, "", null);
            page.row("剩余额度", QuotaDialog.summary(account), "", host::quota);
            var signOut = page.action("退出登录", ui.danger, () -> show(ui.dialog("退出当前账号？")
                    .setMessage(state.profiles().active().primary() ? "原有账号与桌面版共用登录。退出后需要重新登录。"
                            : "退出后仍保留账号条目，稍后可以重新登录。")
                    .setNegativeButton("取消", null).setPositiveButton("退出", (d, i) -> host.act(s -> {
                        if (s.state().settingsReady()) s.account.logout();
                    }))));
            ui.enable(signOut, enable);
        } else if (!account.loaded()) {
            page.row(account.reading() ? "正在读取账号…" : "重新读取账号",
                    "", "", () -> host.act(s -> s.account.refresh()));
        } else if (!config.provider().equals("openai") || "api".equals(config.get("forced_login_method"))) {
            page.row("当前配置未开启 ChatGPT 登录", "可在「模型与供应商」添加独立账号", "", null);
        } else {
            var browser = page.row("使用 ChatGPT 登录", "在浏览器中授权", "",
                    () -> authenticate(CodexAccount.BROWSER));
            var device = page.row("使用设备码登录", "在另一台设备上完成授权", "",
                    () -> authenticate(CodexAccount.DEVICE));
            ui.enable(browser, enable);
            ui.enable(device, enable);
        }
        if (account.busy()) page.note("正在处理账号请求…", false);
    }

    void appendModels(Entry original, Entry edited) {
        if (writing || !showing()) return;
        if (!original.equals(state.profiles().find(original.id())) || !edited.appendsTo(original)) {
            ui.toast("模型列表已更新，请重新打开添加页面");
            return;
        }
        commit(Action.ADD_MODELS, edited, ProviderSecrets.KEEP);
    }

    void save(Entry entry, ProviderSecrets input) {
        boolean append = ProviderSecrets.KEEP.equals(input) && entry.appendsTo(state.profiles().find(entry.id()));
        commit(append ? Action.ADD_MODELS : Action.SAVE, entry, input);
    }

    private static String deleteLabel(Entry item) { return item.keyed() ? "删除渠道" : "删除账号"; }

    private void remove(Entry item) {
        if (item.primary() || writing || !canModify()) return;
        boolean current = active(item);
        if (channel.isEmpty()) listY = page.scroll.getScrollY();
        String data = item.keyed() ? "API Key、请求头和渠道设置"
                : item.hasBpsGrant() ? "登录信息、BPS 授权和账号设置" : "登录信息和账号设置";
        String message = "将删除本机保存的" + data + "。"
                + (current ? "删除后会切回原有账号。" : "")
                + "\n\n项目和会话记录会保留。" + (item.keyed() ? "" : "不会注销服务商账号。");
        show(ui.dialog("删除「" + item.label() + "」？")
                .setMessage(message)
                .setNegativeButton("取消", null).setPositiveButton(deleteLabel(item), (d, i) -> {
                    if (!showing()) return;
                    if (!item.equals(state.profiles().find(item.id())) || current != active(item)) {
                        ui.toast("账号状态已变化，请重新选择");
                        return;
                    }
                    imports.cancel();
                    commit(Action.REMOVE, item, ProviderSecrets.KEEP);
                }));
        var confirm = child.getButton(AlertDialog.BUTTON_POSITIVE);
        confirm.setTextColor(ui.danger);
        confirm.setFilterTouchesWhenObscured(true);
    }

    private void switchTo(Entry item) {
        if (writing || !canModify()) return;
        if (item.direct() && item.expired()) { edit(item, false, false); return; }
        String target = item.direct() ? "bps.openai.com" : item.keyed() ? item.endpoint() : item.label();
        show(ui.dialog("切换到 " + item.label() + "？")
                .setMessage("项目和会话保持不变。继续发消息时，" + target + " 会收到当前对话所需的上下文。")
                .setNegativeButton("取消", null).setPositiveButton("切换",
                        (d, i) -> commit(Action.USE, item, ProviderSecrets.KEEP)));
    }

    void saveSettings(Entry original, Entry edited) {
        if (writing || !showing()) return;
        if (!original.equals(state.profiles().find(original.id()))) {
            ui.toast("渠道配置已更新，请重新打开模型详情");
            return;
        }
        if (edited.equals(original)) { back(); ui.toast("设置未变化"); return; }
        commit(Action.SAVE_MODEL, edited, ProviderSecrets.KEEP);
    }

    private void commit(Action action, Entry item, ProviderSecrets input) {
        boolean reconnect = action == Action.REMOVE || action == Action.USE || action == Action.SAVE && active(item);
        if (writing || !(reconnect ? canModify() : canEditCatalog())) return;
        writing = true;
        checkId++;
        checking = checkText = "";
        var current = dialog;
        page.enableSave(false);
        host.profile(action, item, input, error -> {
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
            if (action == Action.ADD_MODELS) ui.toast("已添加模型");
            if (action == Action.SAVE_MODEL && !state.profiles().error()) ui.toast("已保存设置");
            if (action == Action.REMOVE && !state.profiles().error())
                ui.toast(item.keyed() ? "已删除渠道" : "已删除账号");
            render(channel.isEmpty() ? listY : (action == Action.SAVE_MODEL || action == Action.ADD_MODELS) ? detailY : 0);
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
