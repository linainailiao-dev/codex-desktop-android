package com.ai.codex.nativechat;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Insets;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.ai.codex.AndroidToolsActivity;
import com.ai.codex.BuildConfig;
import com.ai.codex.R;
import java.util.ArrayList;

/** Settings use native Android controls. They edit the user layer via app-server, never TOML by hand. */
final class SettingsSheet {
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private Dialog dialog;
    private AlertDialog child;
    private LinearLayout content;
    private ScrollView scroll;
    private ChatSession.State state;
    private String unsavedPrompt;

    SettingsSheet(NativeChatActivity host, ChatStyle ui) {
        this.host = host;
        this.ui = ui;
    }

    boolean showing() { return dialog != null && dialog.isShowing(); }

    void open(ChatSession.State current) {
        if (showing()) return;
        state = current;
        dialog = new Dialog(host, ui.dark ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        Window window = dialog.getWindow();
        window.setDecorFitsSystemWindows(false);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        LinearLayout page = ui.column();
        page.setBackgroundColor(ui.paper);
        LinearLayout top = ui.row();
        top.addView(ui.icon(R.drawable.ic_chat_back, "返回对话", this::close));
        top.addView(ui.label("设置", 20, ui.ink, true), ui.flex());
        top.addView(ui.icon(R.drawable.ic_chat_refresh, "刷新设置", this::refresh));
        page.addView(top, -1, ui.dp(56));
        scroll = new ScrollView(host);
        content = ui.column();
        ui.pad(content, 16, 4, 16, 40);
        scroll.addView(content, -1, -2);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        page.setOnApplyWindowInsetsListener((v, system) -> {
            Insets bar = system.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
            int extra = Math.max(0, (v.getWidth() - bar.left - bar.right - ui.dp(680)) / 2);
            v.setPadding(bar.left + extra, bar.top, bar.right + extra, bar.bottom);
            return system;
        });
        page.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol) v.requestApplyInsets();
        });
        dialog.setContentView(page);
        dialog.setOnDismissListener(d -> {
            if (d == dialog) {
                dialog = null;
                content = null;
                scroll = null;
                unsavedPrompt = null;
                state = null;
            }
        });
        dialog.show();
        window.setLayout(-1, -1);
        int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        if (window.getInsetsController() != null)
            window.getInsetsController().setSystemBarsAppearance(ui.dark ? 0 : bars, bars);
        page.requestApplyInsets();
        render();
        refresh();
    }

    private void refresh() {
        host.act(s -> {
            s.settings.refresh();
            s.account.refresh();
        });
    }

    void close() {
        if (child != null) child.dismiss();
        if (dialog != null) dialog.dismiss();
        child = null;
        unsavedPrompt = null;
    }

    void changed(ChatSession.State next) {
        if (next == null) { close(); return; }
        if (!showing()) return;
        ChatSession.State old = state;
        state = next;
        if (old != null && !old.profiles().active().equals(next.profiles().active())) {
            unsavedPrompt = null;
            if (child != null) child.dismiss();
            scroll.scrollTo(0, 0);
        }
        if (old != null && old.profiles().equals(next.profiles()) && old.settings().equals(next.settings()) && old.account().equals(next.account())
                && old.settingsReady() == next.settingsReady() && old.models() == next.models()
                && old.loadingModels() == next.loadingModels()) return;
        if (unsavedPrompt != null && !next.settings().loading() && !next.settings().saving()
                && !next.settings().failed() && next.settings().get(ChatSettings.PROMPT).equals(unsavedPrompt))
            unsavedPrompt = null;
        if (old != null && !next.settings().status().isBlank() && !old.settings().status().equals(next.settings().status())
                && scroll.getScrollY() > ui.dp(50)) ui.toast(next.settings().status());
        if (old != null && next.ready() && !next.loadingModels() && next.models().isEmpty()
                && (!old.account().type().equals(next.account().type())
                || !old.settings().provider().equals(next.settings().provider()))) host.act(ChatSession::loadModels);
        render();
    }

    private void render() {
        int position = scroll.getScrollY();
        content.removeAllViews();
        var config = state.settings();
        if (state.anyWorking()) hint("有任务正在运行，全部结束后可修改全局设置。", false);
        if (config.saving()) hint("正在保存…", false);
        else if (config.loading()) hint("正在读取 Codex 配置…", false);
        else if (!config.status().isEmpty()) hint(config.status(), config.failed());
        boolean editable = state.settingsReady() && config.editable();
        section("模型");
        var active = state.profiles().active();
        String who = active.primary() ? state.account().title() : active.label();
        String model = state.model();
        row("模型与供应商", who + (model.isBlank() ? "" : " · " + model), true, host::providers);
        option("思考摘要", "model_reasoning_summary", editable);
        option("回复详细程度", "model_verbosity", editable);

        section("指令与工具");
        String prompt = config.get(ChatSettings.PROMPT);
        String promptLabel = unsavedPrompt != null ? "有未保存的修改，点此继续编辑"
                : prompt.isEmpty() ? "设置全局自定义指令" : "已设置 · " + prompt.length() + " 字符";
        row("系统提示词", promptLabel, editable, this::prompt);
        option("联网搜索", "web_search", editable);
        option("命令审批", "approval_policy", editable);
        hint("命令审批是新对话的默认设置。点击输入框旁的权限按钮可单独切换当前对话的权限模式。Android 系统授权不受影响。", false);
        section("应用");
        row("Android 工具", "权限、运行环境与诊断", true, () -> host.startActivity(new Intent(host, AndroidToolsActivity.class)));
        row("桌面显示与输入", "打开原有的 Codex 桌面设置", true, () ->
                host.startActivity(new Intent().setClassName(host, "com.termux.x11.LoriePreferences")));
        row("切换到桌面版", "安全退出原生端并打开原桌面", true, () -> { close(); host.desktop(); });
        hint("Codex Native  " + BuildConfig.VERSION_NAME + "    ·    " + BuildConfig.APPLICATION_ID, false);
        final var target = scroll;
        target.post(() -> { if (target == scroll) target.scrollTo(0, position); });
    }

    private void section(String title) {
        TextView label = ui.label(title, 14, ui.muted, true);
        ui.pad(label, 4, 18, 4, 8);
        content.addView(label);
    }

    private void hint(String message, boolean error) {
        TextView view = ui.label(message, 13, error ? ui.danger : ui.muted, false);
        ui.pad(view, 5, 7, 5, 4);
        content.addView(view);
    }

    private void row(String title, String summary, boolean enabled, Runnable click) {
        var row = ui.row();
        row.setBackground(ui.ripple(ui.surface, 16));
        ui.pad(row, 16, 12, 14, 12);
        row.setMinimumHeight(ui.dp(56));
        var text = ui.column();
        text.addView(ui.label(title, 16, ui.ink, true));
        if (!summary.isBlank()) {
            var detail = ui.label(summary, 13, ui.muted, false);
            ui.pad(detail, 0, 3, 0, 0);
            text.addView(detail);
        }
        row.addView(text, ui.flex());
        var arrow = new android.widget.ImageView(host);
        arrow.setImageResource(R.drawable.ic_chat_chevron);
        arrow.setColorFilter(ui.muted);
        arrow.setRotation(-90);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(arrow, ui.dp(19), ui.dp(19));
        row.setFocusable(true);
        row.setOnClickListener(v -> click.run());
        ui.enable(row, enabled);
        var params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = ui.dp(4);
        content.addView(row, params);
    }

    private void show(AlertDialog.Builder builder) {
        if (child != null) child.dismiss();
        child = builder.create();
        child.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        child.show();
    }

    static String effort(String value) {
        return switch (value) {
            case "none" -> "关闭";
            case "minimal" -> "最低";
            case "low" -> "低";
            case "medium" -> "中";
            case "high" -> "高";
            case "xhigh" -> "极高";
            case "max" -> "最高";
            case "ultra" -> "Ultra";
            case "persistent" -> "持续";
            default -> value;
        };
    }

    private String value(String raw) {
        return switch (raw) {
            case "" -> "跟随后端";
            case "auto" -> "自动";
            case "concise", "low" -> "简洁";
            case "detailed", "high" -> "详细";
            case "medium" -> "适中";
            case "none", "disabled" -> "关闭";
            case "cached", "indexed" -> "使用缓存";
            case "live" -> "实时搜索";
            case "on-request" -> "按需请求批准";
            case "untrusted" -> "非受信操作请求批准";
            case "never" -> "从不请求批准";
            default -> raw;
        };
    }

    private void option(String title, String key, boolean enabled) {
        var config = state.settings();
        row(title, value(config.get(key)), enabled, () -> {
            var values = new ArrayList<>(ChatSettings.OPTIONS.get(key));
            if (!"approval_policy".equals(key)) values.add(0, "");
            var labels = new String[values.size()];
            for (int i = 0; i < labels.length; i++) labels[i] = value(values.get(i));
            show(ui.dialog(title).setSingleChoiceItems(labels, values.indexOf(config.get(key)), (d, i) -> {
                d.dismiss();
                host.act(s -> s.settings.option(config.version(), key, values.get(i)));
            }).setNegativeButton("取消", null));
        });
    }

    private void prompt() {
        var config = state.settings();
        var body = ui.column();
        ui.pad(body, 22, 12, 22, 4);
        body.addView(ui.label("保存为 Codex 的全局开发者指令，与内置指令和项目规则一起用于新对话。不要在这里填写密钥。",
                14, ui.muted, false));
        EditText text = new EditText(host);
        text.setGravity(Gravity.START | Gravity.TOP);
        text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        text.setMinLines(4);
        text.setMaxLines(10);
        text.setTextSize(16);
        text.setHint("例如，默认用中文回答，修改代码后运行相关测试。");
        text.setSaveEnabled(false);
        text.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        text.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        text.setText(unsavedPrompt == null ? config.get(ChatSettings.PROMPT) : unsavedPrompt);
        body.addView(text);
        ScrollView holder = new ScrollView(host);
        holder.addView(body);
        AlertDialog editor = ui.dialog("系统提示词").setView(holder)
                .setPositiveButton("保存", null).setNeutralButton("清空", null).setNegativeButton("取消", null).create();
        child = editor;
        editor.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        editor.show();
        editor.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> text.setText(""));
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String message = text.getText().toString();
            if (message.length() > ChatSettings.PROMPT_LIMIT || message.indexOf(0) >= 0) {
                text.setError("最多 32000 个字符，不能包含空字符");
                return;
            }
            unsavedPrompt = message.isBlank() ? "" : message;
            editor.dismiss();
            host.act(s -> s.settings.prompt(config.version(), message));
        });
    }
}
