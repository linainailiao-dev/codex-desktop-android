package com.ai.codex.nativechat.files;

import static com.ai.codex.nativechat.transport.Protocol.str;

import java.io.File;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** Parse completed messages on the engine thread. Never probe the filesystem while rendering a link. */
public record ChatFiles(String body, List<String> paths, Map<String, List<Spot>> locations) {
    // One-based file positions. A zero start means a patch with no numeric hunk header.
    public record Spot(int first, int last, String anchor, int offset, boolean fragment) {
        public Spot(int first, int last, String anchor, int offset) {
            this(first, last, anchor, offset, false);
        }
        public String label() {
            if (first < 1) return "改动位置";
            return first == last ? "第 " + first + " 行" : "第 " + first + "–" + last + " 行";
        }
    }
    public static final ChatFiles NONE = new ChatFiles("", List.of(), Map.of());
    private static final Pattern LINES = Pattern.compile(
            "(?:#L(\\d{1,8})(?:C\\d+)?(?:-L?(\\d{1,8})(?:C\\d+)?)?|:(\\d{1,8})(?::\\d+)?)$");
    private static final Pattern HUNK = Pattern.compile("^@@ -\\d+(?:,\\d+)? \\+(\\d{1,8})(?:,\\d+)? @@.*");
    private static final Pattern INLINE = Pattern.compile("\u0060([^\u0060\\r\\n]{1,4096})\u0060");
    private static final int MAX_SPOTS = 128;

    private static final class Targets {
        private final Map<String, LinkedHashSet<Spot>> files = new LinkedHashMap<>();
        int size() { return files.size(); }
        void add(String path, Spot spot) {
            if (size() >= LIMIT && !files.containsKey(path)) return;
            var list = files.computeIfAbsent(path, p -> new LinkedHashSet<>());
            if (spot != null && list.size() < MAX_SPOTS) list.add(spot);
        }
        ChatFiles build(String body) {
            if (files.isEmpty()) return NONE;
            var locations = new LinkedHashMap<String, List<Spot>>();
            files.forEach((path, spots) -> {
                if (!spots.isEmpty()) locations.put(path, List.copyOf(spots));
            });
            return new ChatFiles(body, List.copyOf(files.keySet()), Map.copyOf(locations));
        }
    }

    // Newer positions take precedence, but a second write without line metadata
    // must not discard a confirmed change range for the same file.
    public static ChatFiles merged(ChatFiles newer, ChatFiles older) {
        if (newer.paths().isEmpty()) return older;
        if (newer == older || older.paths().isEmpty()) return newer;
        var out = new Targets();
        for (var group : List.of(newer, older)) for (String path : group.paths()) {
            out.add(path, null);
            if (group == older && newer.locations().containsKey(path)) continue;
            for (var spot : group.locations().getOrDefault(path, List.of())) out.add(path, spot);
        }
        return out.build("");
    }

