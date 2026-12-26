package com.ai.codex.nativechat;

import android.app.Dialog;
import android.graphics.Insets;
import android.text.TextUtils;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.ai.codex.R;

/** The settings window and its rows are shared by preferences and their drill-down pages. */
class SettingsLayout {
    final ChatStyle ui;
    final LinearLayout root, top;

    SettingsLayout(ChatStyle ui) {
        this.ui = ui;
        root = ui.column();
        root.setBackgroundColor(ui.paper);
        root.setFocusableInTouchMode(true);
        top = ui.row();
        top.setMinimumHeight(ui.dp(56));
        root.addView(top, -1, -2);
        root.setOnApplyWindowInsetsListener((v, system) -> {
            Insets bars = system.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
            int extra = Math.max(0, (v.getWidth() - bars.left - bars.right - ui.dp(680)) / 2);
            v.setPadding(bars.left + extra, bars.top, bars.right + extra, bars.bottom);
            return system;
        });
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol) v.requestApplyInsets();
        });
    }

    void title(String heading, String backLabel, Runnable back) {
        top.removeAllViews();
        top.addView(ui.icon(R.drawable.ic_chat_back, backLabel, back));
        var label = ui.label(heading, 20, ui.ink, true);
        ui.single(label);
        label.setAccessibilityHeading(true);
        top.addView(label, ui.flex());
        root.setAccessibilityPaneTitle(heading);
    }

    ScrollView scroll(LinearLayout content) {
        var scroll = new ScrollView(ui.activity);
        ui.pad(content, 16, 4, 16, 40);
        scroll.addView(content, -1, -2);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        return scroll;
    }

    void show(Dialog dialog) {
        var window = dialog.getWindow();
        window.setDecorFitsSystemWindows(false);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.setContentView(root);
        root.requestFocus();
        dialog.show();
        window.setLayout(-1, -1);
        int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        if (window.getInsetsController() != null)
            window.getInsetsController().setSystemBarsAppearance(ui.dark ? 0 : bars, bars);
        root.requestApplyInsets();
    }

    TextView section(LinearLayout parent, String text) {
        var label = ui.label(text, 14, ui.muted, true);
        label.setAccessibilityHeading(true);
        ui.pad(label, 4, 18, 4, 8);
        parent.addView(label, -1, -2);
        return label;
    }

    TextView note(LinearLayout parent, String text, boolean error) {
        var hint = ui.label(text, 13, error ? ui.danger : ui.muted, false);
        ui.pad(hint, 5, 7, 5, 4);
        parent.addView(hint, -1, -2);
        return hint;
    }

    LinearLayout.LayoutParams itemParams() {
        var p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = ui.dp(4);
        return p;
    }

    LinearLayout item(LinearLayout parent, Runnable click) {
        var row = ui.row();
        row.setMinimumHeight(ui.dp(56));
        ui.pad(row, 16, 12, 14, 12);
        if (click == null) {
            row.setBackground(ui.shape(ui.surface, 16, 0));
        } else {
            row.setBackground(ui.ripple(ui.surface, 16));
            row.setFocusable(true);
            row.setOnClickListener(v -> click.run());
        }
        parent.addView(row, itemParams());
        return row;
    }

    LinearLayout row(LinearLayout parent, String name, String summary, String status, Runnable click) {
        return row(parent, name, summary, status, click, null);
    }

    LinearLayout row(LinearLayout parent, String name, String summary, String status, Runnable click, View trailing) {
        var row = item(parent, click);
        var labels = ui.column();
        var title = ui.label(name, 16, ui.ink, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        labels.addView(title, -1, -2);
        if (!summary.isBlank()) {
            var detail = ui.label(summary, 13, ui.muted, false);
            ui.pad(detail, 0, 3, 0, 0);
            labels.addView(detail, -1, -2);
        }
        row.addView(labels, ui.flex());
        if (!status.isEmpty()) {
            var tag = ui.label(status, 13, ui.accent, true);
            ui.pad(tag, 8, 0, 5, 0);
            row.addView(tag);
        }
        if (trailing != null) {
            ui.pad(row, 16, 8, 6, 8);
            row.addView(trailing, ui.dp(48), ui.dp(48));
        } else if (click != null) row.addView(chevron(), ui.dp(19), ui.dp(19));
        return row;
    }

    ImageView chevron() {
        var arrow = new ImageView(ui.activity);
        arrow.setImageResource(R.drawable.ic_chat_chevron);
        arrow.setRotation(-90);
        arrow.setColorFilter(ui.muted);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return arrow;
    }

    TextView button(String title, Runnable action) {
        var button = ui.action(title, ui.paper, ui.ink, action);
        button.setTextSize(16);
        button.setMinHeight(ui.dp(48));
        button.setFilterTouchesWhenObscured(true);
        return button;
    }
}
