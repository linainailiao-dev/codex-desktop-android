package com.ai.codex.nativechat;

import com.ai.codex.nativechat.skydive.SkydiveEffort;
import com.ai.codex.nativechat.skydive.SkydiveOptions;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import com.ai.codex.R;
import com.ai.codex.phone.PhoneControl;
import com.ai.codex.phone.a11y.SkydiveDevice;

/** Native Settings > 手机操控. Each share needs a fresh local confirmation and projection grant. */
final class SkydivePanel {
    static final int PROJECTION = 368, MICROPHONE = 369;
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final PhoneControl phone;
    private final SkydivePermissions permissions;
    private Dialog dialog;
    private AlertDialog prompt;
    private ChatSession.State state;
    private SettingsLayout page;
    private LinearLayout body, options, controls, typingRow;
    private EditText task;
    private TextView status, stats, start, pause, route, account, effortStatus;
    private SettingsTabs effortTabs, qualityTabs;
    private TextView speedStatus, qualityStatus;
    private android.widget.ImageView speedIcon;
    private Switch fast;
    private SkydiveOptions.Size displaySize;
    private SkydiveOptions.Quality quality;
    private SkydiveEffort selection;
    private Switch touch, keyboard, microphone, master;
    private boolean requested, selectedRoot, visible = true;
    private volatile long request;
    private volatile boolean preparing;
    private String selectedId = "";

    SkydivePanel(NativeChatActivity host, ChatStyle ui) {
        this.host = host;
        this.ui = ui;
        phone = PhoneControl.get(host);
        permissions = new SkydivePermissions(host, ui, () -> connectRoot(false), this::changeMaster, this::overlaySettings);
    }

