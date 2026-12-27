package com.ai.codex.nativechat;

import com.ai.codex.nativechat.files.ViewerSource;
import com.ai.codex.nativechat.files.ViewerSyntax;
import com.ai.codex.nativechat.timeline.Timeline;

import static io.github.rosemoe.sora.widget.schemes.EditorColorScheme.*;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Formatting only. Preserve every character, including the wrapper added by the CLI. */
final class ShellSyntax implements ViewerSyntax.Ink {
    private static final Pattern WRAPPER = Pattern.compile(
            "^\\$\\s+(?:\\S*/)?(?:ba|da|z|a)?sh\\s+-[a-z]*c\\s+(['\"])");
    private static final Pattern SOURCE = Pattern.compile(
            "(?i)\\.([a-z0-9]{1,12})(?=$|[\\s'\";|&)])");
    private static final Pattern DOC = Pattern.compile("<<-?\\s*['\"]?([A-Za-z_][A-Za-z_0-9]{0,40})['\"]?");
    private static final Set<String> WORDS = Set.of(("if then elif else fi while do done for in until case esac "
            + "return exit function select break continue export local readonly declare unset set source eval exec").split(" "));
    private static final int MAX_SPANS = 2200;
    private final boolean dark;
    private final int error;
    private final SpannableStringBuilder styled;
    private int spans;

    private ShellSyntax(String text, boolean dark, int error) {
        styled = new SpannableStringBuilder(text);
        this.dark = dark;
        this.error = error;
    }

    static CharSequence highlight(Timeline.Row row, boolean dark, int error) {
        String text = row.text();
        var syntax = new ShellSyntax(text, dark, error);
        int end = row.commandEnd();
        if (end <= 0 && text.startsWith("$ ")) {
            end = text.indexOf('\n');
            if (end < 0) end = text.length();
        }
        if (end > 0) syntax.command(text, end);
        int from = end < text.length() && text.charAt(end) == '\n' ? end + 1 : end;
        if (from < text.length() && !Thread.currentThread().isInterrupted())
            syntax.output(text, from, text.substring(0, end));
        return syntax.styled;
    }

