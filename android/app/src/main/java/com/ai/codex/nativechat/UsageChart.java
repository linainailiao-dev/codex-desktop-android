package com.ai.codex.nativechat;

import com.ai.codex.nativechat.usage.TokenUsage;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import java.util.List;
import java.util.Locale;

/** One series of local-calendar totals. An interval with unreported usage only is a gap. */
final class UsageChart extends View {
    record Point(String tick, String date, long amount, int missing) {
        String details() {
            return date + "   ·   " + (amount < 0 ? "Token 未上报"
                    : TokenUsage.number(amount) + " Token" + (missing > 0 ? "（部分）" : ""));
        }
    }

    private final ChatStyle ui;
    private final List<Point> points;
    private final TextView readout;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path(), area = new Path();
    private final double maximum;
    private final String[] ticks = new String[5];
    private final int slop;
    private float left, right, top, bottom, downX, downY;
    private int selected = -1;
    private boolean dragging;
    private Shader fill;

    UsageChart(ChatStyle ui, List<Point> points, TextView readout) {
        super(ui.activity);
        this.ui = ui;
        this.points = points;
        this.readout = readout;
        slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        long peak = 0;
        int last = 0;
        for (int i = 0; i < points.size(); i++) {
            long value = points.get(i).amount;
            if (value > 0) last = i;
            peak = Math.max(peak, value);
        }
        double step = Math.pow(10, Math.floor(Math.log10(Math.max(1, peak) / 4.0)));
        maximum = Math.max(4, Math.ceil(peak / (4 * step)) * 4 * step);
        for (int i = 0; i < ticks.length; i++) ticks[i] = axis(maximum * i / 4);
        paint.setTextSize(ui.dp(11) * Math.min(1.18f, getResources().getConfiguration().fontScale));
        paint.setStrokeCap(Paint.Cap.ROUND);
        setFocusable(true);
        setClickable(true);
        setContentDescription("Token 用量折线图，左右滑动查看各时段用量");
        select(last);
    }

    private static String axis(double n) {
        double unit = n >= 1e8 ? 1e8 : n >= 1e4 ? 1e4 : 1;
        String label = unit == 1e8 ? "亿" : unit == 1e4 ? "万" : "";
        double value = n / unit;
        return String.format(Locale.US, value % 1 < .001 ? "%.0f" : "%.1f", value) + label;
    }

    private float x(int index) {
        return points.size() <= 1 ? (left + right) / 2
                : left + (right - left) * index / (points.size() - 1);
    }

    private float y(long amount) {
        return bottom - (float) (amount / maximum) * (bottom - top);
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        left = ui.dp(8);
        for (int i = 0; i <= 4; i++) left = Math.max(left, ui.dp(9) + paint.measureText(ticks[i]));
        right = Math.max(left + 1, w - ui.dp(8));
        top = ui.dp(12);
        bottom = h - ui.dp(26);
        fill = new LinearGradient(0, top, 0, bottom, (ui.accent & 0xffffff) | 0x49000000,
                ui.accent & 0xffffff, Shader.TileMode.CLAMP);
        path.rewind();
        area.rewind();
        boolean open = false;
        for (int i = 0; i < points.size(); i++) {
            long amount = points.get(i).amount;
            if (amount < 0) { open = false; continue; }
            float x = x(i), y = y(amount);
            if (!open) {
                path.moveTo(x, y);
                area.moveTo(x, bottom);
            } else path.lineTo(x, y);
            area.lineTo(x, y);
            open = true;
            if (i + 1 == points.size() || points.get(i + 1).amount < 0) {
                area.lineTo(x, bottom);
                area.close();
            }
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(Paint.Align.RIGHT);
        paint.setStrokeWidth(Math.max(1f, ui.dp(1) / 2f));
        for (int i = 0; i <= 4; i++) {
            float y = bottom - (bottom - top) * i / 4;
            paint.setColor(ui.line);
            canvas.drawLine(left, y, right, y, paint);
            paint.setColor(ui.muted);
            canvas.drawText(ticks[i], left - ui.dp(6), y + ui.dp(4), paint);
        }
        int labels = Math.min(points.size(), Math.max(2, (int) ((right - left) / ui.dp(58))));
        for (int i = 0; i < labels; i++) {
            int index = labels == 1 ? 0 : Math.round((float) i * (points.size() - 1) / (labels - 1));
            paint.setTextAlign(labels == 1 ? Paint.Align.CENTER : i == 0 ? Paint.Align.LEFT
                    : i + 1 == labels ? Paint.Align.RIGHT : Paint.Align.CENTER);
            canvas.drawText(points.get(index).tick, x(index), bottom + ui.dp(19), paint);
        }
        paint.setShader(fill);
        canvas.drawPath(area, paint);
        paint.setShader(null);
        paint.setColor(ui.accent);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(ui.dp(2));
        paint.setStrokeJoin(Paint.Join.ROUND);
        canvas.drawPath(path, paint);
        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < points.size(); i++) {
            long amount = points.get(i).amount;
            if (amount >= 0 && (points.size() <= 14 || (i == 0 || points.get(i-1).amount < 0)
                    && (i == points.size()-1 || points.get(i+1).amount < 0)))
                canvas.drawCircle(x(i), y(amount), ui.dp(3), paint);
        }
        float x = x(selected);
        paint.setAlpha(80);
        paint.setStrokeWidth(ui.dp(1));
        canvas.drawLine(x, top, x, bottom, paint);
        paint.setAlpha(255);
        long value = points.get(selected).amount;
        if (value >= 0) {
            float y = y(value);
            paint.setAlpha(38);
            canvas.drawCircle(x, y, ui.dp(8), paint);
            paint.setColor(ui.paper);
            canvas.drawCircle(x, y, ui.dp(5), paint);
            paint.setColor(ui.accent);
            canvas.drawCircle(x, y, ui.dp(3), paint);
        }
    }

    private boolean select(int i) {
        if (i == selected || i < 0 || i >= points.size()) return false;
        selected = i;
        String title = points.get(i).details();
        readout.setText(title);
        setStateDescription(title);
        invalidate();
        return true;
    }

    private void selectAt(float x) {
        float portion = Math.max(0, Math.min(1, (x - left) / Math.max(1, right - left)));
        select(Math.round(portion * (points.size() - 1)));
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> { downX = x; downY = event.getY(); dragging = false; }
            case MotionEvent.ACTION_MOVE -> {
                if (!dragging && Math.abs(x - downX) > slop && Math.abs(x - downX) > Math.abs(event.getY() - downY)) {
                    dragging = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (dragging) selectAt(x);
            }
            case MotionEvent.ACTION_UP -> {
                selectAt(x);
                if (!dragging) performClick();
                getParent().requestDisallowInterceptTouchEvent(false);
            }
            case MotionEvent.ACTION_CANCEL -> getParent().requestDisallowInterceptTouchEvent(false);
        }
        return true;
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    @Override public boolean onKeyDown(int key, KeyEvent event) {
        if (key == KeyEvent.KEYCODE_DPAD_LEFT && select(selected - 1)) return true;
        if (key == KeyEvent.KEYCODE_DPAD_RIGHT && select(selected + 1)) return true;
        return super.onKeyDown(key, event);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setScrollable(points.size() > 1);
        if (selected > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        if (selected < points.size() - 1) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return select(selected + 1);
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return select(selected - 1);
        return super.performAccessibilityAction(action, arguments);
    }
}
