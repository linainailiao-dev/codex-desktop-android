package com.ai.codex.nativechat;

import com.ai.codex.nativechat.files.ChatFiles;

import android.content.Intent;
import android.graphics.Path;
import android.graphics.Region;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.TextView;
import java.net.URI;
import java.util.regex.Pattern;

/** Format completed message bodies only. Streaming and terminal output stay plain. */
final class ChatMarkdown {
    private static final Pattern TOKEN = Pattern.compile(
            "(`{1,3})([^`]+)\\1|\\*\\*([^*]+)\\*\\*|\\[|<?https?://", Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE = Pattern.compile("\\s+(?:\"[^\"]*\"|'[^']*'|\\([^()]*\\))$");
    private final ChatStyle ui;
    private final ChatTextActions actions;

    private final Runnable beforePreview;

    ChatMarkdown(ChatStyle ui, ChatTextActions actions) { this(ui, actions, () -> { }); }

    ChatMarkdown(ChatStyle ui, ChatTextActions actions, Runnable beforePreview) {
        this.ui = ui;
        this.actions = actions;
        this.beforePreview = beforePreview;
    }

    CharSequence render(String input, boolean styled) {
        if (!styled && !input.contains("://")) return input;
        var out = new SpannableStringBuilder();
        String fence = "";
        for (String line : input.split("\n", -1)) {
            String trimmed = line.stripLeading();
            boolean marker = fence.isEmpty() ? trimmed.startsWith("```") || trimmed.startsWith("~~~")
                    : trimmed.startsWith(fence);
            if (marker) {
                fence = fence.isEmpty() ? trimmed.substring(0, 3) : "";
                if (styled) continue;
            }
            int start = out.length();
            if (marker || !fence.isEmpty()) {
                out.append(line);
                if (styled) mono(out, start);
            } else {
                int heading = 0;
                while (styled && heading < line.length() && heading < 6 && line.charAt(heading) == '#') heading++;
                if (heading > 0 && line.startsWith(" ", heading)) line = line.substring(heading + 1);
                else heading = 0;
                if (styled && (line.startsWith("- ") || line.startsWith("* "))) line = "•  " + line.substring(2);
                inline(out, line, styled);
                if (heading > 0) {
                    span(out, start, new StyleSpan(Typeface.BOLD));
                    span(out, start, new RelativeSizeSpan(heading <= 2 ? 1.15f : 1.04f));
                }
            }
            out.append('\n');
        }
        return out.length() == 0 ? input : out.delete(out.length() - 1, out.length());
    }

    private void inline(SpannableStringBuilder out, String line, boolean styled) {
        var token = TOKEN.matcher(line);
        int pos = 0;
        while (token.find(pos)) {
            int at = token.start();
            out.append(line, pos, at);
            int begin = out.length();
            pos = token.end();
            if (token.group(1) != null) {
                out.append(styled ? token.group(2) : token.group());
                if (styled) mono(out, begin);
            } else if (token.group(3) != null) {
                // The bold pattern excludes interior asterisks, so this recursion is only one level deep.
                if (styled || token.group(3).contains("://")) {
                    inline(out, token.group(3), styled);
                    span(out, begin, new StyleSpan(Typeface.BOLD));
                } else out.append(token.group());
            } else if (line.charAt(at) == '[') {
                var link = ChatFiles.linkAt(line, at);
                if (link == null) { out.append('['); continue; }
                pos = link.after();
                Uri url = at > 0 && (line.charAt(at - 1) == '!' || line.charAt(at - 1) == '\\')
                        ? null : destination(link.target());
                if (url == null) { out.append(line, at, pos); continue; }
                String label = link.label();
                if (label.length() > 4 && label.startsWith("**") && label.endsWith("**")) {
                    out.append(label, 2, label.length() - 2);
                    span(out, begin, new StyleSpan(Typeface.BOLD));
                } else if (label.length() > 2 && label.startsWith("`") && label.endsWith("`")) {
                    out.append(label, 1, label.length() - 1);
                    mono(out, begin);
                } else out.append(label.isBlank() ? url.toString() : label);
                span(out, begin, new WebLink(url, styled));
            } else {
                boolean angle = line.charAt(at) == '<';
                int end = angle ? line.indexOf('>', pos) : bareEnd(line, pos);
                if (end <= pos || end - at > 4096) { out.append(token.group()); continue; }
                String url = line.substring(angle ? at + 1 : at, end);
                Uri uri = web(url);
                pos = angle ? end + 1 : end;
                if (uri == null) out.append(line, at, pos);
                else {
                    out.append(url);
                    span(out, begin, new WebLink(uri, styled));
                }
            }
        }
        out.append(line, pos, line.length());
    }

    private static int bareEnd(String line, int end) {
        int depth = 0;
        int start = end;
        while (end < line.length()) {
            char c = line.charAt(end);
            if (Character.isWhitespace(c) || "<>\"`，。；：！？、（）【】《》「」“”".indexOf(c) >= 0) break;
            if (c == '(') depth++;
            if (c == ')') {
                if (depth == 0) break;
                depth--;
            }
            end++;
        }
        while (end > start && ".,;:!?'*]".indexOf(line.charAt(end - 1)) >= 0) end--;
        return end;
    }

    private static Uri destination(String target) {
        if (target.indexOf(' ') >= 0 || target.indexOf('\t') >= 0)
            target = TITLE.matcher(target).replaceFirst("");
        if (target.startsWith("<") && target.endsWith(">")) target = target.substring(1, target.length() - 1);
        return web(target.replace("\\(", "(").replace("\\)", ")"));
    }

    private static Uri web(String raw) {
        if (raw.length() > 4096 || raw.codePoints().anyMatch(c -> Character.getType(c) == Character.FORMAT)) return null;
        try {
            var url = URI.create(raw);
            if (!"https".equalsIgnoreCase(url.getScheme()) && !"http".equalsIgnoreCase(url.getScheme())) return null;
            if (url.getHost() == null || url.getRawUserInfo() != null || url.getPort() > 65535) return null;
            return Uri.parse(raw).normalizeScheme();
        } catch (IllegalArgumentException invalid) { return null; }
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

    private void mono(SpannableStringBuilder out, int start) {
        span(out, start, new TypefaceSpan("monospace"));
        span(out, start, new RelativeSizeSpan(.94f));
        span(out, start, new BackgroundColorSpan(ui.surface));
    }

    private static void span(SpannableStringBuilder out, int start, Object style) {
        if (start < out.length()) out.setSpan(style, start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
}
