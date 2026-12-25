package com.ai.codex.nativechat;

import java.io.File;
import java.net.URLDecoder;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Parse completed messages on the engine thread. Never probe the filesystem while rendering a link. */
record ChatFiles(String body, List<String> paths) {
    static final ChatFiles NONE = new ChatFiles("", List.of());
    private static final int LIMIT = 64;
    private static final Pattern LOCAL = Pattern.compile("^/data/(?:data|user/\\d+)/[^/]+/files/projects/");
    private static final Pattern SUFFIX = Pattern.compile("\\.[a-zA-Z0-9_-]{1,24}$");

    static ChatFiles parse(String text, String cwd) {
        if (!text.contains("](") && !text.contains("/storage/emulated/0/") && !text.contains("/sdcard/")
                && !text.contains("/files/projects/")) return NONE;
        var paths = new LinkedHashSet<String>();
        var body = new StringBuilder();
        String fence = "";
        for (String line : text.split("\n", -1)) {
            String trimmed = line.strip();
            if (!fence.isEmpty()) {
                if (trimmed.startsWith(fence)) fence = "";
            } else if (trimmed.startsWith("\u0060\u0060\u0060") || trimmed.startsWith("~~~")) {
                fence = trimmed.substring(0, 3);
            } else if (paths.size() < LIMIT) {
                String single = unbullet(trimmed);
                if (single.length() > 2 && single.startsWith("\u0060") && single.endsWith("\u0060"))
                    single = single.substring(1, single.length() - 1);
                if (single.startsWith("/") && SUFFIX.matcher(single).find() && allowed(single)) {
                    paths.add(single);
                    continue;
                }
                if (line.contains("](")) {
                    String replacement = links(line, cwd, paths);
                    if (replacement == null) continue;
                    line = replacement;
                }
            }
            body.append(line).append('\n');
        }
        return paths.isEmpty() ? NONE : new ChatFiles(body.toString().strip(), List.copyOf(paths));
    }

    private static String unbullet(String line) {
        return line.startsWith("- ") || line.startsWith("* ") ? line.substring(2).stripLeading() : line;
    }

    // A link on its own line is replaced by the card. Inline links retain their label in the sentence.
    private static String links(String line, String cwd, LinkedHashSet<String> paths) {
        StringBuilder out = new StringBuilder();
        int last = 0;
        boolean code = false;
        for (int i = 0; i < line.length() && paths.size() < LIMIT; i++) {
            char c = line.charAt(i);
            if (c == '\\') { i++; continue; }
            if (c == '\u0060') { code = !code; continue; }
            if (code || c != '[' || (i > 0 && line.charAt(i - 1) == '!')) continue;
            Link link = linkAt(line, i);
            if (link == null) continue;
            int close = link.after() - 1;
            String path = resolve(link.target(), cwd);
            if (path != null) {
                paths.add(path);
                String whole = unbullet(line.strip());
                if (whole.equals(line.substring(i, close + 1)) || whole.equals("**" + line.substring(i, close + 1) + "**"))
                    return null;
                out.append(line, last, i);
                out.append(link.label().isEmpty() ? new File(path).getName() : link.label());
                last = close + 1;
            }
            i = close;
        }
        return last == 0 ? line : out.append(line, last, line.length()).toString();
    }

    // Share the same boundaries between file cards and web spans, including balanced URL parentheses.
    record Link(String label, String target, int after) { }
    static Link linkAt(String line, int open) {
        int start = open + 1, end = start;
        while (end < line.length() && end - start <= 256 && line.charAt(end) != ']'
                && line.charAt(end) != '[') end++;
        if (!line.startsWith("](", end)) return null;
        int depth = 1;
        for (int close = end + 2; close < line.length() && close - end <= 4098; close++) {
            char c = line.charAt(close);
            if (c == '\\') close++;
            else if (c == '(') depth++;
            else if (c == ')' && --depth == 0)
                return new Link(line.substring(start, end), line.substring(end + 2, close).strip(), close + 1);
        }
        return null;
    }

    private static String resolve(String path, String cwd) {
        if (path.startsWith("<") && path.endsWith(">")) path = path.substring(1, path.length() - 1);
        if (path.startsWith("file:/") || path.startsWith("sandbox:/")) {
            path = path.substring(path.indexOf(':') + 1);
            if (path.startsWith("///")) path = path.substring(2);
        }
        if (path.isEmpty() || path.startsWith("//") || path.contains(":") || path.contains("?") || path.contains("#"))
            return null;
        if (path.indexOf('%') >= 0) {
            try { path = URLDecoder.decode(path.replace("+", "%2B"), "UTF-8"); }
            catch (IllegalArgumentException | java.io.UnsupportedEncodingException invalid) { return null; }
        }
        path = path.replace("\\(", "(").replace("\\)", ")").replace("\\ ", " ");
        if (!path.startsWith("/")) {
            if (cwd.isBlank() || !SUFFIX.matcher(path).find()) return null;
            if (path.startsWith("./")) path = path.substring(2);
            path = new File(cwd, path).getPath();
        }
        return allowed(path) ? path : null;
    }

    private static boolean allowed(String path) {
        if (path.length() > 4096 || path.endsWith("/") || path.contains("//") || path.contains("/./")
                || path.contains("/../") || path.endsWith("/..") || path.endsWith("/.") || path.contains("\\")
                || path.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT))
            return false;
        return path.startsWith("/storage/emulated/0/") || path.startsWith("/sdcard/") || LOCAL.matcher(path).find();
    }
}
