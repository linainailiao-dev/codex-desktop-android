package com.ai.codex.nativechat;

import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.ai.codex.R;

/** A single, inset-aware surface for the channel list, detail and edit routes. */
final class ProviderPage {
    final NativeChatActivity host;
    final ChatStyle ui;
    final LinearLayout root, content, actions;
    final ScrollView scroll;
    final int cardColor, soft, blue, green;
    private final FrameLayout top;
    private final Runnable back;
    private TextView primary;

    ProviderPage(NativeChatActivity host, ChatStyle ui, Runnable back) {
        this.host = host;
        this.ui = ui;
        this.back = back;
        cardColor = ui.dark ? 0xf0222732 : 0xd9ffffff;
        soft = ui.dark ? 0xff343a46 : 0xffe9ecf1;
        blue = ui.dark ? 0xff425fa8 : 0xff4968b6;
        green = ui.dark ? 0xff72d9a3 : 0xff267951;
        root = ui.column();
        root.setFocusableInTouchMode(true);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, ui.dark
                ? new int[]{0xff141c2c, 0xff16191f, 0xff1f1d2a}
                : new int[]{0xffdae6ff, 0xffedf2fb, 0xfff3eef9}));
        top = new FrameLayout(host);
        root.addView(top, -1, ui.dp(58));
        scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        content = ui.column();
        ui.pad(content, 16, 0, 16, 22);
        scroll.addView(content, -1, -2);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        actions = ui.column();
        ui.pad(actions, 16, 8, 16, 12);
        root.addView(actions, -1, -2);
        root.setOnApplyWindowInsetsListener((v, system) -> {
            Insets bars = system.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
            int more = Math.max(0, (v.getWidth() - bars.left - bars.right - ui.dp(660)) / 2);
            v.setPadding(more + bars.left, bars.top, more + bars.right, bars.bottom);
            return system;
        });
        root.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            if (r-l != or-ol) v.requestApplyInsets();
        });
    }

    private void tool(int drawable, String label, Runnable action, int gravity) {
        var button = ui.icon(drawable, label, action);
        button.setBackground(ui.ripple(cardColor, 24));
        button.setElevation(ui.dp(2));
        var params = new FrameLayout.LayoutParams(ui.dp(44), ui.dp(44), gravity | Gravity.CENTER_VERTICAL);
        params.leftMargin = params.rightMargin = ui.dp(13);
        top.addView(button, params);
    }

    void start(String heading, Runnable edit) {
        root.requestFocus();
        var ime = root.getWindowInsetsController();
        if (ime != null) ime.hide(WindowInsets.Type.ime());
        top.removeAllViews();
        content.removeAllViews();
        actions.removeAllViews();
        actions.setVisibility(View.GONE);
        primary = null;
        scroll.scrollTo(0, 0);
        var title = ui.label(heading, 17, ui.ink, true);
        ui.single(title);
        title.setGravity(Gravity.CENTER);
        ui.pad(title, 65, 0, 65, 0);
        title.setAccessibilityHeading(true);
        top.addView(title, -1, -1);
        tool(R.drawable.ic_chat_back, "返回", back, Gravity.START);
        if (edit != null) tool(R.drawable.ic_channel_edit, "编辑渠道", edit, Gravity.END);
    }

    void heading(String title, String subtitle) {
        var big = ui.label(title, 27, ui.ink, true);
        big.setTypeface(Typeface.DEFAULT_BOLD);
        ui.pad(big, 7, 4, 7, 3);
        big.setAccessibilityHeading(true);
        content.addView(big, -1, -2);
        if (!subtitle.isEmpty()) {
            var detail = ui.label(subtitle, 14, ui.muted, false);
            ui.pad(detail, 7, 0, 7, 7);
            content.addView(detail, -1, -2);
        }
    }

    void primary(String title, Runnable action) {
        actions.removeAllViews();
        primary = ui.action(title, 0xffffffff, blue, action);
        primary.setTextSize(16);
        primary.setFilterTouchesWhenObscured(true);
        primary.setBackground(ui.ripple(blue, 15));
        actions.addView(primary, -1, ui.dp(50));
        actions.setVisibility(View.VISIBLE);
    }

    void enableSave(boolean enabled) {
        if (primary != null) ui.enable(primary, enabled);
    }

    TextView section(String text) {
        var label = ui.label(text, 14, ui.muted, true);
        ui.pad(label, 7, 21, 7, 8);
        label.setAccessibilityHeading(true);
        content.addView(label, -1, -2);
        return label;
    }

    TextView note(String text, boolean danger) {
        var hint = ui.label(text, 13, danger ? ui.danger : ui.muted, false);
        ui.pad(hint, 7, 9, 7, 3);
        content.addView(hint, -1, -2);
        return hint;
    }

    LinearLayout card() {
        var card = ui.column();
        card.setBackground(ui.shape(cardColor, 22, 0));
        card.setClipToOutline(true);
        ui.pad(card, 0, 5, 0, 5);
        content.addView(card, -1, -2);
        return card;
    }

    void text(LinearLayout parent, String heading, String detail) {
        var labels = ui.column();
        var title = ui.label(heading, 16, ui.ink, true);
        ui.single(title);
        labels.addView(title, -1, -2);
        if (!detail.isEmpty()) {
            var sub = ui.label(detail, 13, ui.muted, false);
            ui.single(sub);
            ui.pad(sub, 0, 2, 0, 0);
            labels.addView(sub, -1, -2);
        }
        parent.addView(labels, ui.flex());
    }

    TextView avatar(String label, int size) {
        String initial = label.isBlank() ? "•" : label.substring(0, label.offsetByCodePoints(0, 1));
        var view = ui.label(initial, size / 2, ui.muted, true);
        view.setGravity(Gravity.CENTER);
        view.setBackground(ui.shape(soft, size, 0));
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        space(view, size);
        return view;
    }

    private void space(View icon, int size) {
        var p = new LinearLayout.LayoutParams(ui.dp(size), ui.dp(size));
        p.setMarginEnd(ui.dp(13));
        icon.setLayoutParams(p);
    }

    ImageView icon(int drawable, int size, int tint) {
        var icon = new ImageView(host);
        icon.setImageResource(drawable);
        icon.setColorFilter(tint);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        space(icon, size);
        return icon;
    }

    private void arrow(LinearLayout row) {
        var image = icon(R.drawable.ic_chat_chevron, 18, ui.muted);
        image.setRotation(-90);
        row.addView(image, ui.dp(18), ui.dp(18));
    }

    private LinearLayout line(LinearLayout card, Runnable action) {
        var row = ui.row();
        row.setMinimumHeight(ui.dp(53));
        ui.pad(row, 16, 9, 12, 9);
        if (action != null) {
            row.setFocusable(true);
            row.setBackground(ui.ripple(0, 14));
            row.setOnClickListener(v -> action.run());
        }
        card.addView(row, -1, -2);
        return row;
    }

    void entry(LinearLayout card, String name, String info, boolean active, String action, Runnable open) {
        var row = line(card, open);
        row.addView(avatar(name, 33));
        text(row, name, info);
        if (!action.isEmpty()) {
            var pill = ui.label(action, 14, ui.ink, true);
            ui.pad(pill, 16, 6, 16, 6);
            pill.setBackground(ui.shape(soft, 18, 0));
            row.addView(pill);
        } else {
            if (active) {
                View dot = new View(host);
                dot.setContentDescription("当前使用");
                dot.setBackground(ui.shape(green, 6, 0));
                space(dot, 8);
                row.addView(dot);
            }
            arrow(row);
        }
    }

    LinearLayout row(LinearLayout card, int image, String name, String info, String status, Runnable click) {
        var row = line(card, click);
        if (image != 0) row.addView(icon(image, 21, ui.muted));
        text(row, name, info);
        if (!status.isEmpty()) {
            var tag = ui.label(status, 13, ui.accent, true);
            ui.pad(tag, 5, 0, 6, 0);
            row.addView(tag);
        }
        if (click != null) arrow(row);
        return row;
    }

    void add(LinearLayout card, int icon, String title, Runnable click) {
        var row = line(card, click);
        row.addView(icon(icon, 21, ui.accent));
        row.addView(ui.label(title, 16, ui.ink, true), ui.flex());
    }

    void destructive(String label, Runnable action) {
        var remove = ui.action(label, ui.danger, 0, action);
        ui.adorn(remove, R.drawable.ic_channel_trash, true);
        var p = new LinearLayout.LayoutParams(-2, -2);
        p.topMargin = ui.dp(15);
        p.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(remove, p);
    }

    EditText field(LinearLayout card, String label, String hint, String value, int type) {
        var text = ui.label(label, 14, ui.ink, true);
        ui.pad(text, 15, 13, 15, 7);
        card.addView(text, -1, -2);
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
        input.setBackground(ui.shape(ui.dark ? ui.paper : 0x80ffffff, 14, ui.muted));
        ui.pad(input, 13, 11, 13, 11);
        input.setMinimumHeight(ui.dp(49));
        input.setText(value);
        var p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(ui.dp(14), 0, ui.dp(14), ui.dp(10));
        card.addView(input, p);
        return input;
    }
}