    void open(ChatSession.State current) {
        if (dialog != null || current == null) return;
        state = current;
        dialog = new Dialog(host, ui.dark ? android.R.style.Theme_Material_NoActionBar :
                android.R.style.Theme_Material_Light_NoActionBar);
        page = new SettingsLayout(ui);
        page.title("手机操控", "返回设置", this::close);
        page.top.addView(ui.icon(R.drawable.ic_chat_shield, "权限设置", () -> {
            if (!preparing && !requested) permissions.open();
        }));
        body = ui.column();
        page.scroll(body);
        var card = ui.column();
        card.setBackground(ui.shape(ui.tint, 20, 0));
        ui.pad(card, 18, 16, 18, 16);
        body.addView(card, page.itemParams());
        var heading = ui.label("Skydive  ·  实时看屏", 14, ui.accent, true);
        card.addView(heading);
        status = ui.label("", 19, ui.ink, true);
        ui.pad(status, 0, 6, 0, 4);
        card.addView(status);
        stats = ui.label("", 13, ui.muted, false);
        card.addView(stats);

        var history = ui.action("最近操作", ui.accent, ui.surface, this::history);
        body.addView(history, page.itemParams());
        page.section(body, "本次任务");
        task = new EditText(host);
        task.setSaveEnabled(false);
        task.setTextColor(ui.ink);
        task.setHintTextColor(ui.muted);
        task.setHint("告诉 Skydive 要做什么，例如「用双指放大地图」");
        task.setBackground(ui.shape(ui.surface, 16, 0));
        task.setTextSize(16);
        task.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        task.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        task.setFilters(new InputFilter[] { new InputFilter.LengthFilter(4000) });
        task.setMinLines(2);
        task.setMaxLines(5);
        ui.pad(task, 16, 12, 16, 12);
        body.addView(task, page.itemParams());
        var chosen = SkydiveOptions.read(host);
        addEffort(chosen.effort());
        addSpeed(chosen.speed());
        addQuality(chosen.quality());
        page.note(body, "开始后将主屏画面和任务发给 ChatGPT。开启麦克风会同时发送声音。请避开私人内容，建议先停止其他录屏。", false);
        start = page.button("开始共享", this::begin);
        body.addView(start, page.itemParams());
        controls = ui.row();
        pause = ui.action("暂停", ui.accent, ui.tint, () ->
                SkydiveService.control(SkydiveService.status().paused() ? "resume" : "pause"));
        controls.addView(pause, ui.flex());
        controls.addView(new View(host), ui.dp(8), 1);
        controls.addView(ui.action("结束共享", ui.danger, ui.surface, () -> SkydiveService.control("stop")), ui.flex());
        body.addView(controls, page.itemParams());
        options = ui.column();
        body.addView(options, -1, -2);
        page.section(options, "连接与权限");
        master = toggle("启用手机操控", "全局开关，关闭后停止手机操作", phone.isEnabled());
        master.setOnClickListener(v -> changeMaster());
        route = summary("权限设置", () -> {
            if (!preparing && !requested) permissions.open();
        });
        account = summary("ChatGPT 账号", host::providers);
        touch = toggle("允许触控", "点按、滑动、拖动和多指缩放", true);
        keyboard = new Switch(host);
        keyboard.setContentDescription("允许文字输入");
        keyboard.setFilterTouchesWhenObscured(true);
        keyboard.setChecked(permissions.typingAllowed());
        // Only a physical switch change updates the preference. A view-only session,
        // service shutdown or an activity recreation must never erase the user's choice.
        keyboard.setOnClickListener(v -> {
            boolean allowed = keyboard.isChecked();
            permissions.rememberTyping(allowed);
            if (SkydiveService.status().active()) SkydiveService.typingEnabled(allowed);
            ui.toast(allowed ? "已记住文字输入权限" : "已关闭文字输入");
        });
        touch.setOnCheckedChangeListener((v, checked) -> {
            keyboard.setChecked(checked && permissions.typingAllowed());
            keyboard.setEnabled(checked);
        });
        microphone = toggle("麦克风", "开启后可直接说话，默认只发送任务文字和画面", false);
        typingRow = page.row(body, "允许文字输入", "用于搜索、编辑和提交文字。选择保存在本机，关闭后立即停用。",
                "", () -> { if (keyboard.isEnabled()) keyboard.performClick(); }, keyboard);
        typingRow.setFilterTouchesWhenObscured(true);
        page.note(body, "这是非官方 Android 适配，需有 Skydive 访问权限的 ChatGPT 账号。共享整个主屏，视频和可选的麦克风音频会发送给 ChatGPT，可能消耗账号额度。请先收起敏感内容和通知。", false);
        page.note(body, "开始后会切回上一应用。用悬浮条暂停或停止，回到这里可以追加任务。锁屏或旋转会结束本次连接。", false);
        dialog.setOnDismissListener(d -> { if (d == dialog) clear(); });
        update();
        page.show(dialog);
        main.post(poll);
    }

    private void addEffort(SkydiveEffort initial) {
        selection = initial;
        var heading = ui.row();
        ui.pad(heading, 4, 14, 4, 6);
        var title = ui.label("思考强度", 14, ui.muted, true);
        title.setAccessibilityHeading(true);
        heading.addView(title);
        effortStatus = ui.label("", 13, ui.accent, true);
        effortStatus.setGravity(android.view.Gravity.END);
        ui.pad(effortStatus, 8, 0, 0, 0);
        heading.addView(effortStatus, ui.flex());
        body.addView(heading, -1, -2);
        var levels = SkydiveEffort.values();
        String[] labels = new String[levels.length];
        for (int i = 0; i < levels.length; i++) labels[i] = levels[i].label();
        effortTabs = new SettingsTabs(ui, labels, selection.ordinal(), i -> {
            selection = levels[i];
            selection.save(host);
            refreshEffort();
        });
        effortTabs.setFilterTouchesWhenObscured(true);
        for (int i = 0; i < levels.length; i++)
            effortTabs.getChildAt(i).setContentDescription("思考强度 " + labels[i]);
        body.addView(effortTabs, -1, ui.dp(50));
    }