    @Override public void paint(int from, int to, int colorId) {
        if (from >= to || spans >= MAX_SPANS) return;
        int color = colorId == -1 ? error : ViewerSyntax.color(colorId, dark);
        if (color == 0) return;
        styled.setSpan(new ForegroundColorSpan(color), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        spans++;
    }

    private void command(String text, int end) {
        var wrapper = WRAPPER.matcher(text).region(0, end);
        paint(0, 1, ANNOTATION);
        int i = 1;
        if (wrapper.find()) {
            i = wrapper.end();
            int flag = text.indexOf('-', text.indexOf("sh", 1) + 2);
            if (flag < 1 || flag >= i) flag = i - 1;
            paint(1, flag, FUNCTION_NAME);
            paint(flag, i, ATTRIBUTE_NAME);
            if (text.charAt(end - 1) == text.charAt(i - 1) && end > i) {
                paint(end - 1, end, ATTRIBUTE_NAME);
                end--;
            }
        }
        boolean head = true;
        int line = i;
        for (; i < end && spans < MAX_SPANS && !Thread.currentThread().isInterrupted();) {
            int start = i;
            char ch = text.charAt(i++);
            if (ch == '\n') {
                String intro = text.substring(line, start);
                var doc = DOC.matcher(intro);
                if (doc.find() && !intro.contains("<<<")) {
                    String delimiter = doc.group(1);
                    int close = text.indexOf("\n" + delimiter, start + 1);
                    if (close >= i && close + 1 + delimiter.length() <= end) {
                        String ext = intro.contains("python") ? "py" : intro.contains("node ") ? "js"
                                : intro.contains("apply_patch") ? "diff" : extension(intro);
                        ViewerSyntax.ranges(text, i, close, ext, this);
                        i = close + 1 + delimiter.length();
                        paint(close + 1, i, ANNOTATION);
                    }
                }
                head = true;
                line = i;
            } else if (Character.isWhitespace(ch)) continue;
            else if (ch == '#' && (start == line || Character.isWhitespace(text.charAt(start - 1)))) {
                int eol = text.indexOf('\n', start);
                i = eol == -1 ? end : Math.min(end, eol);
                paint(start, i, COMMENT);
            } else if (ch == '\'' || ch == '"' || ch == '\u0060') {
                int literal = start;
                while (i < end) {
                    char c = text.charAt(i++);
                    if (c == ch) break;
                    if (c == '\\' && i < end && ch != '\'') i++;
                    else if (c == '$' && ch == '"') {
                        paint(literal, i - 1, LITERAL);
                        literal = i = variable(text, i, end);
                    }
                }
                paint(literal, i, LITERAL);
                head = false;
            } else if (ch == '$') {
                i = variable(text, i, end);
                head = i < end && text.charAt(i) == '(';
            } else if (";&|<>()=".indexOf(ch) >= 0) {
                paint(start, i, OPERATOR);
                head = ";&|(".indexOf(ch) >= 0;
            } else if (ch == '\\' && i < end) {
                paint(start, ++i, OPERATOR);
            } else {
                while (i < end && !Character.isWhitespace(text.charAt(i))
                        && ";&|<>()=$'\"\u0060\\".indexOf(text.charAt(i)) < 0) i++;
                String word = text.substring(start, i);
                boolean assignment = i < end && text.charAt(i) == '=';
                int color = assignment ? ANNOTATION : WORDS.contains(word) ? KEYWORD
                        : head ? FUNCTION_NAME : ch == '-' ? ATTRIBUTE_NAME
                        : Character.isDigit(ch) ? IDENTIFIER_VAR
                        : word.contains("/") || word.contains(".") ? IDENTIFIER_NAME : TEXT_NORMAL;
                paint(start, i, color);
                head = word.equals("then") || word.equals("do") || word.equals("if") || word.equals("else");
            }
        }
    }

    private int variable(String text, int i, int end) {
        int start = i - 1;
        if (i < end && text.charAt(i) == '{') {
            i++;
            while (i < end && text.charAt(i) != '}' && text.charAt(i) != '\n') i++;
            if (i < end && text.charAt(i) == '}') i++;
        } else if (i < end && "?#@*!$-".indexOf(text.charAt(i)) >= 0) i++;
        else while (i < end && (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_')) i++;
        paint(start, i, ANNOTATION);
        return i;
    }

    private static String extension(String cmd) {
        var file = SOURCE.matcher(cmd);
        while (file.find()) {
            if (ViewerSource.supports(file.group())) return file.group(1).toLowerCase(Locale.ROOT);
        }
        return "";
    }

    private void output(String text, int from, String command) {
        String sample = text.substring(from, Math.min(from + 640, text.length())).stripLeading();
        String ext;
        if (sample.startsWith("diff --git ") || sample.startsWith("@@ ") || sample.startsWith("--- ") && sample.contains("\n+++ ")) ext = "diff";
        else if (sample.startsWith("package ") || sample.startsWith("import java.") || sample.startsWith("public class ")) ext = "java";
        else if (sample.startsWith("#!") && sample.contains("python") || sample.startsWith("def ")) ext = "py";
        else if (sample.startsWith("<?xml") || sample.startsWith("<!DOCTYPE") || sample.startsWith("<html")) ext = "xml";
        else if (sample.startsWith("{") || sample.startsWith("[{")) ext = "json";
        else if (command.contains("cat ") || command.contains("head ") || command.contains("tail ")
                || command.contains("sed ") || command.contains("nl ")) ext = extension(command);
        else ext = "";
        if (!ext.isEmpty() && !"txt".equals(ext) && !"log".equals(ext)) {
            ViewerSyntax.ranges(text, from, text.length(), ext, this);
            return;
        }
        for (int i = from; i < text.length() && !Thread.currentThread().isInterrupted();) {
            int stop = text.indexOf('\n', i);
            if (stop < 0) stop = text.length();
            String line = text.substring(i, Math.min(stop, i + 240)).stripLeading().toLowerCase(Locale.ROOT);
            if (line.startsWith("error") || line.startsWith("fatal") || line.startsWith("exception")
                    || line.contains(": error:") || line.contains("build failed") || line.startsWith("traceback"))
                paint(i, stop, -1);
            else if (line.startsWith("warning") || line.contains(": warning:")) paint(i, stop, IDENTIFIER_VAR);
            else if (line.startsWith("build successful") || line.startsWith("success") || line.startsWith("✓")) paint(i, stop, LITERAL);
            else if (line.startsWith("> task ") || line.startsWith("→ ")) paint(i, stop, FUNCTION_NAME);
            i = stop + 1;
        }
    }
}
