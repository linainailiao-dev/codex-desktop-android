package com.ai.codex.nativechat;

import android.Manifest;
import android.app.Dialog;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import com.ai.codex.CodexDeviceFeatures;
import com.ai.codex.phone.PhoneControl;
import com.ai.codex.phone.PhoneSettingsActivity;
import com.ai.codex.phone.a11y.SkydiveDevice;
import java.io.File;

/** Shows observed grants. Only a user pressing Start or Connect can initiate a new Root connection. */
final class SkydivePermissions {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final PhoneControl phone;
    private final SharedPreferences prefs;
    private final Runnable connect, enablePhone, overlaySettings;
    private Dialog dialog;
    private TextView root, access, overlay, microphone, notifications, screen, current;
    private Switch prefer;
    private android.widget.RadioGroup modes;
    private static final String[] VALUES = {"ask", "task", "always"};
    private static final String[] TITLES = {"关键步骤先询问", "本任务可免确认", "始终免确认"};
    String modeLabel() { return TITLES[selectedMode()]; }
    private int selectedMode() {
        String current = phone.policies().getConfirmMode().getWire();
        for (int i=0; i<VALUES.length; i++) if (VALUES[i].equals(current)) return i;
        return 0;
    }
    private void confirmation(SettingsLayout page, LinearLayout body) {
        page.section(body, "免确认权限");
        modes = new android.widget.RadioGroup(host);
        modes.setBackground(ui.shape(ui.surface, 16, 0));
        ui.pad(modes, 10, 3, 10, 3);
        for (int i=0; i<TITLES.length; i++) {
            final int index = i;
            var button = new android.widget.RadioButton(host);
            button.setId(600 + i);
            button.setText(TITLES[i]);
            button.setTextColor(ui.ink);
            button.setTextSize(16);
            button.setFilterTouchesWhenObscured(true);
            button.setMinHeight(ui.dp(48));
            button.setOnClickListener(v -> {
                if (!phone.setPolicies(java.util.Map.of("confirmMode", VALUES[index])))
                    ui.toast("未能保存确认方式");
                modes.check(600 + selectedMode());
            });
            modes.addView(button, -1, -2);
        }
        modes.check(600 + selectedMode());
        body.addView(modes, page.itemParams());
        page.note(body, "同时用于手机任务和 Skydive。始终免确认会自动执行已允许的操作，包括输入和提交。禁止应用、受保护页面及系统授权仍生效。", false);
    }
    private boolean busy;

    SkydivePermissions(NativeChatActivity host, ChatStyle ui, Runnable connect, Runnable enablePhone, Runnable overlaySettings) {
        this.host = host;
        this.ui = ui;
        this.phone = PhoneControl.get(host);
        this.connect = connect;
        this.enablePhone = enablePhone;
        this.overlaySettings = overlaySettings;
        prefs = host.getSharedPreferences("skydive-controls", Context.MODE_PRIVATE);
    }

    boolean typingAllowed() { return prefs.getBoolean("allowTyping", false); }
    void rememberTyping(boolean allowed) { prefs.edit().putBoolean("allowTyping", allowed).apply(); }
    boolean prefersRoot() { return prefs.getBoolean("preferRoot", true); }
    boolean usingRoot() { return prefersRoot() && SkydiveDevice.rootReady(host); }
    boolean knownRoot() {
        return phone.getBackground().rootGrantSelected() || prefs.getBoolean("connectedBefore", false)
                || CodexDeviceFeatures.enabled(host, "root");
    }
    private static boolean suPresent() {
        String path = System.getenv("PATH");
        if (path == null) return false;
        for (var dir : path.split(":")) {
            if (!dir.startsWith("/")) continue;
            File su = new File(dir, "su");
            if (su.isFile() && su.canExecute()) return true;
        }
        return false;
    }
    boolean shouldConnect() {
        // A remembered preference or 'su' binary is a hint only. Actual readiness requires
        // the app's normal root handshake and a live, verified UID-0 peer.
        if (!prefersRoot() || prefs.getBoolean("retryManually", false)) return false;
        return knownRoot() || suPresent();
    }
    void connected(boolean success) {
        var edit = prefs.edit().putBoolean("retryManually", !success);
        if (success) edit.putBoolean("connectedBefore", true).putBoolean("preferRoot", true);
        edit.apply();
    }
    boolean hasMic() { return host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED; }
    boolean overlayReady() { return Settings.canDrawOverlays(host); }
    String summary() {
        if (!phone.isEnabled()) return "请先启用手机操控";
        if (usingRoot()) return !SkydiveDevice.accessibilityReady() && !overlayReady()
                ? "Root 已连接 · 请允许悬浮窗" : "已选择 Root · 自动使用";
        if (SkydiveDevice.accessibilityReady()) return "无障碍已连接 · 自动使用";
        if (!prefersRoot()) return "请开启无障碍";
        if (prefs.getBoolean("retryManually", false)) return "Root 上次未连接 · 点此重试或开启无障碍";
        return "开始时自动检测 · 优先 Root，其次无障碍";
    }
    private void launch(Intent intent) {
        try { host.startActivity(intent); }
        catch (RuntimeException error) { ui.toast("无法打开该系统页面，请在系统设置中查看"); }
    }
    private TextView row(SettingsLayout page, LinearLayout body, String title, Runnable click) {
        var item = page.item(body, click);
        item.setFilterTouchesWhenObscured(true);
        var labels = ui.column();
        labels.addView(ui.label(title, 16, ui.ink, true));
        var sub = ui.label("", 13, ui.muted, false);
        ui.pad(sub, 0, 4, 0, 0);
        labels.addView(sub);
        item.addView(labels, ui.flex());
        if (click != null) item.addView(page.chevron(), ui.dp(19), ui.dp(19));
        return sub;
    }