    private static Spot position(String token) {
        var m = LINES.matcher(token);
        if (!m.find()) return null;
        int first = Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(3));
        int last = m.group(2) == null ? first : Integer.parseInt(m.group(2));
        return first > 0 ? new Spot(first, Math.max(first, last), "", 0) : null;
    }

    private static String reference(String target, String label, String cwd, Targets output) {
        if (target.startsWith("<") && target.endsWith(">")) target = target.substring(1, target.length() - 1);
        Spot spot = position(target);
        if (spot != null) target = LINES.matcher(target).replaceFirst("");
        else spot = position(label);
        String path = resolve(target, cwd);
        if (path != null) output.add(path, spot);
        return path;
    }

    public static ChatFiles changes(JSONArray changes, String cwd, ChatFiles previous) {
        var result = new Targets();
        for (int i = 0; i < changes.length() && result.size() < LIMIT; i++) {
            JSONObject change = changes.optJSONObject(i);
            if (change == null) continue;
            JSONObject kind = change.optJSONObject("kind");
            String type = str(kind, "type");
            if ("delete".equals(type)) continue;
            String path = str(kind, "move_path");
            if (path.isEmpty()) path = str(kind, "movePath");
            if (path.isEmpty()) path = str(change, "path");
            if (path.isBlank() || path.contains("://") || path.startsWith("//")) continue;
            if (!path.startsWith("/")) {
                if (cwd.isBlank()) continue;
                if (path.startsWith("./")) path = path.substring(2);
                path = new File(cwd, path).getPath();
            }
            if (!allowed(path)) continue;
            result.add(path, null);
            if ("add".equals(type)) result.add(path, new Spot(1, 1, "", 0));
            else {
                var spots = hunks(str(change, "diff"));
                if (spots.isEmpty()) spots = previous.locations().getOrDefault(path, List.of());
                for (var spot : spots) result.add(path, spot);
            }
        }
        return result.build("");
    }

    // Count the new side of a unified diff. Context consumes one line, deletions
    // consume none. Unnumbered apply_patch hunks are located by added source text.
    static List<Spot> hunks(String diff) {
        var out = new ArrayList<Spot>();
        int line = 0, first = -1, added = 0, offset = 0;
        String anchor = "";
        boolean inHunk = false;
        int cursor = 0;
        while (out.size() < MAX_SPOTS) {
            boolean end = cursor >= diff.length();
            int stop = diff.indexOf('\n', cursor);
            if (stop < 0) stop = diff.length();
            String part = end ? "" : diff.substring(cursor, stop > cursor && diff.charAt(stop - 1) == '\r' ? stop - 1 : stop);
            cursor = stop + 1;
            boolean header = part.startsWith("@@");
            if (part.startsWith("\\ No newline")) continue;
            if (!inHunk && (part.startsWith("+++ ") || part.startsWith("--- "))) continue;
            if (first >= 0 && (header || !part.startsWith("+") && !part.startsWith("-"))) {
                if (added == 0 && part.startsWith(" ")) anchor = part.substring(1).strip();
                int last = first + Math.max(0, added - 1);
                if (first > 0 || !anchor.isEmpty()) out.add(new Spot(first, last,
                        anchor.length() <= 240 ? anchor : "", offset));
                first = -1;
                added = offset = 0;
                anchor = "";
            }
            if (end) break;
            if (header) {
                var match = HUNK.matcher(part);
                line = match.matches() ? Math.max(1, Integer.parseInt(match.group(1))) : 0;
                inHunk = true;
            } else if (part.startsWith("+") || part.startsWith("-")) {
                if (first < 0) first = line;
                if (part.startsWith("+")) {
                    if (added < 12 && anchor.length() < 80) {
                        String candidate = part.substring(1).strip();
                        if (candidate.length() > anchor.length() && candidate.length() <= 240) {
                            anchor = candidate;
                            offset = added;
                        }
                    }
                    added++;
                    if (line > 0) line++;
                }
            } else if (line > 0 && part.startsWith(" ")) line++;
        }
        return out;
    }
    private static final int LIMIT = 64;
    private static final Pattern LOCAL = Pattern.compile("^/data/(?:data|user/\\d+)/[^/]+/files/projects/");
    private static final Pattern SUFFIX = Pattern.compile("\\.[a-zA-Z0-9_-]{1,24}$");

    public static ChatFiles parse(String text, String cwd) {
        if (!text.contains("](") && !text.contains("\u0060") && !text.contains("/storage/emulated/0/") && !text.contains("/sdcard/")
                && !text.contains("/files/projects/") && !text.contains("#L") && !text.contains(":")) return NONE;
        var paths = new Targets();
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
                boolean standalone = single.startsWith("/") && SUFFIX.matcher(single).find()
                        || !single.contains(" ") && position(single) != null;
                if (standalone && reference(single, "", cwd, paths) != null) continue;
                var inline = INLINE.matcher(line);
                while (inline.find() && paths.size() < LIMIT) {
                    String token = inline.group(1);
                    if (position(token) != null && !token.contains("://") && !token.contains(" "))
                        reference(token, "", cwd, paths);
                }
                if (line.contains("](")) {
                    String replacement = links(line, cwd, paths);
                    if (replacement == null) continue;
                    line = replacement;
                }
            }
            body.append(line).append('\n');
        }
        return paths.build(body.toString().strip());
    }

    private static String unbullet(String line) {
        return line.startsWith("- ") || line.startsWith("* ") ? line.substring(2).stripLeading() : line;
    }

    // A link on its own line is replaced by the card. Inline links retain their label in the sentence.
    private static String links(String line, String cwd, Targets paths) {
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
            String path = reference(link.target(), link.label(), cwd, paths);
            if (path != null) {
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
    public record Link(String label, String target, int after) { }
    public static Link linkAt(String line, int open) {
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

    public static boolean allowed(String path) {
        if (path.length() > 4096 || path.endsWith("/") || path.contains("//") || path.contains("/./")
                || path.contains("/../") || path.endsWith("/..") || path.endsWith("/.") || path.contains("\\")
                || path.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT))
            return false;
        return path.startsWith("/storage/emulated/0/") || path.startsWith("/sdcard/") || LOCAL.matcher(path).find();
    }
}