    private void refreshEffort() {
        var requestedLevel = SkydiveService.requestedEffort();
        var reportedLevel = SkydiveService.reportedEffort();
        String detail;
        if (requestedLevel == null) {
            detail = selection.label() + " · 自动保存";
        } else {
            detail = reportedLevel == null ? "本次请求 " + requestedLevel.label()
                    : "服务端返回 " + reportedLevel.label();
            if (selection != requestedLevel || reportedLevel != null && selection != reportedLevel)
                detail += " · 下次共享 " + selection.label();
        }
        show(effortStatus, detail);
        effortStatus.setTextColor(EffortSlider.color(ui, selection.wire));
        effortTabs.setEnabled(!preparing && !requested);
    }

    private SkydiveOptions.Speed selectedSpeed() {
        return fast.isChecked() ? SkydiveOptions.Speed.FAST : SkydiveOptions.Speed.STANDARD;
    }

    private void addSpeed(SkydiveOptions.Speed initial) {
        fast = new Switch(host);
        fast.setSaveEnabled(false);
        fast.setContentDescription("快速模式");
        fast.setChecked(initial == SkydiveOptions.Speed.FAST);
        fast.setFilterTouchesWhenObscured(true);
        var item = page.item(body, () -> { if (fast.isEnabled()) fast.performClick(); });
        item.setFilterTouchesWhenObscured(true);
        ui.pad(item, 13, 7, 8, 7);
        speedIcon = ui.glyph(R.drawable.ic_chat_bolt, ui.accent);
        item.addView(speedIcon, ui.dp(20), ui.dp(20));
        var labels = ui.column();
        ui.pad(labels, 9, 0, 6, 0);
        labels.addView(ui.label("快速模式", 16, ui.ink, true));
        speedStatus = ui.label("", 13, ui.muted, false);
        ui.pad(speedStatus, 0, 2, 0, 0);
        labels.addView(speedStatus);
        item.addView(labels, ui.flex());
        item.addView(fast, ui.dp(50), ui.dp(48));
        fast.setOnCheckedChangeListener((button, enabled) -> {
            selectedSpeed().save(host);
            refreshSpeed();
        });
    }

    private void refreshSpeed() {
        var speed = selectedSpeed();
        var current = SkydiveService.requestedSpeed();
        var reported = SkydiveService.reportedSpeed();
        String hint;
        if (current == null) {
            hint = speed == SkydiveOptions.Speed.FAST ? "加速响应 · 保留思考强度" : "标准速度 · 开启后请求加速";
        } else {
            hint = reported != null ? "服务端返回 " + reported.label : "本次请求 " + current.label;
            if (current != speed || reported != null && reported != speed)
                hint += " · 下次共享 " + speed.label;
        }
        show(speedStatus, hint);
        fast.setEnabled(!preparing && !requested);
        int icon = fast.isChecked() ? R.drawable.ic_chat_bolt : R.drawable.ic_chat_bolt_off;
        if (!Integer.valueOf(icon).equals(speedIcon.getTag())) {
            speedIcon.setTag(icon);
            speedIcon.setImageResource(icon);
            speedIcon.setColorFilter(fast.isChecked() ? ui.accent : ui.muted);
        }
    }

    private void addQuality(SkydiveOptions.Quality initial) {
        displaySize = SkydiveOptions.Size.display(host);
        quality = initial;
        var heading = ui.row();
        ui.pad(heading, 4, 14, 4, 6);
        var label = ui.label("分辨率压缩", 14, ui.muted, true);
        label.setAccessibilityHeading(true);
        heading.addView(label);
        qualityStatus = ui.label("", 13, ui.accent, true);
        qualityStatus.setGravity(android.view.Gravity.END);
        ui.pad(qualityStatus, 8, 0, 0, 0);
        heading.addView(qualityStatus, ui.flex());
        body.addView(heading, -1, -2);
        var levels = SkydiveOptions.Quality.values();
        String[] labels = new String[levels.length];
        for (int i = 0; i < levels.length; i++) labels[i] = levels[i].label;
        qualityTabs = new SettingsTabs(ui, labels, quality.ordinal(), i -> {
            quality = levels[i];
            quality.save(host);
            SkydiveService.changeQuality(quality);
            refreshQuality();
        });
        qualityTabs.setFilterTouchesWhenObscured(true);
        for (int i = 0; i < levels.length; i++) {
            var option = levels[i];
            qualityTabs.getChildAt(i).setContentDescription(
                    option.label + " · " + option.fit(displaySize).label() + " 像素");
        }
        body.addView(qualityTabs, -1, ui.dp(50));
    }