    void open() {
        if (dialog != null) return;
        dialog = new Dialog(host, ui.dark ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        var page = new SettingsLayout(ui);
        page.title("权限设置", "返回手机操控", this::close);
        var body = ui.column();
        page.scroll(body);
        current = ui.label("", 15, ui.accent, true);
        current.setBackground(ui.shape(ui.tint, 16, 0));
        ui.pad(current, 16, 14, 16, 14);
        body.addView(current, page.itemParams());
        confirmation(page, body);
        page.section(body, "触控通道");
        prefer = new Switch(host);
        prefer.setContentDescription("Root 优先");
        prefer.setChecked(prefersRoot());
        prefer.setFilterTouchesWhenObscured(true);
        prefer.setOnCheckedChangeListener((v, yes) -> {
            if (prefersRoot() == yes) return;
            prefs.edit().putBoolean("preferRoot", yes).remove("retryManually").apply();
            refresh(busy);
        });
        page.row(body, "Root 优先", "启动时自动连接，无法使用时改用已开启的无障碍。关闭后只用无障碍。",
                "", () -> { if (prefer.isEnabled()) prefer.performClick(); }, prefer).setFilterTouchesWhenObscured(true);
        root = row(page, body, "Root", () -> {
            if (busy || SkydiveService.status().active()) return;
            if (!phone.isEnabled()) { enablePhone.run(); return; }
            prefer.setChecked(true);
            if (SkydiveDevice.rootReady(host)) { ui.toast("Root 通道已连接"); return; }
            connect.run();
        });
        access = row(page, body, "无障碍", () -> launch(phone.accessibilitySettingsIntent()));
        overlay = row(page, body, "悬浮窗", overlaySettings);
        page.section(body, "屏幕与声音");
        screen = row(page, body, "屏幕共享", null);
        microphone = row(page, body, "麦克风", () -> launch(phone.appDetailsIntent()));
        notifications = row(page, body, "通知", () -> launch(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, host.getPackageName())));
        page.section(body, "应用与后台屏");
        page.row(body, "高级设置", "应用名单、后台屏、操作记录与敏感权限", "",
                () -> launch(new Intent(host, PhoneSettingsActivity.class)));
        page.note(body, "本页只记录偏好，不会保存系统录屏许可。Root 由本机管理器授权，授权失效后请手动重试。", false);
        dialog.setOnDismissListener(d -> { if (d == dialog) clear(); });
        refresh(false);
        page.show(dialog);
    }

    private void show(TextView view, String label) {
        if (!label.contentEquals(view.getText())) view.setText(label);
    }
    void refresh(boolean preparing) {
        if (dialog == null) return;
        busy = preparing;
        modes.check(600 + selectedMode());
        boolean active = SkydiveService.status().active();
        boolean a11y = SkydiveDevice.accessibilityReady();
        prefer.setEnabled(!preparing && !active);
        prefer.setChecked(prefersRoot());
        show(current, preparing ? "正在检测 Root 通道…" : summary());
        show(root, preparing ? "等待 Root 管理器" : SkydiveDevice.rootReady(host)
                ? "已连接 · 授权有效" : prefs.getBoolean("retryManually", false)
                ? "上次连接失败 · 点此重试" : knownRoot() ? "通道未连接 · 点此检查" : "点此授权或检查连接");
        show(access, a11y ? "已连接" : phone.a11yEnabledInSettings() ? "系统已开启，等待服务连接" : "未开启 · 点此设置");
        show(overlay, overlayReady() ? "已允许" : a11y ? "当前使用无障碍悬浮条，无需另行授权" : "未允许 · 单独使用 Root 时需要");
        show(screen, active ? "本次共享已获系统授权" : "每次新共享由系统询问，暂停后继续无需重选");
        show(microphone, hasMic() ? "已允许 · 仅主动开启语音时使用" : "未授权 · 文字任务不需要");
        show(notifications, host.getSystemService(NotificationManager.class).areNotificationsEnabled()
                ? "已允许 · 可在通知中暂停和结束" : "未允许 · 可用悬浮条控制");
    }
    private void clear() {
        dialog = null;
        root = access = overlay = microphone = notifications = screen = current = null;
        prefer = null;
        modes = null;
    }
    void close() {
        if (dialog != null) { var d = dialog; clear(); d.dismiss(); }
    }
}
