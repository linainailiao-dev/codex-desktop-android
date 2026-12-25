package com.ai.codex.nativechat;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class ChatDialogs {
    private final ChatStyle ui;
    private final Consumer<Consumer<ChatSession>> act;
    private AlertDialog requestDialog, accessDialog;
    private String accessThread, accessDirectory;
    private ChatAccess.State accessSnapshot;
    private UserRequest displayed;
    ChatDialogs(ChatStyle ui, Consumer<Consumer<ChatSession>> act) {
        this.ui = ui;
        this.act = act;
    }

    void changed(ChatSession.State state) {
        if (state == null) { close(); return; }
        if (displayed != null && state.prompt() != displayed) dismissRequest();
        if (accessDialog != null && (!state.canChangeAccess() || !state.threadId().equals(accessThread)
                || !state.cwd().equals(accessDirectory) || !state.access().equals(accessSnapshot))) dismissAccess();
    }

    void close() {
        dismissRequest();
        dismissAccess();
    }

    private void dismissAccess() {
        if (accessDialog != null) accessDialog.dismiss();
        accessDialog = null;
    }

    private void showAccess(AlertDialog dialog) {
        dismissAccess();
        accessDialog = dialog;
        dialog.setOnDismissListener(d -> { if (d == accessDialog) accessDialog = null; });
        dialog.show();
    }

    void chooseAccess(ChatSession.State state) {
        if (!state.canChangeAccess() || accessDialog != null) return;
        accessThread = state.threadId();
        accessDirectory = state.cwd();
        var access = state.access();
        accessSnapshot = access;
        var body = ui.column();
        ui.pad(body, 14, 8, 14, 4);
        String note = state.working()
                ? "当前使用「" + access.current().label + "」。切换会停止本轮，确认新权限后在原会话自动发送一次「继续」。正在执行的命令可能中断，待审批请求不会自动获批。"
                : "仅对当前对话生效，不修改其他对话和 Android 系统授权。";
        if (access.current() == ChatAccess.Mode.CUSTOM) note += "\n当前 · " + access.description();
        var hint = ui.label(note, 13, ui.muted, false);
        ui.pad(hint, 10, 2, 10, 10);
        body.addView(hint);
        if (state.threadId().isEmpty()) addMode(body, state, ChatAccess.Mode.DEFAULT);
        for (var mode : ChatAccess.PRESETS) addMode(body, state, mode);
        var scroll = new ScrollView(ui.activity);
        scroll.addView(body);
        var builder = ui.dialog("权限模式").setView(scroll).setNegativeButton("取消", null);
        showAccess(builder.create());
    }

    private void addMode(LinearLayout body, ChatSession.State state, ChatAccess.Mode mode) {
        boolean selected = mode == state.access().selected();
        boolean allowed = state.access().canSelect(mode, state.threadId().isEmpty());
        var row = ui.row();
        ui.pad(row, 10, 10, 6, 10);
        row.setBackground(ui.ripple(selected ? ui.tint : 0, 14));
        var labels = ui.column();
        int color = mode == ChatAccess.Mode.FULL ? ui.danger : selected ? ui.accent : ui.ink;
        labels.addView(ui.label(mode.label, 16, color, true));
        var detail = ui.label(allowed ? mode.detail : "当前管理策略不允许此模式。", 13, ui.muted, false);
        ui.pad(detail, 0, 3, 4, 0);
        labels.addView(detail);
        row.addView(labels, ui.flex());
        var radio = new RadioButton(ui.activity);
        radio.setButtonTintList(android.content.res.ColorStateList.valueOf(selected ? ui.accent : ui.muted));
        radio.setChecked(selected);
        radio.setFocusable(false);
        radio.setClickable(false);
        radio.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(radio);
        row.setFocusable(true);
        row.setSelected(selected);
        row.setContentDescription(mode.label + (selected ? "，已选中。" : "。") + detail.getText());
        row.setFilterTouchesWhenObscured(true);
        row.setOnClickListener(v -> {
            if (!allowed || accessDialog == null) return;
            dismissAccess();
            if (selected) return;
            Runnable commit = () -> act.accept(s -> s.selectAccess(state.threadId(), state.cwd(), state.access(), mode));
            if (mode == ChatAccess.Mode.FULL && state.access().current() != mode) confirmFull(state, commit);
            else commit.run();
        });
        ui.enable(row, allowed);
        body.addView(row, -1, -2);
    }

    private void confirmFull(ChatSession.State state, Runnable commit) {
        var dialog = ui.dialog("启用完全访问？")
                .setMessage("Codex 可以在应用已有权限内读写项目以外的文件、执行命令和联网，通常不再逐次向你请求批准。"
                        + "只对可信任务启用。\n\n" + (state.working() ? "确认后将中断本轮，切换成功后自动继续。" : "仅用于当前对话。")
                        + "此选项不会授予 Root 或新的 Android 权限。")
                .setNegativeButton("取消", null).setPositiveButton("启用完全访问", null).create();
        showAccess(dialog);
        var confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        confirm.setTextColor(ui.danger);
        confirm.setFilterTouchesWhenObscured(true);
        confirm.setOnClickListener(v -> {
            if (dialog != accessDialog || !dialog.isShowing()) return;
            dismissAccess();
            commit.run();
        });
    }

    private void dismissRequest() {
        if (requestDialog != null) requestDialog.dismiss();
        requestDialog = null;
        displayed = null;
    }

    void review(UserRequest request) {
        if (request == null || requestDialog != null) return;
        displayed = request;
        boolean question = request.type == UserRequest.Type.QUESTIONS;
        LinearLayout body = ui.column();
        ui.pad(body, 22, 12, 22, 8);
        if (!request.details.isBlank()) {
            TextView text = ui.label(request.details, 15, ui.ink, false);
            text.setTextIsSelectable(true);
            if (request.type != UserRequest.Type.MCP) text.setTypeface(Typeface.MONOSPACE);
            body.addView(text);
        }
        List<EditText> fields = new ArrayList<>();
        if (!request.actionable) {
            body.addView(ui.label("请求内容不完整、过长或格式暂不支持。为避免误授权，只能拒绝。", 14, ui.danger, false));
        } else for (UserRequest.Question q : request.questions) {
            TextView title = ui.label(q.text(), 16, ui.ink, true);
            ui.pad(title, 0, 8, 0, 6);
            body.addView(title);
            EditText input = new EditText(ui.activity);
            input.setHint(q.choices().isEmpty() ? "填写回答" : "点选一项或输入其他回答");
            input.setSaveEnabled(false);
            input.setTextSize(15);
            input.setTextColor(ui.ink);
            input.setHintTextColor(ui.muted);
            input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            if (q.secret()) input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            fields.add(input);
            for (UserRequest.Choice choice : q.choices()) {
                String text = choice.label() + (choice.detail().isEmpty() ? "" : "\n" + choice.detail());
                TextView button = ui.action(text, ui.accent, ui.tint, () -> input.setText(choice.label()));
                button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
                params.bottomMargin = ui.dp(5);
                body.addView(button, params);
            }
            body.addView(input);
        }
        ScrollView scroll = new ScrollView(ui.activity);
        scroll.addView(body);
        AlertDialog.Builder dialog = ui.dialog(request.title).setView(scroll)
                .setNegativeButton(question ? "跳过" : "拒绝", (d, i) -> act.accept(s -> s.answer(request, false, List.of())))
                .setNeutralButton("稍后", null);
        if (request.actionable) dialog.setPositiveButton(question ? "提交" :
                request.type == UserRequest.Type.PERMISSIONS ? "允许本轮" : "仅允许一次", null);
        requestDialog = dialog.create();
        requestDialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        requestDialog.setOnDismissListener(d -> {
            if (d == requestDialog) { requestDialog = null; displayed = null; }
        });
        requestDialog.show();
        if (request.actionable) {
            var button = requestDialog.getButton(AlertDialog.BUTTON_POSITIVE);
            button.setFilterTouchesWhenObscured(true);
            button.setOnClickListener(v -> {
                List<String> values = new ArrayList<>();
                for (EditText input : fields) {
                    String answer = input.getText().toString();
                    if (answer.isBlank()) { input.setError("请填写回答"); return; }
                    values.add(answer);
                }
                act.accept(s -> s.answer(request, true, values));
                dismissRequest();
            });
        }
    }
}
