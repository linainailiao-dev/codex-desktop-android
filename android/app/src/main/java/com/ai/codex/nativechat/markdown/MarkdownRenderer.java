package com.ai.codex.nativechat.markdown;

import com.ai.codex.nativechat.files.ChatFiles;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import java.net.URI;
import java.util.regex.Pattern;

/** Format completed chat messages without tying the parser to an Activity or a TextView. */
public final class MarkdownRenderer {
    public interface Links { ClickableSpan create(Uri uri, boolean fromAgent); }

    private static final Pattern TOKEN = Pattern.compile(
            "(`{1,3})([^`]+)\\1|\\*\\*([^*]+)\\*\\*|\\[|<?https?://", Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE = Pattern.compile("\\s+(?:\"[^\"]*\"|'[^']*'|\\([^()]*\\))$");
    private final int surface;
    private final Links links;

    public MarkdownRenderer(int surface, Links links) {
        this.surface = surface;
        this.links = links;
    }

    private static boolean inlineMarkup(String text) {
        return text.indexOf('`') >= 0 || text.contains("**") || text.contains("://");
    }

    static boolean requiresRendering(String input, boolean styled) {
        if (!styled) return input.contains("://");
        return inlineMarkup(input) || input.contains("~~~")
                || input.startsWith("#") || input.contains("\n#")
                || input.startsWith("- ") || input.contains("\n- ")
                || input.startsWith("* ") || input.contains("\n* ");
    }

    public CharSequence render(String input, boolean styled) {
        if (!requiresRendering(input, styled)) return input;
        var out = new SpannableStringBuilder();
        String fence = "";
        int end;
        for (int from = 0; from <= input.length(); from = end + 1) {
            end = input.indexOf('\n', from);
            if (end < 0) end = input.length();
            String line = input.substring(from, end);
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
        if (!inlineMarkup(line)) {
            out.append(line);
            return;
        }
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
                span(out, begin, links.create(url, styled));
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
                    span(out, begin, links.create(uri, styled));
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

    private void mono(SpannableStringBuilder out, int start) {
        span(out, start, new TypefaceSpan("monospace"));
        span(out, start, new RelativeSizeSpan(.94f));
        span(out, start, new BackgroundColorSpan(surface));
    }

    private static void span(SpannableStringBuilder out, int start, Object style) {
        if (start < out.length()) out.setSpan(style, start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
}
