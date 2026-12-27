package com.ai.codex.nativechat;

import com.ai.codex.nativechat.usage.TokenUsage;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;

/** Uses the latest request for both the composer shortcut and the larger context chart. */
final class ContextRing extends View {
    private final ChatStyle ui;
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final boolean large;
    private TokenUsage.Context current;
    private String label;

    ContextRing(ChatStyle ui, Runnable open) {
        super(ui.activity);
        this.ui = ui;
        large = open == null;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeWidth(large ? ui.dp(7) : ui.dp(5) / 2f);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        text.setTextAlign(Paint.Align.CENTER);
        if (!large) {
            setBackground(ui.ripple(0, 22));
            setFocusable(true);
            setOnClickListener(v -> open.run());
            setTooltipText("上下文与额度");
        }
        show(TokenUsage.Context.EMPTY);
    }

    void show(TokenUsage.Context next) {
        if (next.equals(current)) return;
        current = next;
        label = next.percent();
        text.setTextSize(ui.dp(large ? 21 : 10));
        float width = text.measureText(label);
        int room = ui.dp(large ? 62 : 21);
        if (width > room) text.setTextSize(text.getTextSize() * room / width);
        setContentDescription((next.known() ? "上下文已用 " + label : "暂无上下文占比")
                + (large ? "" : "，查看上下文详情、缓存命中率与账号剩余额度"));
        invalidate();
    }

    @Override public CharSequence getAccessibilityClassName() {
        return large ? "android.widget.ImageView" : "android.widget.Button";
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float x = getWidth() / 2f, y = getHeight() / 2f;
        float radius = large ? Math.min(x, y) - ui.dp(5) : ui.dp(14);
        stroke.setColor(ui.line);
        canvas.drawCircle(x, y, radius, stroke);
        int color = current.fraction() >= .9 ? ui.danger : ui.accent;
        if (current.fraction() > 0) {
            stroke.setColor(color);
            canvas.drawArc(x - radius, y - radius, x + radius, y + radius,
                    -90, (float) (360 * current.fraction()), false, stroke);
        }
        text.setColor(current.known() ? current.fraction() >= .9 ? ui.danger : ui.ink : ui.muted);
        canvas.drawText(label, x, y - (text.ascent() + text.descent()) / 2, text);
    }
}
