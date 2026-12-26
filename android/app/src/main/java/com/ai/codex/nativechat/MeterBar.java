package com.ai.codex.nativechat;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** A small, deterministic track with no theme-dependent padding. The adjacent label reads the value. */
final class MeterBar extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int track;
    private final int color;
    private final double ratio;

    MeterBar(ChatStyle ui, double ratio, int color) {
        super(ui.activity);
        this.track = ui.line;
        this.color = color;
        this.ratio = Math.max(0, Math.min(1, ratio));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight(), r = h / 2;
        paint.setColor(track);
        canvas.drawRoundRect(0, 0, w, h, r, r, paint);
        if (ratio <= 0) return;
        paint.setColor(color);
        float filled = Math.min(w, Math.max(1, (float) (w * ratio)));
        canvas.drawRoundRect(0, 0, filled, h, r, r, paint);
    }
}
