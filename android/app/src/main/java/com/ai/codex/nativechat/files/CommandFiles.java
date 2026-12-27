package com.ai.codex.nativechat.files;

import com.ai.codex.CodexChatFileProvider;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Recover explicit write destinations from the command field only. Never interpret stdout as an edit. */
public final class CommandFiles {
    private static final Pattern WRAPPER = Pattern.compile(
            "^(?:\\S*/)?(?:ba|da|z|a)?sh\\s+-[a-z]*c\\s+(['\"])(.*)\\1$", Pattern.DOTALL);
    private static final Pattern VARIABLE = Pattern.compile("\\$([a-zA-Z_]\\w*)|\\$\\{([a-zA-Z_]\\w*)\\}");
    private static final Pattern ASSIGN = Pattern.compile("([a-zA-Z_]\\w*)=(.*)");
    private static final Pattern SED_LINE = Pattern.compile("^(\\d{1,7})(?:,(\\d{1,7}))?\\s*[sacidy]");
    private static final Pattern PY_PATH = Pattern.compile(
            "^\\s*(?:([a-zA-Z_]\\w*)\\s*=\\s*)?(?:pathlib\\.)?Path\\(\\s*(['\"])([^'\"]{1,1024})\\2\\s*\\)(.*)");
    private static final Pattern PY_OPEN = Pattern.compile(
            "^\\s*(?:with\\s+|\\w+\\s*=\\s*)?open\\(\\s*(['\"])([^'\"]{1,1024})\\1\\s*,\\s*(?:mode\\s*=\\s*)?['\"]([wax])");
    private static final Pattern PY_WRITE = Pattern.compile("^\\s*(\\w+)\\.write_(?:text|bytes)\\(");
    private static final Pattern NODE_WRITE = Pattern.compile(
            "^\\s*(?:await\\s+)?(?:fs\\.)?(?:promises\\.)?(writeFile|appendFile)(?:Sync)?\\(\\s*(['\"])([^'\"]{1,1024})\\2\\s*,");
    private static final Pattern REPLACEMENT = Pattern.compile(
            "\\.replace\\(\\s*(['\\\"])[^'\\\"]{1,240}\\1\\s*,\\s*(['\\\"])([^'\\\"]{3,240})\\2\\s*\\)");
    private static final Pattern PATCH = Pattern.compile("^\\*\\*\\* (Add File|Update File|Move to): (.+)");
    private static final int MAX = 16;
    private final Path root;
    private Path cwd;
    private final Map<String,String> vars = new LinkedHashMap<>();
    private final Map<String,List<ChatFiles.Spot>> result = new LinkedHashMap<>();

    private CommandFiles(Path project, String start) {
        root = project;
        cwd = start.isBlank() ? project : project.resolve(start).normalize();
    }

    public static ChatFiles parse(String project, String start, String command) {
        if (project.isBlank() || command.isBlank() || command.length() > 128 * 1024) return ChatFiles.NONE;
        if (!command.contains(">") && !command.contains("tee") && !command.contains("sed")
                && !command.contains("perl") && !command.contains("python") && !command.contains("node")
                && !command.contains("cp ") && !command.contains("mv ") && !command.contains("apply_patch"))
            return ChatFiles.NONE;
        try {
            var parsed = new CommandFiles(new File(project).toPath().normalize(), start);
            if (!parsed.root.isAbsolute()) return ChatFiles.NONE;
            parsed.scan(command.strip());
            return of(parsed.result);
        } catch (RuntimeException invalid) {
            return ChatFiles.NONE;
        }
    }

    public static ChatFiles of(Map<String,List<ChatFiles.Spot>> entries) {
        if (entries.isEmpty()) return ChatFiles.NONE;
        var locations = new LinkedHashMap<String,List<ChatFiles.Spot>>();
        entries.forEach((path, spots) -> { if (!spots.isEmpty()) locations.put(path, spots); });
        return new ChatFiles("", List.copyOf(entries.keySet()), Map.copyOf(locations));
    }

    public static boolean source(String path) {
        return ChatFiles.allowed(path) && CodexChatFileProvider.visible(path) && ViewerSource.supports(path);
    }

    private void add(String name, List<ChatFiles.Spot> spots) {
        if (name == null || name.isBlank() || name.startsWith("~") || name.contains("://")
                || name.indexOf('$') >= 0 || name.indexOf('\u0060') >= 0 || name.indexOf('*') >= 0
                || name.indexOf('?') >= 0 || name.length() > 4096 || result.size() >= MAX) return;
        Path path = cwd.resolve(name).normalize();
        if (!path.startsWith(root) || path.equals(root) || !source(path.toString())) return;
        if (!spots.isEmpty() || !result.containsKey(path.toString())) result.put(path.toString(), spots);
    }

