package com.ai.codex.nativechat.timeline;

import com.ai.codex.nativechat.collections.VersionedList;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** UI-thread model for command folding. Has no Android or view dependencies. */
public final class MessageProjection {
    public enum Change { REBUILD, LAST_VISIBLE, COLLAPSED_OUTPUT }

    private Map<String, CommandSummary> groups = Map.of();
    private final Map<String, String> commandParents = new HashMap<>();
    private List<Timeline.Row> visible = List.of();

    public String parent(String key) { return commandParents.get(key); }
    public CommandSummary group(String key) { return groups.get(key); }
    public boolean isGroup(String key) { return groups.containsKey(key); }

    public Change updateTail(List<Timeline.Row> old, List<Timeline.Row> next) {
        if (visible.isEmpty() || !VersionedList.samePrefix(old, next)) return Change.REBUILD;
        var first = old.get(old.size() - 1);
        var last = next.get(next.size() - 1);
        if (first.kind() != last.kind() || !first.key().equals(last.key())) return Change.REBUILD;
        int index = visible.size() - 1;
        if (CommandSummary.isCommand(first)) {
            String parent = parent(first.key());
            String key = parent != null ? parent : visible.get(index).key();
            CommandSummary current = group(key);
            if (current == null) return Change.REBUILD;
            var updated = current.output(first, last);
            if (updated == null) return Change.REBUILD;
            groups.put(key, updated);
            if (parent == null) return Change.COLLAPSED_OUTPUT;
        } else if (CommandSummary.isCommand(last)) return Change.REBUILD;
        if (visible.get(index) != first) return Change.REBUILD;
        visible.set(index, last);
        return Change.LAST_VISIBLE;
    }

    public List<Timeline.Row> project(List<Timeline.Row> rows, Set<String> expanded) {
        commandParents.clear();
        var visible = new ArrayList<Timeline.Row>(rows.size());
        var updated = new HashMap<String, CommandSummary>();
        for (int i = 0; i < rows.size();) {
            Timeline.Row first = rows.get(i);
            if (!CommandSummary.isCommand(first)) {
                visible.add(first);
                i++;
                continue;
            }
            int start = i++;
            while (i < rows.size() && CommandSummary.isCommand(rows.get(i))
                    && CommandSummary.sameTurn(first, rows.get(i))) i++;
            var commands = rows.subList(start, i);
            String key = CommandSummary.cardKey(first);
            var group = groups.get(key);
            if (group == null || !group.commands.equals(commands)) group = new CommandSummary(commands, group);
            updated.put(key, group);
            visible.add(group.card);
            if (expanded.contains(key)) {
                for (Timeline.Row command : commands) {
                    commandParents.put(command.key(), key);
                    visible.add(command);
                }
            }
        }
        groups = updated;
        this.visible = visible;
        return visible;
    }
}
