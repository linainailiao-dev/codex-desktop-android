package com.ai.codex.nativechat;

import android.app.AlertDialog;
import android.text.InputFilter;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.PopupMenu;
import com.ai.codex.R;
import java.io.File;
import java.util.Date;

/** All actions capture an immutable thread ID, including when a recycled list row changes. */
final class ThreadActions {
    private final ChatStyle ui;
    private final NativeChatActivity host;
    private PopupMenu popup;
    private AlertDialog dialog;

    ThreadActions(ChatStyle ui, NativeChatActivity host) {
        this.ui = ui;
        this.host = host;
    }

    void close() {
        if (popup != null) popup.dismiss();
        if (dialog != null) dialog.dismiss();
        popup = null;
        dialog = null;
    }

    private void action(String label, int drawable, boolean danger, Runnable run) {
        int color = danger ? ui.danger : ui.ink;
        var name = new SpannableString(label);
        name.setSpan(new ForegroundColorSpan(color), 0, name.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        var icon = host.getDrawable(drawable).mutate();
        icon.setTint(color);
        popup.getMenu().add(name).setIcon(icon).setOnMenuItemClickListener(item -> { run.run(); return true; });
    }

    void show(View anchor, ChatSession.ThreadInfo chat) {
        if (!anchor.isAttachedToWindow() || host.isFinishing() || host.isDestroyed()) return;
        close();
        popup = new PopupMenu(host, anchor);
        popup.setForceShowIcon(true);
        popup.setOnDismissListener(menu -> { if (popup == menu) popup = null; });
        action(chat.pinned() ? "取消置顶" : "置顶", chat.pinned() ? R.drawable.ic_chat_unpin : R.drawable.ic_chat_pin,
                false, () -> host.act(s -> s.pin(chat, !chat.pinned())));
        action("多选", R.drawable.ic_chat_multiselect, false, () -> host.selectChats(chat));
        action("创建分支", R.drawable.ic_chat_fork, false, () -> host.fork(chat));
        action("重命名", R.drawable.ic_chat_rename, false, () -> { if (host.canEditChat(chat)) rename(chat); });
        action("复制标题", R.drawable.ic_chat_copy, false, () -> ui.copy(chat.title()));
        action("删除会话", R.drawable.ic_chat_delete, true, () -> { if (host.canEditChat(chat)) confirmDelete(chat); });
        popup.show();
    }

    private void rename(ChatSession.ThreadInfo chat) {
        var body = ui.column();
        ui.pad(body, 19, 10, 19, 6);
        EditText name = new EditText(host);
        name.setSingleLine();
        name.setSaveEnabled(false);
        name.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        name.setHint("会话名称");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(100)});
        name.setText(chat.title());
        body.addView(name, -1, -2);
        var prompt = ui.dialog("重命名会话").setView(body).setNegativeButton("取消", null)
                .setPositiveButton("保存", null).create();
        dialog = prompt;
        prompt.setOnDismissListener(d -> { if (dialog == prompt) dialog = null; });
        prompt.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        prompt.show();
        name.requestFocus();
        name.selectAll();
        name.post(() -> {
            if (prompt.isShowing() && name.hasWindowFocus() && name.hasFocus())
                host.getSystemService(android.view.inputmethod.InputMethodManager.class)
                        .showSoftInput(name, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        });
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String text = name.getText().toString().strip();
            if (text.isBlank() || text.codePoints().anyMatch(Character::isISOControl)) {
                name.setError("请输入有效的会话名称");
                return;
            }
            prompt.dismiss();
            if (!text.equals(chat.title())) host.act(session -> session.rename(chat, text));
        });
    }

    private void confirmDelete(ChatSession.ThreadInfo chat) {
        String date = chat.time() > 0 ? android.text.format.DateFormat.format("yyyy-MM-dd HH:mm:ss",
                new Date(chat.time() * 1000L)).toString() : "";
        String folder = new File(chat.cwd()).getName();
        String context = (chat.branch() ? "分支 · " : "") + date
                + (folder.isBlank() ? "" : (date.isEmpty() ? "" : "  ·  ") + folder);
        var confirm = ui.dialog("删除这条会话？")
                .setMessage("「" + chat.title() + "」\n" + context
                        + "\n\n将从本应用的 Codex 历史中永久删除这条会话，桌面版也会受影响。项目文件会保留。此操作无法撤销。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除会话", (d, i) -> host.act(session -> session.delete(chat)))
                .create();
        dialog = confirm;
        confirm.setOnDismissListener(d -> { if (dialog == confirm) dialog = null; });
        confirm.show();
        var delete = confirm.getButton(AlertDialog.BUTTON_POSITIVE);
        delete.setTextColor(ui.danger);
        delete.setFilterTouchesWhenObscured(true);
    }
}