    private String expand(String word) {
        if (!word.contains("$")) return word;
        Matcher m = VARIABLE.matcher(word);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String key = m.group(1) == null ? m.group(2) : m.group(1);
            String value = "PWD".equals(key) ? cwd.toString() : vars.get(key);
            if (value == null || out.length() + value.length() > 4096) return "$";
            m.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        return m.appendTail(out).toString();
    }

    private void scan(String command) {
        var outer = WRAPPER.matcher(command);
        if (outer.matches()) {
            command = outer.group(2);
            if (outer.group(1).equals("'")) command = command.replace("'\"'\"'", "'").replace("'\\''", "'");
        }
        String[] lines = command.split("\n", -1);
        for (int i = 0; i < lines.length && result.size() < MAX; i++) {
            String line = lines[i].strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.endsWith("=$(pwd -P)") || line.endsWith("=$(pwd)"))
                line = line.substring(0, line.indexOf('=')) + "=$PWD";
            var tokens = split(line);
            int heredoc = tokens.indexOf("<<");
            String body = "";
            if (heredoc >= 0 && heredoc + 1 < tokens.size()) {
                String end = tokens.get(heredoc + 1);
                int first = ++i;
                while (i < lines.length && !lines[i].stripTrailing().equals(end)) i++;
                if (i == lines.length) break;
                body = String.join("\n", java.util.Arrays.asList(lines).subList(first, i));
                tokens.subList(heredoc, heredoc + 2).clear();
            }
            int first = 0;
            for (int j = 0; j <= tokens.size(); j++) {
                if (j == tokens.size() || tokens.get(j).equals(";")) {
                    statement(tokens.subList(first, j), body);
                    first = j + 1;
                }
            }
        }
    }

    // Quoted arguments stay intact, so an example such as echo 'cat > fake.java' stays text.
    private static List<String> split(String line) {
        var out = new ArrayList<String>();
        StringBuilder token = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && quote != '\'' && i + 1 < line.length()) {
                token.append(line.charAt(++i));
            } else if (quote != 0) {
                if (c == quote) quote = 0;
                else token.append(c);
            } else if (c == '\'' || c == '"') quote = c;
            else if (c == '#' && token.length() == 0) break;
            else if (Character.isWhitespace(c) || ";|&><".indexOf(c) >= 0) {
                if (token.length() > 0) { out.add(token.toString()); token.setLength(0); }
                if (c == '>' || c == '<') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == c) { out.add("" + c + c); i++; }
                    else out.add(String.valueOf(c));
                } else if (!Character.isWhitespace(c)) out.add(";");
            } else token.append(c);
        }
        if (quote != 0) return new ArrayList<>();
        if (token.length() > 0) out.add(token.toString());
        return out;
    }

    private void statement(List<String> raw, String body) {
        if (raw.isEmpty()) return;
        var args = new ArrayList<String>();
        for (int i = 0; i < raw.size(); i++) {
            String word = raw.get(i);
            if (word.equals(">") || word.equals(">>")) {
                if (++i < raw.size()) {
                    String source = "";
                    if (!args.isEmpty()) {
                        String writer = new File(args.get(0)).getName();
                        if ("cat".equals(writer)) source = body;
                        else if ("echo".equals(writer) && args.size() == 2) source = args.get(1);
                    }
                    add(expand(raw.get(i)), output(source, word.equals(">>")));
                }
            } else if (word.equals("<")) i++;
            else if (args.isEmpty()) {
                var assignment = ASSIGN.matcher(word);
                if (assignment.matches()) {
                    if (vars.size() < 64) vars.put(assignment.group(1), expand(assignment.group(2)));
                } else if (!word.equals("export") && !word.equals("env")) args.add(word);
            } else args.add(word);
        }
        if (args.isEmpty()) return;
        String tool = new File(args.get(0)).getName();
        String last = expand(args.get(args.size() - 1));
        switch (tool) {
            case "cd" -> {
                if (args.size() > 1 && !last.isBlank()) {
                    if (last.contains("$") || last.startsWith("~") || last.equals("-")) cwd = new File("/").toPath();
                    else cwd = cwd.resolve(last).normalize();
                }
            }
            case "tee" -> {
                boolean append = args.contains("-a") || args.contains("--append");
                for (int i = 1; i < args.size(); i++)
                    if (!args.get(i).startsWith("-")) add(expand(args.get(i)), output(body, append));
            }
            case "sed", "gsed", "perl" -> {
                boolean inplace = false;
                List<ChatFiles.Spot> spots = List.of();
                for (int i = 1; i < args.size(); i++) {
                    String arg = args.get(i);
                    if (arg.startsWith("-i") || arg.startsWith("--in-place") || arg.matches("-[Enpr]*i[Enpr]*")) inplace = true;
                    if (spots.isEmpty() && arg.length() >= 5 && arg.charAt(0) == 's') {
                        char delimiter = arg.charAt(1);
                        int a = arg.indexOf(delimiter, 2);
                        int b = a < 0 ? -1 : arg.indexOf(delimiter, a + 1);
                        if (a > 2 && b > a + 1 && arg.indexOf('\\') < 0 && arg.indexOf('&') < 0)
                            spots = fragment(arg.substring(a + 1, b));
                    }
                    var line = SED_LINE.matcher(arg);
                    if (line.find()) {
                        int a = Integer.parseInt(line.group(1));
                        int b = line.group(2) == null ? a : Integer.parseInt(line.group(2));
                        if (a > 0) spots = List.of(new ChatFiles.Spot(a, Math.max(a, b), "", 0));
                    }
                }
                if (inplace && args.size() >= 4) add(last, spots);
            }
            case "cp", "mv" -> { if (args.size() >= 3) add(last, firstLine()); }
            case "python", "python3", "node" -> {
                int at = args.indexOf(tool.equals("node") ? "-e" : "-c");
                if (at >= 0 && at + 1 < args.size()) body = args.get(at + 1);
                if (!body.isEmpty()) script(body);
            }
            case "apply_patch" -> { if (!body.isEmpty()) patch(body); }
        }
    }

    private static List<ChatFiles.Spot> fragment(String value) {
        if (value.strip().length() < 3 || value.length() > 240 || value.contains("\\") || value.contains("$"))
            return List.of();
        return List.of(new ChatFiles.Spot(0, 0, value, 0, true));
    }

    private static List<ChatFiles.Spot> firstLine() {
        return List.of(new ChatFiles.Spot(1, 1, "", 0));
    }

    private static List<ChatFiles.Spot> output(String body, boolean append) {
        if (body.isBlank()) return append ? List.of() : firstLine();
        String[] lines = body.split("\n");
        for (int i = 0; i < Math.min(12, lines.length); i++) {
            String line = lines[i].strip();
            if (line.length() >= 3 && line.length() <= 240)
                return List.of(new ChatFiles.Spot(append ? 0 : 1, append ? lines.length - 1 : 1, line, i));
        }
        return append ? List.of() : firstLine();
    }

    private void script(String body) {
        var names = new LinkedHashMap<String,String>();
        for (var line : body.split("[;\\n]")) {
            var replacement = REPLACEMENT.matcher(line);
            List<ChatFiles.Spot> spots = replacement.find() ? fragment(replacement.group(3)) : List.of();
            var path = PY_PATH.matcher(line);
            if (path.matches()) {
                if (path.group(1) != null && path.group(4).isBlank()) names.put(path.group(1), path.group(3));
                if (path.group(4).startsWith(".write_text(") || path.group(4).startsWith(".write_bytes("))
                    add(path.group(3), spots);
            }
            var write = PY_WRITE.matcher(line);
            if (write.find()) add(names.get(write.group(1)), spots);
            var open = PY_OPEN.matcher(line);
            if (open.find()) add(open.group(2), "a".equals(open.group(3)) ? List.of() : firstLine());
            var node = NODE_WRITE.matcher(line);
            if (node.find()) add(node.group(3), "appendFile".equals(node.group(1)) ? List.of() : firstLine());
        }
    }

    private void patch(String body) {
        String name = null;
        StringBuilder diff = new StringBuilder();
        for (String line : (body + "\n*** End Patch").split("\n")) {
            if (!line.startsWith("*** ")) { diff.append(line).append('\n'); continue; }
            var header = PATCH.matcher(line);
            if (header.matches() && header.group(1).equals("Move to")) { name = header.group(2); continue; }
            if (name != null) add(name, ChatFiles.hunks(diff.toString()));
            diff.setLength(0);
            name = header.matches() ? header.group(2) : null;
        }
    }
}
