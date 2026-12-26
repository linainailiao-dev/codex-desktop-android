package com.ai.codex.nativechat;

import android.animation.ValueAnimator;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.ai.codex.R;
import java.util.function.Consumer;

/** The chat reserves only the resting handle. The workbench slides over that fixed viewport. */
final class Workbench extends ViewGroup {
    private static final int SHELL = 0, AGENTS = 1, WEB = 2, FILES = 3;
    private final ChatStyle ui;
    private final NativeChatActivity host;
    private final View chat, scrim, bottomFill, divider;
    private final EditText editor;
    private final Runnable closePicker;
    private final LinearLayout sheet, tabs;
    private final FrameLayout handle, body;
    private final TextView[] buttons = new TextView[4];
    private final ImageButton expand;
    private final AgentPanel agents;
    private final TerminalPanel terminal;
    private final BrowserPanel browser;
    private final FilePanel files;
    private final int slop;
    private int tab, level, usable, sheetHeight, collapsed, half;
    private float position, startY, startX, startHeight;
    private boolean watching, dragging, background, small;
    private int imeBottom, barAppearance = -1, chatAccessibility;
    private Insets bars = Insets.NONE;
    private ValueAnimator animation;
    private VelocityTracker velocity;
    private Runnable removeBack;

    Workbench(NativeChatActivity host, ChatStyle ui, View chat, EditText editor,
              Consumer<String> quote, Runnable closePicker) {
        super(host);
        this.ui = ui;
        this.host = host;
        this.chat = chat;
        this.editor = editor;
        this.closePicker = closePicker;
        slop = ViewConfiguration.get(host).getScaledTouchSlop();
        setBackgroundColor(ui.paper);
        setFocusableInTouchMode(true);
        addView(chat);
        scrim = new View(host);
        scrim.setBackgroundColor(android.graphics.Color.BLACK);
        scrim.setVisibility(INVISIBLE);
        scrim.setContentDescription("收起悬浮工作台");
        scrim.setOnClickListener(v -> snap(0));
        addView(scrim);
        sheet = ui.column();
        sheet.setClickable(true);
        sheet.setFocusableInTouchMode(true);
        sheet.setBackgroundColor(ui.paper);
        sheet.setAccessibilityPaneTitle("工作台");
        addView(sheet);
        handle = new FrameLayout(host);
        handle.setContentDescription("展开工作台，上滑可全屏");
        handle.setFocusable(true);
        handle.setOnClickListener(v -> snap(level == 0 ? 1 : 0));
        var pill = new View(host);
        pill.setBackground(ui.shape(ui.dark ? 0xff686b74 : 0xffb9bec8, 4, 0));
        handle.addView(pill, new FrameLayout.LayoutParams(ui.dp(46), ui.dp(5), Gravity.CENTER));
        sheet.addView(handle, -1, ui.dp(48));
        tabs = ui.row();
        ui.pad(tabs, 8, 0, 4, 2);
        var labels = new String[]{"终端", "子代理", "浏览器", "文件"};
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            var button = buttons[i] = ui.action(labels[i], ui.ink, 0, () -> choose(index));
            ui.single(button);
            button.setHorizontallyScrolling(false);
            button.setMinHeight(ui.dp(40));
            button.setAutoSizeTextTypeUniformWithConfiguration(11, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            ui.pad(button, 2, 1, 2, 1);
            tabs.addView(button, ui.flex());
        }
        expand = ui.icon(R.drawable.ic_workbench_expand, "全屏工作台", () -> snap(level == 2 ? 1 : 2));
        tabs.addView(expand);
        tabs.addView(ui.icon(R.drawable.ic_chat_down, "收起工作台", () -> snap(0)));
        sheet.addView(tabs, -1, ui.dp(48));
        divider = new View(host);
        divider.setBackgroundColor(ui.line);
        sheet.addView(divider, -1, Math.max(1, ui.dp(1) / 2));
        body = new FrameLayout(host);
        sheet.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        // This strip belongs to the sheet so its lower shadow ends outside the window.
        bottomFill = new View(host);
        bottomFill.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        sheet.addView(bottomFill, -1, 0);
        terminal = new TerminalPanel(host, ui);
        agents = new AgentPanel(host, ui, text -> { snap(0); quote.accept(text); });
        browser = new BrowserPanel(host, ui);
        files = new FilePanel(host, ui);
        body.addView(terminal.view(), -1, -1);
        body.addView(agents.view(), -1, -1);
        body.addView(browser.view(), -1, -1);
        body.addView(files.view(), -1, -1);
        paintTabs();
        sync();
    }

    void insets(Insets next, int ime) {
        if (imeBottom == ime && bars.equals(next)) return;
        imeBottom = ime;
        bars = next;
        requestLayout();
    }

