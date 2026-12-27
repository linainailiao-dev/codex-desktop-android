package com.ai.codex.nativechat.files;

import static io.github.rosemoe.sora.widget.schemes.EditorColorScheme.*;

import io.github.rosemoe.sora.lang.styling.MappedSpans;
import io.github.rosemoe.sora.lang.styling.Styles;
import io.github.rosemoe.sora.text.Content;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;

/** Read-only files need a single background lexing pass. Use Sora spans, never HTML. */
public final class ViewerSyntax {
    private static final String[][] KEYWORDS = keywords(
            "abstract actual and annotation any as assert async await auto begin bool boolean break byte by case catch "
            + "char class comp const constructor continue data debugger declare default defer def delete do double dyn "
            + "elif else end enum except export extends extern false final finally float fn for foreach from fun "
            + "func function get go goto if implements import in inline instanceof int interface internal is lateinit "
            + "let local long match mod module mut native new nil not null object of open operator or out override "
            + "package pass private protected pub public raise readonly record ref require return sealed self set short "
            + "signed sizeof static strictfp string struct super suspend switch synchronized this throw throws trait "
            + "transient true try type typealias typedef typeof undefined union unsigned use using val var void volatile "
            + "when where while with yield done fi then esac do until select echo alias include macro return True False None");
    private static final Set<String> SQL = Set.of(("select distinct update insert delete where alter create table "
            + "database group having by order into values join left inner right outer full as commit on not null desc asc "
            + "primary key index from drop exists constraint limit offset and or like union set case when end").split(" "));
    private static final Set<String> PLAIN = Set.of("txt", "log", "csv", "tsv", "license", "notice", "copying");
    private static final Set<String> CONFIG = Set.of("yaml","yml","toml","cfg","ini","properties","conf","json","jsonl","json5","jsonc");
    private static final Set<String> HASH = Set.of("py","pyi","pyw","sh","bash","zsh","fish","rb","pl","r","php","ps1","dockerfile","makefile","mk","cmake","ex","exs");
    private static final Set<String> TAGS = Set.of("xml","html","htm","svg","vue","svelte","astro");
    private final boolean config, hash, sql, tags, markdown, diff, python;
    private boolean tag, fence;
    private String comment;
    private final MappedSpans.Builder spans;
    private int tokens;
    private Ink ink;
    private int lineBase, start, style;

    public static void palette(io.github.rosemoe.sora.widget.schemes.EditorColorScheme palette, boolean dark) {
        for (int id : new int[]{KEYWORD, FUNCTION_NAME, IDENTIFIER_VAR, LITERAL, ATTRIBUTE_NAME,
                IDENTIFIER_NAME, COMMENT, ANNOTATION, HTML_TAG, OPERATOR})
            palette.setColor(id, color(id, dark));
    }

    public static int color(int style, boolean dark) {
        return switch (style) {
            case KEYWORD -> dark ? 0xffc2a6ff : 0xff7334a9;
            case FUNCTION_NAME -> dark ? 0xff88c9ff : 0xff155daa;
            case IDENTIFIER_VAR -> dark ? 0xffffbf80 : 0xff9c4605;
            case LITERAL -> dark ? 0xff8ddcb2 : 0xff127147;
            case ATTRIBUTE_NAME -> dark ? 0xff87c7f8 : 0xff185ea3;
            case IDENTIFIER_NAME -> dark ? 0xff72d6d1 : 0xff007076;
            case COMMENT -> dark ? 0xff98a7ba : 0xff697689;
            case ANNOTATION -> dark ? 0xffff97ad : 0xffa72b48;
            case HTML_TAG -> dark ? 0xffe69bc8 : 0xff8e2876;
            case OPERATOR -> dark ? 0xffaebbd2 : 0xff536783;
            default -> 0;
        };
    }

    public interface Ink { void paint(int from, int end, int colorId); }

