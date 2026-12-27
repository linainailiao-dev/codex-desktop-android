package com.ai.codex.nativechat;

import com.ai.codex.nativechat.markdown.MarkdownRenderer;

import android.content.Intent;
import android.graphics.Path;
import android.graphics.Region;
import android.net.Uri;
import android.text.Spanned;
import android.text.style.ClickableSpan;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.TextView;

/** Route link taps while keeping native text selection and long press behavior. */
final class ChatMarkdown {
    private final ChatStyle ui;
    private final ChatTextActions actions;
    private final MarkdownRenderer renderer;

    private final Runnable beforePreview;

    ChatMarkdown(ChatStyle ui, ChatTextActions actions) { this(ui, actions, () -> { }); }

    ChatMarkdown(ChatStyle ui, ChatTextActions actions, Runnable beforePreview) {
        this.ui = ui;
        this.actions = actions;
        this.beforePreview = beforePreview;
        renderer = new MarkdownRenderer(ui.surface, WebLink::new);
    }

    CharSequence render(String input, boolean styled) {
        return renderer.render(input, styled);
    }

    private final class WebLink extends ClickableSpan {
        private final Uri uri;
        private final boolean fromAgent;
        WebLink(Uri uri, boolean fromAgent) { this.uri = uri; this.fromAgent = fromAgent; }
        @Override public void onClick(View widget) {
            if (ui.activity.isFinishing() || ui.activity.isDestroyed()) return;
            if (ui.activity instanceof NativeChatActivity host && (fromAgent || BrowserPanel.local(uri))) {
                beforePreview.run();
                host.preview(uri);
                return;
            }
            try {
                ui.activity.startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
            } catch (RuntimeException unavailable) { ui.toast("无法打开网页，请检查浏览器或默认应用"); }
        }
    }

    // Keep the native selection movement method. A drag, long press or selection handle must never launch a URL.
    void enableLinks(TextView view) {
        view.setLinkTextColor(ui.accent);
        view.setLinksClickable(false);
        int slop = ViewConfiguration.get(ui.activity).getScaledTouchSlop();
        view.setOnTouchListener(new View.OnTouchListener() {
            private WebLink pressed;
            private float x, y;
            @Override public boolean onTouch(View v, MotionEvent e) {
                int action = e.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    x = e.getX();
                    y = e.getY();
                    pressed = actions.selecting() || view.hasSelection() ? null : hit(view, x, y);
                } else if (pressed != null) {
                    if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN
                            || Math.hypot(e.getX() - x, e.getY() - y) > slop || actions.selecting() || view.hasSelection()
                            || e.getEventTime() - e.getDownTime() >= ViewConfiguration.getLongPressTimeout()) {
                        pressed = null;
                    } else if (action == MotionEvent.ACTION_UP) {
                        WebLink link = pressed;
                        pressed = null;
                        if (hit(view, e.getX(), e.getY()) != link) return false;
                        MotionEvent cancel = MotionEvent.obtain(e);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        view.onTouchEvent(cancel);
                        cancel.recycle();
                        link.onClick(view);
                        return true;
                    }
                }
                return false;
            }
        });
    }

    private static WebLink hit(TextView view, float x, float y) {
        if (!(view.getText() instanceof Spanned text)) return null;
        var layout = view.getLayout();
        if (layout == null) return null;
        x += view.getScrollX() - view.getTotalPaddingLeft();
        y += view.getScrollY() - view.getTotalPaddingTop();
        if (y < 0 || y >= layout.getHeight()) return null;
        int line = layout.getLineForVertical((int) y);
        if (x < layout.getLineLeft(line) || x >= layout.getLineRight(line)) return null;
        int at = layout.getOffsetForHorizontal(line, x);
        for (WebLink link : text.getSpans(at, at, WebLink.class)) {
            Path path = new Path();
            layout.getSelectionPath(text.getSpanStart(link), text.getSpanEnd(link), path);
            Region bounds = new Region();
            bounds.setPath(path, new Region(0, layout.getLineTop(line), layout.getWidth(), layout.getLineBottom(line)));
            if (bounds.contains((int) x, (int) y)) return link;
        }
        return null;
    }
}
