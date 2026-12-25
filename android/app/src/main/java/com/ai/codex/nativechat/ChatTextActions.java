package com.ai.codex.nativechat;

import android.content.Intent;
import android.view.ActionMode;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.PopupMenu;
import android.widget.TextView;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Use Android's real selection handles and toolbar. No clipboard writes on long press. */
final class ChatTextActions {
    private final ChatStyle ui;
    private final Consumer<String> quote;
    private static final int COPY_ALL = 0x6a11, QUOTE = 0x6a12;
    private ActionMode selection;

    ChatTextActions(ChatStyle ui, Consumer<String> quote) {
        this.ui = ui;
        this.quote = quote;
    }

    boolean selecting() { return selection != null; }
    void clear() { if (selection != null) selection.finish(); }

    void selectable(TextView view, Supplier<String> original) {
        view.setTextIsSelectable(true);
        view.setCustomSelectionActionModeCallback(new ActionMode.Callback() {
            @Override public boolean onCreateActionMode(ActionMode mode, Menu menu) {
                selection = mode;
                menu.add(Menu.NONE, QUOTE, 4, "引用").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
                menu.add(Menu.NONE, COPY_ALL, 5, "复制全文").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
                return true;
            }
            @Override public boolean onPrepareActionMode(ActionMode mode, Menu menu) { return false; }
            @Override public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                int id = item.getItemId();
                if (id != COPY_ALL && id != QUOTE) return false; // System copy, select all and share.
                int a = view.getSelectionStart(), b = view.getSelectionEnd();
                String value = original.get();
                if (id == QUOTE && a >= 0 && b >= 0 && a != b)
                    value = view.getText().subSequence(Math.min(a,b), Math.max(a,b)).toString();
                mode.finish();
                if (id == COPY_ALL) ui.copy(value);
                else quote.accept(value);
                return true;
            }
            @Override public void onDestroyActionMode(ActionMode mode) {
                if (mode == selection) selection = null;
            }
        });
    }

    void menu(View anchor, String text, Runnable showText) {
        if (text.isBlank()) return;
        PopupMenu popup = new PopupMenu(ui.activity, anchor);
        var menu = popup.getMenu();
        menu.add("选择文本").setOnMenuItemClickListener(item -> { showText.run(); return true; });
        menu.add("复制全文").setOnMenuItemClickListener(item -> { ui.copy(text); return true; });
        menu.add("引用到输入框").setOnMenuItemClickListener(item -> { quote.accept(text); return true; });
        menu.add("分享…").setOnMenuItemClickListener(item -> {
            var send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
            try { ui.activity.startActivity(Intent.createChooser(send, "分享文本")); }
            catch (RuntimeException unavailable) { ui.toast("暂时无法分享，可复制文本"); }
            return true;
        });
        popup.show();
    }
}
