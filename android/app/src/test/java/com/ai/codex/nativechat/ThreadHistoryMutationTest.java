package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.transport.Protocol.object;
import static org.junit.Assert.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.junit.Test;

public class ThreadHistoryMutationTest {
    private static final class Memory implements ThreadHistory.Preferences {
        List<String> pins = List.of("d");
        @Override public List<String> pinnedThreads() { return pins; }
        @Override public boolean savePinnedThreads(List<String> next) { pins = next; return true; }
    }

    @Test public void deletionsAndRenamesBetweenRendersKeepPinOrderAndOldSnapshots() {
        var memory = new Memory();
        ThreadHistory history = new ThreadHistory((method, params, reply) -> fail(), memory, msg -> fail(msg));
        for (String id : List.of("a", "b", "c", "d", "e"))
            history.put(new ChatSession.ThreadInfo(id, id, "/test", 1, ""));
        var old = history.rows();
        assertEquals(List.of("d", "a", "b", "c", "e"), ids(old));
        history.remove("a");
        history.remove("d");
        assertNull(history.get("a"));
        history.rename("c", "changed");
        assertEquals(List.of("b", "c", "e"), ids(history.rows()));
        assertEquals("changed", history.rows().get(1).title());
        assertEquals("c", old.get(3).title());
        assertEquals(List.of(), memory.pins);
        history.pinMany(List.of("c", "e"), true);
        history.remove("b");
        history.rename("e", "pinned");
        history.put(new ChatSession.ThreadInfo("a", "again", "/test", 3, ""));
        assertEquals(List.of("c", "e", "a"), ids(history.rows()));
        assertTrue(history.rows().get(1).pinned());
        assertEquals(List.of("d", "a", "b", "c", "e"), ids(old));
    }

    @Test public void aStaleHistoryReplyCannotRevertMutations() {
        var pending = new AtomicReference<ChatSession.Reply>();
        var memory = new Memory();
        memory.pins = List.of();
        var history = new ThreadHistory((m,p,r) -> pending.set(r), memory, msg -> fail(msg));
        for (String id : List.of("a","b","c")) history.put(new ChatSession.ThreadInfo(id, id, "/", 0, ""));
        history.fetch(false);
        history.remove("a");
        history.rename("b", "latest");
        history.pin("c", true);
        var data = new JSONArray();
        for (String id : List.of("a","b","c")) data.put(object("id", id, "name", "old"));
        pending.get().handle(object("data", data), null);
        assertEquals(List.of("c","b"), ids(history.rows()));
        assertEquals("latest", history.rows().get(1).title());
    }

    private static List<String> ids(List<ChatSession.ThreadInfo> rows) {
        return rows.stream().map(ChatSession.ThreadInfo::id).toList();
    }
}
