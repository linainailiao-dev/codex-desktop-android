package com.ai.codex.nativechat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** A thread gets exactly one position, with pinned threads first and ungrouped history last. */
final class SidebarRows {
    private SidebarRows() { }
    enum Kind { PROJECT, CHAT, HEADER, MORE_PROJECTS, MORE_CHATS, INFO }
    record Row(Kind kind, String label, ProjectCatalog.Project project, ChatSession.ThreadInfo thread,
               boolean nested) {
        Row(Kind kind, String label) { this(kind, label, null, null, false); }
    }

    // Matching chats include collapsed groups, with the same search and project resolution as the list.
    record Page(List<Row> rows, List<Row> matching, Set<String> runningProjects) { }

    static List<Row> build(ChatSession.State state, String search, Set<String> expanded) {
        return page(state, search, expanded).rows();
    }

    static Page page(ChatSession.State state, String search, Set<String> expanded) {
        return page(state, search, expanded, Set.of());
    }

    static Page page(ChatSession.State state, String search, Set<String> expanded, Set<String> collapsedMatches) {
        var matching = new ArrayList<Row>();
        var sections = state.projects();
        String query = search.strip().toLowerCase(Locale.ROOT);
        var roots = new HashMap<String, String>();
        var projects = new HashMap<String, ProjectCatalog.Project>();
        var matchingProjects = new HashSet<String>();
        for (var item : sections.items()) {
            projects.put(item.id(), item);
            for (String path : item.roots()) roots.putIfAbsent(path, item.id());
            if (!query.isEmpty() && (matches(item.name(), query)
                    || item.roots().stream().anyMatch(path -> matches(path, query)))) matchingProjects.add(item.id());
        }
        var chats = new HashMap<String, List<Row>>();
        var pinned = new ArrayList<Row>();
        var pinnedProjects = new HashSet<String>();
        var recent = new ArrayList<Row>();
        var running = new HashSet<String>();
        var activeRoots = new HashSet<String>();
        for (var thread : state.history()) {
            // Compute the project indicators once, including chats hidden by a search.
            var task = state.tasks().get(thread.id());
            if (!thread.pinned() && task != null && task.active()) {
                if (thread.projectId().isEmpty()) activeRoots.add(thread.cwd());
                else running.add(thread.projectId());
            }
            String id = thread.projectId().isEmpty() ? roots.get(thread.cwd()) : thread.projectId();
            if (!query.isEmpty() && !matchingProjects.contains(id)
                    && !matches(thread.title(), query) && !matches(thread.cwd(), query)) continue;
            var project = projects.get(id);
            Row chat = new Row(Kind.CHAT, thread.title(), project, thread, project != null && !thread.pinned());
            matching.add(chat);
            if (thread.pinned()) {
                pinned.add(chat);
                if (project != null) pinnedProjects.add(id);
            } else if (project != null) {
                chats.computeIfAbsent(id, k -> new ArrayList<>()).add(chat);
            } else recent.add(chat);
        }
        var rows = new ArrayList<Row>();
        if (!pinned.isEmpty()) {
            rows.add(new Row(Kind.HEADER, "置顶"));
            rows.addAll(pinned);
        }
        boolean hasSection = false;
        for (var item : sections.items()) {
            if (!activeRoots.isEmpty()) for (String path : item.roots()) {
                if (activeRoots.contains(path)) { running.add(item.id()); break; }
            }
            List<Row> children = chats.getOrDefault(item.id(), List.of());
            if (!query.isEmpty() && !matchingProjects.contains(item.id()) && children.isEmpty()) continue;
            if (!hasSection) rows.add(new Row(Kind.HEADER, "项目"));
            hasSection = true;
            rows.add(new Row(Kind.PROJECT, item.name(), item, null, false));
            if (query.isEmpty() ? expanded.contains(item.id()) : !collapsedMatches.contains(item.id())) {
                rows.addAll(children);
                if (children.isEmpty()) rows.add(new Row(Kind.INFO, pinnedProjects.contains(item.id())
                        ? "会话已显示在置顶区" : "已加载的记录中没有对话"));
            }
        }
        if (!sections.error().isEmpty()) rows.add(new Row(Kind.MORE_PROJECTS, sections.error()));
        else if (sections.loading()) rows.add(new Row(Kind.INFO, "正在读取项目…"));
        else if (sections.more()) rows.add(new Row(Kind.MORE_PROJECTS, "加载更多项目"));
        if (!recent.isEmpty()) {
            rows.add(new Row(Kind.HEADER, query.isEmpty() ? "历史对话" : "匹配的对话"));
            rows.addAll(recent);
        }
        if (state.loadingHistory()) rows.add(new Row(Kind.INFO, "正在读取对话…"));
        else if (state.moreHistory()) rows.add(new Row(Kind.MORE_CHATS, query.isEmpty() ? "加载更早的对话" : "搜索更早的对话"));
        else if (rows.isEmpty()) rows.add(new Row(Kind.INFO, query.isEmpty() ? "还没有历史对话" : "没有匹配的对话"));
        return new Page(List.copyOf(rows), List.copyOf(matching), Set.copyOf(running));
    }

    private static boolean matches(String value, String query) {
        return value.toLowerCase(Locale.ROOT).contains(query);
    }
}
