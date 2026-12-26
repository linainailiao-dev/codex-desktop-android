package com.ai.codex.nativechat;

import android.content.res.ColorStateList;
import android.graphics.drawable.StateListDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.ai.codex.R;

/** The provider routes share the settings page, with an optional action below the scroll area. */
final class ProviderPage extends SettingsLayout {
    final NativeChatActivity host;
    final LinearLayout content;
    final ScrollView scroll;
    private final LinearLayout actions;
    private final Runnable back;
    private TextView primary;

    ProviderPage(NativeChatActivity host, ChatStyle ui, Runnable back) {
        super(ui);
        this.host = host;
        this.back = back;
        content = ui.column();
        scroll = scroll(content);
        actions = ui.column();
        ui.pad(actions, 16, 8, 16, 12);
        root.addView(actions, -1, -2);
    }

    void start(String heading) {
        root.requestFocus();
        var ime = root.getWindowInsetsController();
        if (ime != null) ime.hide(WindowInsets.Type.ime());
        title(heading, "返回", back);
        content.removeAllViews();
        actions.removeAllViews();
        actions.setVisibility(View.GONE);
        primary = null;
        scroll.scrollTo(0, 0);
    }

    void edit(String description, Runnable action) {
        top.addView(ui.icon(R.drawable.ic_chat_rename, description, action));
    }

    void primary(String title, Runnable action) {
        actions.removeAllViews();
        primary = button(title, action);
        actions.addView(primary, -1, -2);
        actions.setVisibility(View.VISIBLE);
    }

    void enableSave(boolean enabled) {
        if (primary != null) ui.enable(primary, enabled);
    }

    TextView section(String text) { return section(content, text); }

    void note(String text, boolean danger) { note(content, text, danger); }

    LinearLayout row(String name, String info, String status, Runnable click) {
        return row(content, name, info, status, click);
    }

    TextView action(String text, int color, Runnable click) {
        var action = ui.action(text, color, ui.surface, click);
        action.setTextSize(16);
        action.setMinHeight(ui.dp(56));
        action.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        ui.pad(action, 16, 12, 14, 12);
        content.addView(action, itemParams());
        return action;
    }

    CheckBox check(LinearLayout parent, String text, boolean checked) {
        var option = new CheckBox(host);
        option.setText(text);
        option.setTextSize(16);
        option.setTextColor(ui.ink);
        option.setButtonTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}}, new int[]{ui.accent, ui.muted}));
        option.setChecked(checked);
        option.setSaveEnabled(false);
        option.setFilterTouchesWhenObscured(true);
        option.setMinHeight(ui.dp(56));
        option.setBackground(ui.ripple(ui.surface, 16));
        ui.pad(option, 12, 8, 14, 8);
        parent.addView(option, itemParams());
        return option;
    }

    void fieldHeader(String label, String action, Runnable click) {
        var header = ui.row();
        var title = ui.label(label, 14, ui.muted, true);
        title.setAccessibilityHeading(true);
        ui.pad(title, 4, 0, 4, 0);
        header.addView(title, ui.flex());
        var button = ui.action(action, ui.accent, 0, click);
        button.setFilterTouchesWhenObscured(true);
        header.addView(button);
        content.addView(header, itemParams());
    }

    EditText field(LinearLayout parent, String label, String hint, String value, int type) {
        section(parent, label);
        var input = input(label, hint, value, type);
        parent.addView(input, itemParams());
        return input;
    }

    EditText input(String label, String hint, String value, int type) {
        var input = new EditText(host);
        input.setTextSize(16);
        input.setTextColor(ui.ink);
        input.setHintTextColor(ui.muted);
        input.setSingleLine((type & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0);
        input.setInputType(type);
        input.setHint(hint);
        input.setContentDescription(label);
        input.setSaveEnabled(false);
        input.setFilterTouchesWhenObscured(true);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        var background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_focused}, ui.shape(ui.surface, 16, ui.accent));
        background.addState(new int[0], ui.shape(ui.surface, 16, 0));
        input.setBackground(background);
        ui.pad(input, 16, 12, 14, 12);
        input.setMinimumHeight(ui.dp(56));
        input.setText(value);
        return input;
    }
}