    /** Send the same tokens to a selectable shell TextView, without constructing an editor. */
    public static void ranges(String text, int from, int end, String ext, Ink sink) {
        if (from >= end || PLAIN.contains(ext)) return;
        var lexer = new ViewerSyntax(ext, 0);
        lexer.ink = sink;
        while (from < end && !Thread.currentThread().isInterrupted()) {
            int stop = text.indexOf('\n', from);
            if (stop < 0 || stop > end) stop = end;
            lexer.lineBase = from;
            lexer.line(0, text, from, stop);
            lexer.span(0, stop - from, TEXT_NORMAL);
            from = stop + 1;
        }
    }

    public static Styles highlight(Content content, String ext) {
        if (PLAIN.contains(ext)) return null;
        int count = content.getLineCount();
        var lexer = new ViewerSyntax(ext, count);
        for (int i = 0; i < count; i++) {
            if (Thread.currentThread().isInterrupted() || lexer.tokens > 180000) return null;
            var line = content.getLine(i);
            lexer.line(i, line, 0, line.length());
        }
        lexer.spans.determine(count - 1);
        return new Styles(lexer.spans.build());
    }

    private ViewerSyntax(String ext, int count) {
        config = CONFIG.contains(ext);
        hash = HASH.contains(ext) || config && !ext.startsWith("json");
        sql = ext.equals("sql") || ext.equals("lua");
        python = ext.equals("py") || ext.equals("pyi") || ext.equals("pyw");
        tags = TAGS.contains(ext);
        markdown = ext.equals("md") || ext.equals("mdx") || ext.equals("markdown");
        diff = ext.equals("diff") || ext.equals("patch");
        spans = count == 0 ? null : new MappedSpans.Builder(count);
    }

    private void span(int row, int column, int style) {
        if (ink == null) {
            spans.addIfNeeded(row, column, style);
            if (style != TEXT_NORMAL) tokens++;
        } else if (style != this.style) {
            int at = lineBase + column;
            if (this.style != TEXT_NORMAL && at > start) ink.paint(start, at, this.style);
            start = at;
            this.style = style;
        }
    }

    // Index the fixed language vocabulary by initial and length. No substrings for identifiers.
    private static int bucket(char initial, int length) { return (initial * 31 + length) & 255; }

    private static String[][] keywords(String list) {
        var result = new String[256][];
        for (String word : list.split(" ")) {
            int key = bucket(word.charAt(0), word.length());
            String[] group = result[key];
            if (group == null) result[key] = new String[] {word};
            else {
                result[key] = Arrays.copyOf(group, group.length + 1);
                result[key][group.length] = word;
            }
        }
        return result;
    }

    private boolean keyword(CharSequence s, int from, int end) {
        int size = end - from;
        String[] group = KEYWORDS[bucket(s.charAt(from), size)];
        if (group != null) {
            for (var candidate : group) {
                if (size == candidate.length() && matches(s, from, end, candidate)) return true;
            }
        }
        return sql && SQL.contains(s.subSequence(from, end).toString().toLowerCase(Locale.ROOT));
    }

    private static boolean matches(CharSequence text, int offset, int limit, String value) {
        if (offset + value.length() > limit) return false;
        for (int i = 0; i < value.length(); i++) {
            if (text.charAt(offset + i) != value.charAt(i)) return false;
        }
        return true;
    }

    private static int find(CharSequence text, String value, int from, int limit) {
        int last = limit - value.length();
        for (int i = from; i <= last; i++) {
            if (text.charAt(i) == value.charAt(0) && matches(text, i, limit, value)) return i;
        }
        return -1;
    }

