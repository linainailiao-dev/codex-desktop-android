package com.ai.codex.nativechat.timeline;

import com.ai.codex.nativechat.files.ChatFiles;
import com.ai.codex.nativechat.transport.Protocol;

import com.ai.codex.nativechat.collections.VersionedList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Presentation only. Never execute a command or include its arguments/output in the collapsed card. */
public final class CommandSummary {
    private static final Pattern SHELL = Pattern.compile("^\\$\\s+(?:(?:\\S*/)?(?:sh|bash|zsh|dash)\\s+-[a-z]*c\\s+['\"]?)?");
    private static final Pattern WRITE = Pattern.compile("(?:^|\\s)(?:cat|tee|printf|echo)\\s+[^;]*?>{1,2}\\s*['\"]?([^\\s'\";<>]+)");
    private static final Pattern SOURCE = Pattern.compile("(?:^|[/\\s'\"\\\\>])([\\w.-]{1,36}\\.(?:html?|css|[cm]?jsx?|tsx?|svg|vue|py|java|kt|rs|md))(?=$|[\\s'\";<>])");
    private static final Pattern INSTALL = Pattern.compile("\\b(?:npm|pnpm|yarn|pkg|pip3?|apt(?:-get)?)\\s+(?:install|add|i)\\b");
    private static final Pattern READ = Pattern.compile("(?:^|[;&|]\\s*)(?:wc|head|tail|cat|less|grep|rg|sed|awk|find|ls)\\b");
    private static final Pattern RUN = Pattern.compile("(?:^|[;&|]\\s*)(?:node|python3?|deno|bun|sh|bash)\\b");
    private static final Pattern EXIT = Pattern.compile("退出码 (-?\\d+)");

    public final VersionedList<Timeline.Row> commands;
    public final Timeline.Row card;
    public final int failures;

    static boolean isCommand(Timeline.Row row) {
        return row.kind() == Timeline.Kind.TOOL && row.title().startsWith("命令");
    }

    static boolean sameTurn(Timeline.Row first, Timeline.Row next) {
        int slash = first.key().indexOf('/');
        return slash < 0 || first.key().regionMatches(0, next.key(), 0, slash + 1);
    }

    CommandSummary(List<Timeline.Row> rows, CommandSummary previous) {
        commands = VersionedList.copyOf(rows);
        Timeline.Row display = rows.get(rows.size() - 1);
        int count = 0;
        boolean running = false;
        for (Timeline.Row command : rows) {
            if (command.streaming()) {
                display = command;
                running = true;
            }
            if (failed(command)) count++;
        }
        failures = count;
        String title = action(display);
        if (rows.size() > 1) title += " · " + rows.size() + " 条命令";
        if (running) title += " · 执行中";
        if (count > 0) title += rows.size() == 1 ? " · 失败" : " · " + count + " 条失败";
        ChatFiles edits = ChatFiles.NONE;
        for (Timeline.Row entry : rows) edits = ChatFiles.merged(entry.files(), edits);
        Timeline.Row result = new Timeline.Row(cardKey(rows.get(0)), Timeline.Kind.TOOL, title, "", running,
                List.of(), edits);
        // A command can emit many stdout updates while the summary stays identical.
        card = previous != null && result.equals(previous.card) ? previous.card : result;
    }

    private CommandSummary(CommandSummary previous, Timeline.Row output) {
        commands = previous.commands.replacing(previous.commands.size() - 1, output);
        card = previous.card;
        failures = previous.failures;
    }

    /** Stdout cannot change the card. Retain the newest output for expand and copy. */
    CommandSummary output(Timeline.Row old, Timeline.Row next) {
        int end = old.commandEnd();
        if (commands.get(commands.size() - 1) != old || !old.streaming() || !next.streaming()
                || !old.title().equals(next.title()) || !old.files().equals(next.files())
                || end <= 0 || end != next.commandEnd() || old.textLength() <= end
                || old.content().charAt(end) != '\n'
                || !StreamingText.samePrefix(next.content(), old.content(), end + 1))
            return null;
        return new CommandSummary(this, next);
    }

    public static String cardKey(Timeline.Row first) { return "command-group/" + first.key(); }

    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)\\b(?:bearer|password|authorization|token|cookie|[A-Z_]*(?:API_KEY|SECRET|TOKEN))\\b|sk-[a-z0-9_-]{8,}|://[^/\\s]*@");

    public static String label(Timeline.Row item) {
        String status = item.streaming() ? "运行中" : item.title().contains("已拒绝") ? "已拒绝"
                : failed(item) ? "运行失败" : "已运行";
        String line = firstLine(item);
        if (line.isBlank() || SENSITIVE.matcher(line).find()) line = action(item);
        return status + " " + line;
    }

    private static String firstLine(Timeline.Row row) {
        String raw = row.content().subSequence(0, Math.min(384, row.textLength())).toString();
        int end = raw.indexOf('\n');
        String line = raw.substring(0, Math.min(384, end < 0 ? raw.length() : end));
        Matcher prefix = SHELL.matcher(line);
        if (prefix.find()) {
            String wrapper = prefix.group();
            line = line.substring(prefix.end());
            char last = wrapper.charAt(wrapper.length() - 1);
            if ((last == '\'' || last == '"') && line.endsWith(String.valueOf(last)))
                line = line.substring(0, line.length() - 1);
        }
        return line.replace('\r', ' ').replace('\t', ' ').strip();
    }

    public static String exit(Timeline.Row row) {
        Matcher m = EXIT.matcher(row.title());
        return m.find() ? m.group() : "";
    }

    public static boolean failed(Timeline.Row row) {
        if (row.title().contains("失败") || row.title().contains("已拒绝")) return true;
        Matcher code = EXIT.matcher(row.title());
        return code.find() && !"0".equals(code.group(1));
    }

    static String action(Timeline.Row row) {
        // Never include a heredoc body or stdout in the activity list.
        String cmd = firstLine(row);
        Matcher write = WRITE.matcher(cmd);
        if (write.find()) return fileAction("写入", write.group(1));
        if (cmd.contains("sed -i") || cmd.startsWith("apply_patch ")) return fileAction("修改", cmd);
        if (INSTALL.matcher(cmd).find()) return "安装依赖";
        if (cmd.contains("command -v ") || cmd.contains("--version") || cmd.startsWith("pwd")) return "检查运行环境";
        if (cmd.startsWith("git ")) return "运行 Git";
        if (cmd.startsWith("npm run ") || cmd.contains("gradle ") || cmd.contains("gradlew ")) return "运行项目任务";
        if (RUN.matcher(cmd).find()) return "运行脚本";
        if (READ.matcher(cmd).find()) return fileAction("查看", cmd);
        if (cmd.startsWith("mkdir ")) return "创建文件夹";
        return "执行终端命令";
    }

    private static String fileAction(String verb, String source) {
        Matcher file = SOURCE.matcher(source);
        return verb + (file.find() ? " " + Protocol.limit(file.group(1), 20) : "文件");
    }
}