    private void systemBars() {
        boolean darkBottom = tab == SHELL && sheetHeight > collapsed && bars.bottom > 0;
        int status = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
        int nav = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        int appearance = ui.dark ? 0 : status | (darkBottom ? 0 : nav);
        if (barAppearance == appearance) return;
        var controller = getWindowInsetsController();
        if (controller == null) return;
        barAppearance = appearance;
        controller.setSystemBarsAppearance(appearance, status | nav);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) {
            barAppearance = -1;
            systemBars();
        }
    }

    void changed(ChatSession.State state) {
        agents.changed(state);
        terminal.changed(state);
        files.changed(state);
    }

    private void choose(int next) {
        if (tab == next) return;
        if (sheet.hasFocus()) dismissKeyboard();
        tab = next;
        paintTabs();
        requestLayout();
        sync();
    }

    void openAgent(Timeline.Row row) {
        agents.open(row);
        choose(AGENTS);
        if (level == 0) snap(1);
    }

    void openSource(String path, java.util.List<ChatFiles.Spot> locations) {
        choose(FILES);
        if (level == 0) snap(1);
        files.open(path, locations);
    }

    void preview(Uri uri) {
        choose(WEB);
        if (level == 0) snap(1);
        browser.fromChat(uri);
    }

    private void paintTabs() {
        for (int i = 0; i < buttons.length; i++) {
            boolean on = tab == i;
            buttons[i].setSelected(on);
            buttons[i].setTextColor(on ? ui.accent : ui.muted);
            buttons[i].setBackground(ui.ripple(on ? ui.tint : 0, 13));
            body.getChildAt(i).setVisibility(on ? VISIBLE : GONE);
        }
    }

    private void sync() {
        boolean shown = level > 0 && !background;
        terminal.active(shown && tab == SHELL);
        agents.active(shown && tab == AGENTS);
        browser.active(shown && tab == WEB);
        files.active(shown && tab == FILES);
        handle.setContentDescription(level == 0 ? "展开工作台，上滑可全屏" : "收起工作台，拖动调整高度");
        expand.setImageResource(level == 2 ? R.drawable.ic_workbench_restore : R.drawable.ic_workbench_expand);
        expand.setContentDescription(level == 2 ? "半屏工作台" : "全屏工作台");
        if (Build.VERSION.SDK_INT >= 33 && shown && removeBack == null) {
            var dispatcher = host.getOnBackInvokedDispatcher();
            android.window.OnBackInvokedCallback callback = this::back;
            dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            removeBack = () -> dispatcher.unregisterOnBackInvokedCallback(callback);
        }
        if (!shown && removeBack != null) { removeBack.run(); removeBack = null; }
    }

    boolean back() {
        if (level == 0) return false;
        if (tab == AGENTS && agents.back() || tab == WEB && browser.back() || tab == FILES && files.back()) return true;
        snap(level - 1);
        return true;
    }

    private void dismissKeyboard() {
        requestFocus();
        var ime = getWindowInsetsController();
        if (ime != null) ime.hide(WindowInsets.Type.ime());
    }

    private void snap(int next) {
        if (animation != null) animation.cancel();
        closePicker.run();
        if (next == 0 && sheet.hasFocus() || next > 0 && editor.hasFocus()) dismissKeyboard();
        level = next;
        sync();
        animation = ValueAnimator.ofFloat(position, next);
        animation.setDuration(210);
        animation.setInterpolator(new android.view.animation.DecelerateInterpolator());
        animation.addUpdateListener(value -> {
            position = (float) value.getAnimatedValue();
            requestLayout();
        });
        animation.start();
    }

    @Override protected void onMeasure(int width, int height) {
        int w = MeasureSpec.getSize(width), h = MeasureSpec.getSize(height);
        setMeasuredDimension(w, h);
        // Only the chat editor's keyboard resizes the conversation. Terminal and browser
        // keyboards affect the overlay alone, including when it is being dragged.
        int handleSpace = ui.dp(48);
        int bottom = Math.max(bars.bottom, imeBottom);
        int chatInset = editor.hasFocus() ? bottom : bars.bottom;
        chat.measure(exact(w), exact(h - chatInset - handleSpace));
        scrim.measure(exact(w), exact(h));
        usable = Math.max(0, h - bars.top - bottom);
        collapsed = Math.min(handleSpace, usable);
        half = usable < ui.dp(462) ? usable : usable / 2;
        sheetHeight = Math.round(position <= 1 ? collapsed + position * (half - collapsed)
                : half + (position - 1) * (usable - half));
        boolean tiny = usable < ui.dp(280) && sheetHeight > collapsed;
        boolean opened = sheetHeight > collapsed;
        if (tiny != small || opened != (tabs.getVisibility() == VISIBLE)) {
            small = tiny;
            tabs.setVisibility(opened ? VISIBLE : GONE);
            body.setVisibility(opened ? VISIBLE : GONE);
            divider.setVisibility(opened ? VISIBLE : GONE);
            handle.getLayoutParams().height = opened ? (tiny ? 0 : ui.dp(27)) : ui.dp(48);
            sheet.setElevation(opened ? ui.dp(6) : 0);
            if (opened && !tiny) {
                GradientDrawable shape = ui.shape(ui.paper, 0, 0);
                float r = ui.dp(20);
                shape.setCornerRadii(new float[]{r,r,r,r,0,0,0,0});
                sheet.setBackground(shape);
            } else sheet.setBackgroundColor(ui.paper);
        }
        sheet.setPadding(bars.left, 0, bars.right, 0);
        // In full screen the sheet's outer height is constant even when the IME opens.
        var space = bottomFill.getLayoutParams();
        if (space.height != bottom) {
            space.height = bottom;
            bottomFill.setLayoutParams(space);
        }
        int color = opened && tab == SHELL ? TerminalPanel.KEY_BAR_COLOR : ui.paper;
        if (!(bottomFill.getBackground() instanceof android.graphics.drawable.ColorDrawable fill)
                || fill.getColor() != color) bottomFill.setBackgroundColor(color);
        sheet.measure(exact(w), exact(sheetHeight + bottom));
    }

    private static int exact(int value) { return MeasureSpec.makeMeasureSpec(Math.max(0, value), MeasureSpec.EXACTLY); }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        chat.layout(0, 0, chat.getMeasuredWidth(), chat.getMeasuredHeight());
        scrim.layout(0, 0, getWidth(), getHeight());
        boolean opened = sheetHeight > collapsed;
        if (opened != (scrim.getVisibility() == VISIBLE)) {
            if (opened) chatAccessibility = chat.getImportantForAccessibility();
            chat.setImportantForAccessibility(opened ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS : chatAccessibility);
            scrim.setVisibility(opened ? VISIBLE : INVISIBLE);
        }
        scrim.setAlpha(Math.min(1f, position) * (ui.dark ? 0.25f : 0.12f));
        sheet.layout(0, getHeight() - sheet.getMeasuredHeight(), getWidth(), getHeight());
        systemBars();
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                startY = event.getY();
                startX = event.getX();
                startHeight = sheetHeight;
                dragging = false;
                watching = startX >= bars.left && startX < getWidth() - bars.right
                        && startY >= sheet.getTop() && startY < sheet.getTop() + Math.min(sheetHeight, ui.dp(48));
                if (velocity != null) velocity.recycle();
                velocity = null;
                if (watching) {
                    velocity = VelocityTracker.obtain();
                    velocity.addMovement(event);
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
            }
            case MotionEvent.ACTION_MOVE -> {
                if (watching && Math.abs(startY - event.getY()) > slop
                        && Math.abs(startY - event.getY()) > Math.abs(startX - event.getX())) {
                    if (animation != null) animation.cancel();
                    dragging = true;
                    return true;
                }
            }
            case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> finishGesture();
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!dragging) return super.onTouchEvent(event);
        velocity.addMovement(event);
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            float h = Math.max(collapsed, Math.min(usable, startHeight + startY - event.getY()));
            if (half == usable) position = (h - collapsed) / Math.max(1, usable - collapsed);
            else position = h < half ? (h - collapsed) / (half - collapsed) : 1 + (h - half) / (usable - half);
            requestLayout();
        } else if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            velocity.computeCurrentVelocity(1000);
            float speed = -velocity.getYVelocity();
            int next = Math.round(position);
            if (Math.abs(speed) > ui.dp(780)) next = speed > 0 ? 2 : 0;
            if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) next = level;
            finishGesture();
            snap(next);
        }
        return true;
    }

    private void finishGesture() {
        if (velocity != null) velocity.recycle();
        velocity = null;
        dragging = watching = false;
    }

    void save(Bundle out) {
        out.putInt("bench-tab", tab);
        out.putInt("bench-level", level);
        agents.save(out);
        browser.save(out);
        files.save(out);
    }

    void restore(Bundle saved) {
        tab = saved.getInt("bench-tab", 0);
        level = saved.getInt("bench-level", 0);
        position = level;
        agents.restore(saved);
        browser.restore(saved);
        files.restore(saved);
        paintTabs();
        sync();
        requestLayout();
    }

    void foregrounded() { background = false; sync(); }
    void backgrounded() {
        if (sheet.hasFocus()) dismissKeyboard();
        background = true;
        sync();
    }

    void release() {
        if (animation != null) animation.cancel();
        finishGesture();
        background = true;
        sync();
        agents.release();
        browser.release();
        files.release();
        terminal.release();
    }
}