    // The document is worker-owned until this pass completes. Read Sora's lines directly.
    private void line(int row, CharSequence s, int base, int limit) {
        if (diff) {
            span(row, 0, matches(s, base, limit, "+") ? LITERAL : matches(s, base, limit, "-") ? ANNOTATION
                    : matches(s, base, limit, "@@") ? KEYWORD : TEXT_NORMAL);
            return;
        }
        if (markdown) {
            int start = skipSpace(s, base, limit);
            if (matches(s, start, limit, "\u0060\u0060\u0060") || matches(s, start, limit, "~~~")) {
                fence = !fence;
                span(row, 0, ANNOTATION);
                comment = null;
                return;
            }
            if (!fence) {
                span(row, 0, matches(s, start, limit, "#") ? KEYWORD : matches(s, start, limit, ">") ? COMMENT
                        : matches(s, start, limit, "- ") || matches(s, start, limit, "* ") ? FUNCTION_NAME : TEXT_NORMAL);
                return;
            }
        }
        if (base == limit) span(row, 0, TEXT_NORMAL);
        for (int i = base; i < limit;) {
            int from = i;
            char ch = s.charAt(i);
            int style = TEXT_NORMAL;
            if (comment != null) {
                style = comment.startsWith("*") || comment.startsWith("-") ? COMMENT : LITERAL;
                int close = find(s, comment, i, limit);
                if (close == -1) i = limit;
                else { i = close + comment.length(); comment = null; }
            } else if (ch == ' ' || ch == '\t') {
                i = skipSpace(s, i + 1, limit);
            } else if ((ch == '#' && hash) || (sql && ch == '-' && matches(s, i, limit, "--"))
                    || (ch == '/' && !hash && !tag && matches(s, i, limit, "//"))) {
                style = COMMENT;
                i = limit;
            } else if ((ch == '/' && matches(s, i, limit, "/*")) || (tags && ch == '<' && matches(s, i, limit, "<!--"))
                    || (python && (ch == '"' || ch == '\'') && i + 2 < limit
                    && s.charAt(i + 1) == ch && s.charAt(i + 2) == ch)) {
                boolean triple = ch == '"' || ch == '\'';
                style = triple ? LITERAL : COMMENT;
                String end = ch == '<' ? "-->" : triple ? String.valueOf(ch).repeat(3) : "*/";
                int close = find(s, end, i + (ch == '<' ? 4 : end.length()), limit);
                if (close < 0) { comment = end; i = limit; }
                else i = close + end.length();
            } else if (ch == '"' || ch == '\'' || ch == '\u0060') {
                i++;
                while (i < limit) {
                    char c = s.charAt(i++);
                    if (c == '\\' && i < limit) i++;
                    else if (c == ch) break;
                }
                int after = skipSpace(s, i, limit);
                style = after < limit && s.charAt(after) == ':' ? ATTRIBUTE_NAME : LITERAL;
            } else if (tags && ch == '<' && i + 1 < limit &&
                    (Character.isLetter(s.charAt(i+1)) || "/!?".indexOf(s.charAt(i+1)) >= 0)) {
                tag = true;
                style = HTML_TAG;
                i++;
                if ("/!?".indexOf(s.charAt(i)) >= 0) i++;
                while (i < limit && nameChar(s.charAt(i))) i++;
            } else if (tag && ch == '>') {
                tag = false;
                style = HTML_TAG;
                i++;
            } else if (Character.isDigit(ch)) {
                style = IDENTIFIER_VAR;
                i++;
                while (i < limit && (Character.isLetterOrDigit(s.charAt(i)) || "._".indexOf(s.charAt(i)) >= 0)) i++;
            } else if (ch == '@' || ch == '$' || Character.isJavaIdentifierStart(ch)) {
                i++;
                while (i < limit && (tag ? nameChar(s.charAt(i)) : Character.isJavaIdentifierPart(s.charAt(i)))) i++;
                int next = skipSpace(s, i, limit);
                char after = next < limit ? s.charAt(next) : 0;
                if (tag || config && (after == ':' || after == '=')) style = ATTRIBUTE_NAME;
                else if (ch == '@' || ch == '$') style = ANNOTATION;
                else if (keyword(s, from, i)) style = KEYWORD;
                else if (after == '(') style = FUNCTION_NAME;
                else if (Character.isUpperCase(ch)) style = IDENTIFIER_NAME;
            } else {
                if ("+-*/%=&|^!?:<>".indexOf(ch) >= 0) style = OPERATOR;
                i++;
            }
            span(row, from - base, style);
        }
    }

    private static boolean nameChar(char c) { return Character.isJavaIdentifierPart(c) || ".:-".indexOf(c) >= 0; }

    private static int skipSpace(CharSequence s, int i, int limit) {
        while (i < limit && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }
}
