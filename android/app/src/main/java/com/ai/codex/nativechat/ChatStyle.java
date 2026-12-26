package com.ai.codex.nativechat;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Shared native components. Dimensions are dp and type follows the system font scale. */
final class ChatStyle {
    final Activity activity;
    final boolean dark;
    final int paper, ink, muted, line, surface, accent, tint, danger;
    private final float density;

    static boolean night(Activity activity) {
        return (activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    ChatStyle(Activity activity) {
        this.activity = activity;
        dark = night(activity);
        density = activity.getResources().getDisplayMetrics().density;
        paper = dark ? 0xff141518 : 0xffffffff;
        ink = dark ? 0xfff3f4f7 : 0xff191b20;
        muted = dark ? 0xffadb2bd : 0xff636976;
        line = dark ? 0xff383a41 : 0xffe0e3e8;
        surface = dark ? 0xff23252b : 0xfff4f5f7;
        accent = dark ? 0xff93b3ff : 0xff2455dc;
        tint = dark ? 0xff243150 : 0xffedf2ff;
        danger = dark ? 0xffffa39e : 0xffa4312c;
    }

    int dp(int value) { return Math.round(value * density); }
    void pad(View view, int left, int top, int right, int bottom) {
        view.setPadding(dp(left), dp(top), dp(right), dp(bottom));
    }
    LinearLayout box(int orientation) {
        LinearLayout view = new LinearLayout(activity);
        view.setOrientation(orientation);
        if (orientation == LinearLayout.HORIZONTAL) view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }
    LinearLayout row() { return box(LinearLayout.HORIZONTAL); }
    LinearLayout column() { return box(LinearLayout.VERTICAL); }
    LinearLayout.LayoutParams flex() { return new LinearLayout.LayoutParams(0, -2, 1); }

    GradientDrawable shape(int color, int radius, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setCornerRadius(dp(radius));
        drawable.setColor(color);
        if (stroke != 0) drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    RippleDrawable ripple(int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x22ffffff : 0x17000000),
                shape(color, radius, 0), shape(0xffffffff, radius, 0));
    }

    TextView label(String label, int size, int color, boolean bold) {
        TextView view = new TextView(activity);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setText(label);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    void single(TextView view) {
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
    }

    TextView action(String text, int color, int background, Runnable click) {
        TextView button = label(text, 14, color, true);
        button.setMinHeight(dp(46));
        button.setGravity(Gravity.CENTER);
        pad(button, 12, 4, 12, 4);
        button.setBackground(ripple(background, 16));
        button.setFocusable(true);
        button.setOnClickListener(v -> click.run());
        return button;
    }

    ImageButton icon(int drawable, String label, Runnable click) {
        ImageButton button = new ImageButton(activity);
        button.setImageResource(drawable);
        button.setColorFilter(ink);
        button.setContentDescription(label);
        button.setBackground(ripple(0, 24));
        button.setMinimumWidth(dp(46));
        button.setMinimumHeight(dp(46));
        pad(button, 11, 11, 11, 11);
        button.setOnClickListener(v -> click.run());
        return button;
    }

    android.widget.ImageView glyph(int drawable, int color) {
        var image = new android.widget.ImageView(activity);
        image.setImageResource(drawable);
        image.setColorFilter(color);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    TextView numeric(String text, int size, int color) {
        var label = label(text, size, color, true);
        label.setFontFeatureSettings("tnum");
        label.setIncludeFontPadding(false);
        return label;
    }

    void divider(LinearLayout parent, int inset) {
        var line = new View(activity);
        line.setBackgroundColor(this.line);
        var p = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1) / 2));
        p.setMarginStart(dp(inset));
        p.setMarginEnd(dp(inset));
        parent.addView(line, p);
    }

    LinearLayout card(LinearLayout parent, int padding) {
        var card = column();
        card.setBackground(shape(surface, 18, 0));
        pad(card, padding, padding, padding, padding);
        var p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(5);
        parent.addView(card, p);
        return card;
    }

    void adorn(TextView button, int drawable, boolean start) {
        var image = activity.getDrawable(drawable).mutate();
        image.setBounds(0, 0, dp(18), dp(18));
        image.setTint(button.getCurrentTextColor());
        button.setCompoundDrawablesRelative(start ? image : null, null, start ? null : image, null);
        button.setCompoundDrawablePadding(dp(6));
    }

    void enable(View button, boolean on) {
        button.setEnabled(on);
        button.setAlpha(on ? 1f : 0.42f);
    }

    void copy(String text) {
        activity.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Codex", text));
        if (android.os.Build.VERSION.SDK_INT < 33) toast("已复制");
    }

    void toast(String text) { Toast.makeText(activity, text, Toast.LENGTH_SHORT).show(); }

    AlertDialog.Builder dialog(String title) { return new AlertDialog.Builder(activity).setTitle(title); }
}