    private void refreshQuality() {
        var selected = quality.fit(displaySize);
        var active = SkydiveService.activeQuality();
        var sent = SkydiveService.lastEncodedSize();
        boolean busy = SkydiveService.changingSize();
        String hint;
        if (active == null) hint = "采集目标 " + selected.label();
        else if (busy) hint = "调整中 · " + selected.label();
        else {
            hint = sent == null ? "采集目标 " + active.fit(displaySize).label() : "上次发送 " + sent.label();
            if (active != quality) hint += " · 下次共享 " + quality.label;
        }
        show(qualityStatus, hint);
        boolean canPick = !preparing && !requested && !busy &&
                (active == null || Build.VERSION.SDK_INT < 31 || SkydiveService.canResize());
        qualityTabs.setEnabled(canPick);
        qualityTabs.setAlpha(canPick ? 1f : .55f);
    }

    private void history() {
        if (prompt != null) prompt.dismiss();
        String lines = SkydiveService.recentActions();
        var builder = new AlertDialog.Builder(host).setTitle("最近操作")
                .setMessage(lines.isEmpty() ? "还没有动作记录。这里仅显示本次或上次共享的最近 40 条操作。" : lines)
                .setPositiveButton("关闭", null);
        if (!lines.isEmpty()) builder.setNeutralButton("复制记录", (d, i) -> ui.copy(lines));
        prompt = builder.show();
    }

