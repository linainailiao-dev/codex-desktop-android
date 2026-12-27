package com.ai.codex.nativechat;

import com.ai.codex.nativechat.timeline.CommandSummary;
import com.ai.codex.nativechat.timeline.Timeline;

import android.graphics.Typeface;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.ai.codex.R;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** An inline terminal with a fixed title and result. Only the output viewport scrolls. */
final class ShellPanel extends LinearLayout {
    private final ChatStyle ui;
    private final TextView output, result;
    private final ScrollView vertical;
    private final HorizontalScrollView horizontal;
    private Timeline.Row row;
    private static final ThreadPoolExecutor COLORS = new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), r -> new Thread(r, "shell-colors"));
    private final Runnable highlight = this::highlight;
    private FutureTask<Void> pending;
    private boolean visible, colored;
    private int revision;

    ShellPanel(ChatStyle ui, ChatTextActions actions) {
        super(ui.activity);
        this.ui = ui;
        setOrientation(VERTICAL);
        setBackground(ui.shape(ui.surface, 11, ui.line));
        setClipToOutline(true);
        LinearLayout header = ui.row();
        ui.pad(header, 11, 0, 2, 0);
        header.addView(ui.label("Shell", 12, ui.muted, true), ui.flex());
        var copy = ui.icon(R.drawable.ic_chat_copy, "复制命令和输出", () -> {
            if (row != null) ui.copy(row.text());
        });
        copy.setColorFilter(ui.muted);
        ui.pad(copy, 10, 9, 10, 9);
        header.addView(copy, ui.dp(40), ui.dp(36));
        addView(header, -1, -2);
        vertical = new ScrollView(ui.activity) {
            private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
            private float x, y;
            @Override protected void onMeasure(int width, int height) {
                int max = Math.min(ui.dp(208), Math.max(ui.dp(112), getResources().getDisplayMetrics().heightPixels / 4));
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST));
            }
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    x = event.getX();
                    y = event.getY();
                    getParent().requestDisallowInterceptTouchEvent(true);
                } else if (action == MotionEvent.ACTION_MOVE && !actions.selecting()) {
                    float dx = event.getX() - x, dy = event.getY() - y;
                    if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)
                            && !canScrollVertically(dy < 0 ? 1 : -1))
                        getParent().requestDisallowInterceptTouchEvent(false);
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                    getParent().requestDisallowInterceptTouchEvent(false);
                return super.dispatchTouchEvent(event);
            }
        };
        vertical.setVerticalScrollBarEnabled(true);
        vertical.setScrollbarFadingEnabled(false);
        horizontal = new HorizontalScrollView(ui.activity);
        horizontal.setHorizontalScrollBarEnabled(true);
        horizontal.setScrollbarFadingEnabled(false);
        horizontal.setFillViewport(true);
        output = ui.label("", 12, ui.ink, false);
        output.setTextDirection(TEXT_DIRECTION_LTR);
        output.setTypeface(Typeface.MONOSPACE);
        output.setLineSpacing(ui.dp(2), 1f);
        ui.pad(output, 11, 4, 13, 8);
        actions.selectable(output, () -> row == null ? "" : row.text());
        horizontal.addView(output, -2, -2);
        vertical.addView(horizontal, -1, -2);
        addView(vertical, -1, -2);
        result = ui.label("", 12, ui.muted, false);
        result.setGravity(Gravity.END);
        ui.pad(result, 10, 5, 11, 9);
        addView(result, -1, -2);
    }

    @Override public void onVisibilityAggregated(boolean shown) {
        super.onVisibilityAggregated(shown);
        visible = shown;
        if (shown) schedule(); else cancel();
    }

    @Override protected void onDetachedFromWindow() {
        visible = false;
        cancel();
        super.onDetachedFromWindow();
    }

    private void cancel() {
        revision++;
        removeCallbacks(highlight);
        if (pending != null) {
            pending.cancel(true);
            COLORS.remove(pending);
            pending = null;
        }
    }

    private void schedule() {
        if (!visible || row == null || colored || pending != null) return;
        removeCallbacks(highlight);
        // Let the expansion animation and bursts of streaming output settle.
        postDelayed(highlight, row.streaming() ? 240 : 100);
    }

    private void highlight() {
        if (!visible || !isShown() || !isAttachedToWindow() || row == null || colored || pending != null) return;
        int ticket = revision;
        Timeline.Row source = row;
        pending = new FutureTask<>(() -> {
            CharSequence styled = ShellSyntax.highlight(source, ui.dark, ui.danger);
            if (!Thread.currentThread().isInterrupted()) ui.activity.getMainExecutor().execute(() -> {
                if (ticket != revision) return;
                pending = null;
                if (!visible || !isAttachedToWindow() || !isShown() || source != row || output.hasSelection()) return;
                output.setText(styled, TextView.BufferType.EDITABLE);
                colored = true;
            });
            return null;
        });
        COLORS.execute(pending);
    }

    void bind(Timeline.Row next) {
        if (next == row) return;
        boolean same = row != null && row.key().equals(next.key());
        cancel();
        if (!same || row.commandEnd() != next.commandEnd() || !row.text().equals(next.text())) colored = false;
        if (same && next.text().startsWith(row.text())) {
            if (next.text().length() > row.text().length())
                output.append(next.text(), row.text().length(), next.text().length());
        } else {
            if (output.hasFocus()) output.clearFocus();
            output.setText(next.text(), TextView.BufferType.EDITABLE);
        }
        if (!same) {
            vertical.scrollTo(0, 0);
            horizontal.scrollTo(0, 0);
        }
        row = next;
        schedule();
        boolean failed = CommandSummary.failed(next);
        String code = CommandSummary.exit(next);
        result.setText(next.streaming() ? "执行中…" : next.title().contains("已拒绝") ? "已拒绝"
                : failed ? "失败" + (code.isEmpty() ? "" : " · " + code)
                : "退出码 0".equals(code) ? "✓ 成功" : "已结束");
        result.setTextColor(failed ? ui.danger : next.streaming() ? ui.accent : ui.muted);
    }
}
