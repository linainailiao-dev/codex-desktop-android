package com.ai.codex.nativechat;

import com.ai.codex.nativechat.provider.BpsGrant;
import com.ai.codex.nativechat.provider.ProviderDiscovery;
import com.ai.codex.nativechat.provider.ProviderJson;
import com.ai.codex.nativechat.provider.ProviderSecrets;

import static com.ai.codex.nativechat.provider.ProviderProfiles.*;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Transient direct-account draft. Checking permissions is explicit and never runs a generation. */
final class BpsEditor {
    private final ProviderPage page;
    private final ProviderScreen owner;
    private final Entry old;
    private final ProviderJson.Login login;
    private final CheckBox enabled;
    private final LinearLayout options;
    private final TextView status;
    private final View fetch, attach;
    private final Runnable onSave;
    private List<ProviderDiscovery.Item> catalog;
    private BpsGrant grant;
    private boolean busy, closed, remove;
    private int revision;

    BpsEditor(ProviderPage page, ProviderScreen owner, Entry old, ProviderJson.Login login,
              boolean suggested, Runnable onSave) {
        this.page = page;
        this.owner = owner;
        this.old = old;
        this.login = login;
        this.onSave = onSave;
        grant = login == null ? null : login.excel();
        var ui = page.ui;
        page.section("连接方式");
        boolean free = login != null && login.free();
        enabled = page.check(page.content, "BPS 直连", !free && (suggested || old != null && old.direct()));
        if (free) ui.enable(enabled, false);
        page.note(free ? BpsGrant.FREE : "仅连接 bps.openai.com，不需要 Sub2API 地址或 API Key。保存前会检查模型权限。", false);
        options = ui.column();
        page.content.addView(options, -1, -2);
        fetch = page.row(options, "读取 BPS 模型", "仅查看权限，不发送对话", "", () -> load(false));
        attach = page.row(options, "导入 Excel 授权 JSON", "补充或更新同一账号的直连授权", "", this::attach);
        fetch.setFilterTouchesWhenObscured(true);
        attach.setFilterTouchesWhenObscured(true);
        status = page.note(options, "", false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.note(options, "直连保留本地工具，关闭托管搜索和图片生成。授权过期后可在此更新。", false);
        enabled.setOnCheckedChangeListener((v, checked) -> {
            revision++;
            remove = false;
            busy(false);
            describe();
        });
        if (old != null && old.hasBpsGrant()) {
            var clear = page.check(page.content, "保存时移除此账号的 BPS 授权", false);
            clear.setOnCheckedChangeListener((button, checked) -> {
                if (checked) enabled.setChecked(false);
                remove = checked;
                ui.enable(enabled, !checked);
            });
        }
        describe();
    }

    private void describe() {
        options.setVisibility(enabled.isChecked() ? View.VISIBLE : View.GONE);
        if (!enabled.isChecked()) return;
        long expiry = grant != null ? grant.expiry() : old != null ? old.bpsExpires() : 0;
        if (expiry > 0 && expiry <= System.currentTimeMillis() / 1000L) {
            note(BpsGrant.EXPIRED, true);
            return;
        }
        if (catalog != null) {
            String names = String.join("、", catalog.subList(0, Math.min(catalog.size(), 3)).stream()
                    .map(ProviderDiscovery.Item::id).toArray(String[]::new));
            note("可用模型 " + catalog.size() + " 个 · " + names + (catalog.size() > 3 ? " 等" : ""), false);
        } else if (grant != null) note("已选择 Excel 授权" + until(expiry), false);
        else if (old != null && old.hasBpsGrant()) note("已保存直连授权" + until(expiry), false);
        else note("使用当前登录检查 BPS 权限。若未获授权，请导入同一账号的 Excel 授权 JSON。", false);
    }

    static String until(long seconds) {
        if (seconds <= 0 || seconds > 253402300799L) return "";
        return " · " + android.text.format.DateFormat.format("yyyy-MM-dd HH:mm", new java.util.Date(seconds * 1000L)) + " 到期";
    }

    private void note(String text, boolean error) {
        status.setTextColor(error ? page.ui.danger : page.ui.muted);
        status.setText(text);
    }

    private void attach() {
        if (closed || busy) return;
        int request = ++revision;
        owner.imports.excel(next -> {
            if (closed || request != revision) return;
            grant = next;
            catalog = null;
            describe();
        });
    }

    private ProviderSecrets input() {
        var nativeLogin = login != null && !login.excelOnly() ? login : null;
        return new ProviderSecrets("", null, nativeLogin, enabled.isChecked() ? grant : null);
    }

    private void busy(boolean value) {
        busy = value;
        page.ui.enable(fetch, !value);
        page.ui.enable(attach, !value);
        page.enableSave(!busy && owner.state().canEditCatalog());
    }

    boolean busy() { return busy; }

    private void load(boolean saveAfter) {
        if (busy || closed || !enabled.isChecked()) return;
        int request = ++revision;
        busy(true);
        note("正在读取 BPS 模型权限…", false);
        page.host.discoverBps(old, input(), result -> {
            if (closed || revision != request) return;
            busy(false);
            if (!result.error().isEmpty() || result.items().isEmpty()) {
                catalog = null;
                note(result.error().isEmpty() ? "此账号没有可用的 BPS 模型" : result.error(), true);
                return;
            }
            catalog = result.items();
            describe();
            if (saveAfter) onSave.run();
        });
    }

    void save(String id, String label) {
        if (closed || busy) return;
        boolean on = enabled.isChecked();
        if (!on && login != null && login.excelOnly()) {
            page.ui.toast("这是 Excel 专用授权，请开启 BPS 直连或选择 Codex 登录 JSON");
            return;
        }
        if (on && catalog == null) { load(true); return; }
        var specs = new LinkedHashMap<>(old == null ? Map.<String, Spec>of() : old.specs());
        var ids = new LinkedHashSet<String>();
        Gateway route = Gateway.NONE;
        if (on) {
            route = Gateway.DIRECT_BPS;
            for (var item : catalog) {
                ids.add(item.id());
                var previous = specs.getOrDefault(BPS_SPEC + item.id(), Spec.DEFAULT);
                String name = previous.name().isEmpty() && !item.name().equals(item.id()) ? item.name() : previous.name();
                specs.put(BPS_SPEC + item.id(), new Spec(name, previous.context() > 0 ? previous.context() : item.context(),
                        item.reasoning(), item.efforts(), item.defaultEffort(),
                        item.efforts().contains(previous.preferredEffort()) ? previous.preferredEffort() : ""));
            }
        } else if (old != null && old.hasBpsGrant() && !remove) {
            route = Gateway.PAUSED_BPS;
            ids.addAll(old.modelIds());
        }
        try { owner.save(checked(id, label, "", String.join("\n", ids), specs, false, route), input()); }
        catch (IllegalArgumentException invalid) { page.ui.toast(invalid.getMessage()); }
    }

    void close() { closed = true; revision++; grant = null; catalog = null; }
}
