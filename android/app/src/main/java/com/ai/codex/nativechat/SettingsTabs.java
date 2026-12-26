package com.ai.codex.nativechat;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.widget.LinearLayout;
import java.util.function.IntConsumer;

/** One selected segment across the plugin and usage pages. Each label is a real focusable control. */
final class SettingsTabs extends LinearLayout {
    private final ChatStyle ui;
    private final Paint thumb = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final IntConsumer onChange;
    private int selected;
    private float position;
    private ValueAnimator motion;

    SettingsTabs(ChatStyle ui, String[] labels, int initial, IntConsumer onChange) {
        super(ui.activity);
        this.ui = ui;
        this.onChange = onChange;
        setOrientation(HORIZONTAL);
        setBackground(ui.shape(ui.surface, 16, 0));
        setWillNotDraw(false);
        ui.pad(this, 4, 4, 4, 4);
        thumb.setColor(ui.paper);
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            var tab = ui.action(labels[i], ui.muted, 0, () -> {
                if (selected == index) return;
                select(index);
                onChange.accept(index);
            });
            tab.setMinHeight(ui.dp(41));
            ui.pad(tab, 2, 3, 2, 3);
            tab.setGravity(android.view.Gravity.CENTER);
            addView(tab, new LayoutParams(0, -1, 1));
        }
        setMinimumHeight(ui.dp(49));
        select(initial);
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        for (int i = 0; i < getChildCount(); i++) getChildAt(i).setEnabled(enabled);
    }

    void select(int index) {
        if (motion != null) motion.cancel();
        selected = index;
        for (int i = 0; i < getChildCount(); i++) {
            var tab = (android.widget.TextView) getChildAt(i);
            tab.setSelected(i == index);
            tab.setTextColor(i == index ? ui.ink : ui.muted);
        }
        if (position == index || !isLaidOut() || !ValueAnimator.areAnimatorsEnabled()) {
            position = index;
            invalidate();
            return;
        }
        motion = ValueAnimator.ofFloat(position, index);
        motion.setDuration(165);
        motion.setInterpolator(new android.view.animation.DecelerateInterpolator());
        motion.addUpdateListener(a -> {
            position = (float) a.getAnimatedValue();
            invalidate();
        });
        motion.start();
    }

    @Override protected void onDetachedFromWindow() {
        if (motion != null) motion.cancel();
        position = selected;
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int start = (int) position;
        View a = getChildAt(start), b = getChildAt(Math.min(start + 1, getChildCount() - 1));
        float t = position - start;
        float left = a.getLeft() + (b.getLeft() - a.getLeft()) * t;
        float right = a.getRight() + (b.getRight() - a.getRight()) * t;
        float radius = ui.dp(13);
        canvas.drawRoundRect(left, a.getTop(), right, a.getBottom(), radius, radius, thumb);
    }
}