    private TextView summary(String name, Runnable click) {
        var item = page.item(options, click);
        var group = ui.column();
        group.addView(ui.label(name, 16, ui.ink, true));
        var hint = ui.label("", 13, ui.muted, false);
        ui.pad(hint, 0, 3, 0, 0);
        group.addView(hint);
        item.addView(group, ui.flex());
        item.addView(page.chevron(), ui.dp(19), ui.dp(19));
        item.setFilterTouchesWhenObscured(true);
        return hint;
    }
    private Switch toggle(String title, String hint, boolean initial) {
        var control = new Switch(host);
        control.setFilterTouchesWhenObscured(true);
        control.setContentDescription(title);
        control.setChecked(initial);
        var item = page.row(options, title, hint, "", () -> { if (control.isEnabled()) control.performClick(); }, control);
        item.setFilterTouchesWhenObscured(true);
        return control;
    }
    private void ask(String title, String details, String ok, Runnable run) {
        if (prompt != null) prompt.dismiss();
        prompt = new AlertDialog.Builder(host).setTitle(title).setMessage(details)
                .setNegativeButton("取消", null).setPositiveButton(ok, (d, i) -> run.run()).show();
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }
    private void changeMaster() {
        master.setChecked(phone.isEnabled());
        if (phone.isEnabled()) {
            ask("关闭手机操控？", "正在执行的手机任务和屏幕共享都会结束。", "关闭", () -> phone.setEnabled(false));
        } else {
            ask("启用手机操控？", "允许手机任务使用你在本机授权的操作通道。实时共享每次都需要另行同意。", "开启", () -> phone.setEnabled(true));
        }
    }
    private void overlaySettings() {
        try { host.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + host.getPackageName()))); }
        catch (RuntimeException noPage) { ui.toast("请到系统设置中允许本应用显示悬浮窗"); }
    }
    private void connectRoot(boolean resumeStart) {
        if (preparing || requested || dialog == null) return;
        preparing = true;
        long id = ++request;
        update();
        new Thread(() -> {
            boolean ok;
            try { ok = SkydiveDevice.requestRoot(host, () -> request == id && preparing); }
            catch (Exception ignored) { ok = false; }
            boolean result = ok;
            main.post(() -> {
                if (request != id || dialog == null) return;
                preparing = false;
                boolean ready = result && SkydiveDevice.rootReady(host);
                if (phone.isEnabled()) permissions.connected(ready);
                update();
                if (resumeStart) {
                    if (!ready && SkydiveDevice.accessibilityReady()) ui.toast("Root 未连接，自动使用无障碍");
                    continueStart();
                } else ui.toast(ready ? "Root 已连接" : "Root 未连接，请检查授权或使用无障碍");
            });
        }, "phone-root-consent").start();
    }
    private boolean login() {
        return !state.profiles().active().api() && CodexAccount.BROWSER.equals(state.account().type());
    }
    boolean focused() {
        return dialog != null && dialog.isShowing() && dialog.getWindow().getDecorView().hasWindowFocus();
    }
    void backgrounded() {
        if (dialog == null || task == null || !task.hasFocus()) return;
        task.clearFocus();
        page.root.requestFocus();
        var insets = dialog.getWindow().getInsetsController();
        if (insets != null) insets.hide(android.view.WindowInsets.Type.ime());
    }

    private void begin() {
        if (requested || preparing || dialog == null) return;
        var line = task.getText().toString().strip();
        backgrounded();
        if (SkydiveService.status().active()) {
            if (line.isBlank() && !SkydiveService.canContinue()) { ui.toast("请先填写要追加的任务"); return; }
            if (SkydiveService.type(line)) { task.setText(""); host.moveTaskToBack(true); }
            else ui.toast("请等待会话就绪、继续共享或等待前一条指令发出");
            return;
        }
        if (!phone.isEnabled()) { changeMaster(); return; }
        if (!login()) { ui.toast("请切换到已登录的 ChatGPT 账号"); host.providers(); return; }
        if (line.isBlank() && !microphone.isChecked()) { task.requestFocus(); ui.toast("请填写任务，或开启麦克风"); return; }
        selectedId = state.profiles().active().id();
        // Reuse a verified live connection. Reconnect on Start, never during polling.
        if (!permissions.usingRoot() && permissions.shouldConnect()) {
            connectRoot(true);
            return;
        }
        continueStart();
    }
    private void continueStart() {
        if (dialog == null || preparing || requested || host.isFinishing() || host.isDestroyed() ||
                SkydiveService.status().active()) return;
        if (!selectedId.equals(state.profiles().active().id()) || !login()) {
            ui.toast("账号已变化，请重新开始");
            return;
        }
        selectedRoot = permissions.usingRoot();
        var reason = SkydiveDevice.unavailable(host, selectedRoot);
        if (reason != null) {
            ui.toast(reason);
            if (!SkydiveDevice.accessibilityReady() && phone.isEnabled()) permissions.open();
            return;
        }
        requested = true;
        update();
        if (microphone.isChecked() && !permissions.hasMic()) {
            try { host.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MICROPHONE); }
            catch (RuntimeException unavailable) { microphoneResult(false); }
        } else project();
    }
    void microphoneResult(boolean granted) {
        if (!requested || dialog == null) return;
        if (granted) project();
        else { requested = false; microphone.setChecked(false); ui.toast("未授权麦克风，可填写文字任务后重新开始"); update(); }
    }
    private void project() {
        try {
            var manager = host.getSystemService(MediaProjectionManager.class);
            var intent = Build.VERSION.SDK_INT >= 34
                    ? manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                    : manager.createScreenCaptureIntent();
            host.startActivityForResult(intent, PROJECTION);
        } catch (RuntimeException unavailable) { requested = false; update(); ui.toast("系统无法启动屏幕共享"); }
    }
    void projection(int result, Intent data) {
        if (!requested || dialog == null) return;
        requested = false;
        if (result == Activity.RESULT_OK && data != null) {
            if (!selectedId.equals(state.profiles().active().id()) || !login() ||
                    selectedRoot != permissions.usingRoot() || SkydiveDevice.unavailable(host, selectedRoot) != null)
                ui.toast("账号或操控通道已变化，请重新开始");
            else if (SkydiveService.start(host, state.profiles().active(), data, selectedRoot,
                    microphone.isChecked(), touch.isChecked(), touch.isChecked() && keyboard.isChecked(),
                    task.getText().toString().strip())) task.setText("");
            else ui.toast("本次共享未能启动");
        } else ui.toast("已取消屏幕共享");
        update();
    }
    void hostVisible(boolean shown) {
        visible = shown;
        main.removeCallbacks(poll);
        if (shown && dialog != null) main.post(poll);
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (dialog == null || !visible) return;
            if (dialog.isShowing() && dialog.getWindow().getDecorView().hasWindowFocus()) update();
            else permissions.refresh(preparing);
            main.postDelayed(this, SkydiveService.status().active() || preparing ? 720L : 2500L);
        }
    };
    private static void show(TextView label, String text) {
        if (!text.contentEquals(label.getText())) label.setText(text);
    }
    private void update() {
        if (dialog == null) return;
        var now = SkydiveService.status();
        boolean enabled = phone.isEnabled();
        permissions.refresh(preparing);
        boolean root = now.active() ? now.root() : permissions.usingRoot();
        boolean access = SkydiveDevice.accessibilityReady();
        String channel = root ? "Root" : access ? "无障碍" : "未连接";
        controls.setVisibility(now.active() ? View.VISIBLE : View.GONE);
        options.setVisibility(now.active() ? View.GONE : View.VISIBLE);
        refreshEffort();
        refreshSpeed();
        refreshQuality();
        show(status, now.message());
        show(stats, now.active() ? channel + (now.touch() ? " · 允许触控" : " · 仅看屏") +
                (now.voice() ? " · 语音" : "") + " · " + now.frames() + " 帧 · " + now.bytes() / 1024 + " KB" :
                (permissions.prefersRoot() ? "Root 优先  ·  " : "仅无障碍  ·  ") +
                (enabled ? (root || access ? "当前通道 " + channel : "启动时自动检测") : "手机操控已关闭")
                        + (now.frames() > 0 ? "\n上次发出 " + now.frames() + " 帧 · " + now.bytes() / 1024 + " KB" : ""));
        show(route, preparing ? "正在检测 Root 通道…" : permissions.modeLabel() + " · " + permissions.summary());
        show(account, login() ? state.account().title() : "请登录或切换到 ChatGPT 账号");
        master.setChecked(enabled);
        show(start, now.active() ? (task.getText().toString().isBlank() && SkydiveService.canContinue()
                ? "继续当前任务" : "发送并返回目标应用") : preparing ? "正在检测触控通道…" :
                requested ? "等待系统授权" : "开始共享");
        boolean editable = !requested && !preparing;
        if (task.isEnabled() != editable) task.setEnabled(editable);
        microphone.setEnabled(editable);
        master.setEnabled(editable);
        touch.setEnabled(editable);
        keyboard.setChecked(now.active() ? SkydiveService.typingEnabled()
                : touch.isChecked() && permissions.typingAllowed());
        typingRow.setVisibility(now.active() && !now.touch() ? View.GONE : View.VISIBLE);
        keyboard.setEnabled(editable && (now.active() ? now.touch() : touch.isChecked()));
        show(pause, now.paused() ? "继续共享" : "暂停共享");
        start.setEnabled(!preparing && !requested && !now.paused());
        start.setAlpha(start.isEnabled() ? 1f : .52f);
    }
    void changed(ChatSession.State next) {
        if (dialog == null) return;
        var old = state;
        state = next;
        if (visible && (old == null || !old.account().equals(next.account())
                || !old.profiles().active().equals(next.profiles().active()))) update();
    }
    private void clear() {
        request++;
        if (preparing) { preparing = false; phone.getBackground().cancelUnwantedPending(); }
        requested = false;
        main.removeCallbacks(poll);
        permissions.close();
        if (prompt != null) prompt.dismiss();
        prompt = null;
        dialog = null; state = null; page = null; body = null; options = controls = null;
        task = null; typingRow = null; status = stats = route = account = start = pause = null;
        touch = keyboard = microphone = master = null;
        effortTabs = qualityTabs = null;
        speedStatus = qualityStatus = null;
        speedIcon = null;
        fast = null;
        quality = null;
        displaySize = null;
        effortStatus = null;
        selection = null;
    }
    void close() {
        if (dialog != null) { var previous = dialog; clear(); previous.dismiss(); }
    }
}
