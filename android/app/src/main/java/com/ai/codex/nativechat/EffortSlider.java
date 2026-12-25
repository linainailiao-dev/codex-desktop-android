package com.ai.codex.nativechat;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.widget.SeekBar;
import java.util.List;
import java.util.function.Consumer;

/** Native range semantics, including TalkBack and keyboard steps. Drag previews stay local until release. */
final class EffortSlider extends SeekBar {
    private final ChatStyle ui;
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rail = new RectF();
    private final Path clip = new Path();
    private final Path infinity = new Path();
    private final Consumer<String> preview, choose;
    private List<String> levels = List.of();
    private int selected, persistent = -1;
    private boolean tracking, cancelling;
    private LinearGradient normal, stars;
    private float radius, cy, start, end;

    EffortSlider(ChatStyle ui, Consumer<String> preview, Consumer<String> choose) {
        super(ui.activity);
        this.ui = ui;
        this.preview = preview;
        this.choose = choose;
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setBackground(null);
        setProgressDrawable(null);
        setThumb(null);
        setSplitTrack(false);
        setMin(0);
        setMax(0);
        setPadding(ui.dp(18), 0, ui.dp(18), 0);
        setContentDescription("思考强度");
        setSaveEnabled(false);
        setOnSeekBarChangeListener(new OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar range) { tracking = true; }
            @Override public void onProgressChanged(SeekBar range, int value, boolean user) {
                invalidate();
                if (value >= levels.size()) return;
                String label = levels.get(value);
                setStateDescription(SettingsSheet.effort(label));
                if (!user || cancelling) return;
                preview.accept(label);
                if (tracking) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                else commit();
            }
            @Override public void onStopTrackingTouch(SeekBar range) {
                tracking = false;
                if (cancelling) {
                    setProgress(selected);
                    if (selected < levels.size()) preview.accept(levels.get(selected));
                } else commit();
            }
        });
    }

    void bind(List<String> options, String value) {
        if (tracking && levels.equals(options)) return;
        tracking = false;
        levels = options;
        persistent = levels.indexOf("persistent");
        selected = Math.max(0, levels.indexOf(value));
        setMax(Math.max(0, levels.size() - 1));
        setKeyProgressIncrement(1);
        setProgress(selected);
        setEnabled(levels.size() > 1);
        setStateDescription(levels.isEmpty() ? "模型默认" : SettingsSheet.effort(levels.get(selected)));
        invalidate();
    }

    private void commit() {
        int value = getProgress();
        if (value < levels.size() && value != selected) {
            selected = value;
            choose.accept(levels.get(value));
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        cancelling = event.getActionMasked() == MotionEvent.ACTION_CANCEL;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN)
            getParent().requestDisallowInterceptTouchEvent(true);
        boolean handled = super.onTouchEvent(event);
        if (cancelling || event.getActionMasked() == MotionEvent.ACTION_UP)
            getParent().requestDisallowInterceptTouchEvent(false);
        cancelling = false;
        return handled;
    }

    static int color(ChatStyle ui, String level) {
        return switch (level) {
            case "persistent" -> ui.dark ? 0xffc4a2ff : 0xff763cc7;
            case "ultra" -> ui.dark ? 0xffaf8aff : 0xff7141dd;
            case "max", "xhigh" -> ui.dark ? 0xffa4afff : 0xff4a57ce;
            case "" -> ui.muted;
            default -> ui.accent;
        };
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        start = getPaddingLeft();
        end = Math.max(start + 1, w - getPaddingRight());
        cy = h / 2f;
        radius = Math.min(ui.dp(15), cy - ui.dp(1));
        normal = new LinearGradient(start, 0, end, 0,
                new int[]{0xff068cfb, 0xff277cf9, 0xff8555fa}, null, Shader.TileMode.CLAMP);
        stars = new LinearGradient(start, 0, end, 0, ui.dark ? 0xff40205e : 0xff6d39b7,
                ui.dark ? 0xff572b87 : 0xff8754dc, Shader.TileMode.CLAMP);
        float unit = ui.dp(8);
        infinity.reset();
        infinity.moveTo(0, 0);
        for (int direction : new int[]{1, -1}) {
            float x = direction * unit;
            infinity.cubicTo(x * .46f, -x * .61f, x, -x * .55f, x, 0);
            infinity.cubicTo(x, x * .55f, x * .46f, x * .61f, 0, 0);
        }
    }

    private float center(int index) {
        return start + (end - start) * index / Math.max(1, getMax());
    }

    @Override protected synchronized void onDraw(Canvas canvas) {
        if (levels.isEmpty() || normal == null) return;
        int pos = Math.min(levels.size() - 1, getProgress());
        boolean continual = pos == persistent;
        boolean specialEnd = persistent == getMax() && persistent > 0;
        float knob = center(pos), half = ui.dp(13);
        float right = end + half;
        if (specialEnd && !continual) right = Math.max(center(persistent - 1), end - radius - ui.dp(5));
        rail.set(start - half, cy - half, right, cy + half);
        ink.setStyle(Paint.Style.FILL);
        ink.setShader(null);
        ink.setColor(ui.dark ? 0xff494750 : 0xffe3e5ec);
        canvas.drawRoundRect(rail, half, half, ink);

        clip.reset();
        clip.addRoundRect(rail, half, half, Path.Direction.CW);
        int save = canvas.save();
        canvas.clipPath(clip);
        ink.setColor(Color.WHITE);
        ink.setShader(continual ? stars : normal);
        canvas.drawRect(rail.left, rail.top, continual ? right : knob, rail.bottom, ink);
        ink.setShader(null);
        if (continual || "ultra".equals(levels.get(pos))) {
            float drift = (SystemClock.uptimeMillis() % 24000L) / 24000f;
            float length = (continual ? right : knob) - rail.left;
            for (int i = 0; i < 28; i++) {
                float u = (i * .618034f + drift * (1 + i % 3)) % 1f;
                float v = (i * 47 % 29) / 28f;
                ink.setColor(Color.argb(75 + (i * 79 % 155), 255, 255, 255));
                canvas.drawCircle(rail.left + length * u, cy + (v - .5f) * half * 1.55f,
                        ui.dp(1) * (.6f + (i % 4) * .24f), ink);
            }
            if (ValueAnimator.areAnimatorsEnabled() && isShown() && hasWindowFocus()) postInvalidateDelayed(40);
        } else {
            for (int i = 0; i < levels.size(); i++) {
                if (i == pos || i == persistent) continue;
                ink.setColor(i < pos ? 0x99ffffff : ui.dark ? 0x77ffffff : 0x55000000);
                canvas.drawCircle(center(i), cy, ui.dp(1), ink);
            }
        }
        canvas.restoreToCount(save);
        if (specialEnd && !continual) drawKnob(canvas, end, true, false);
        drawKnob(canvas, knob, continual, true);
    }

    private void drawKnob(Canvas canvas, float x, boolean showInfinity, boolean selectedKnob) {
        float r = selectedKnob ? radius : radius - ui.dp(1);
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(ui.dark ? 0x55000000 : 0x21000000);
        canvas.drawCircle(x, cy + ui.dp(1), r + ui.dp(1), ink);
        ink.setColor(Color.WHITE);
        canvas.drawCircle(x, cy, r, ink);
        if (showInfinity) {
            int save = canvas.save();
            canvas.translate(x, cy);
            ink.setStyle(Paint.Style.STROKE);
            ink.setStrokeWidth(getResources().getDisplayMetrics().density * 1.65f);
            ink.setColor(selectedKnob ? 0xff62359b : 0xff787780);
            canvas.drawPath(infinity, ink);
            canvas.restoreToCount(save);
        }
    }
}
