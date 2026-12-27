package com.ai.codex.nativechat;

import static com.ai.codex.nativechat.transport.Protocol.object;
import static org.junit.Assert.*;

import com.ai.codex.nativechat.collections.VersionedList;
import com.ai.codex.nativechat.timeline.MessageProjection;
import com.ai.codex.nativechat.timeline.Timeline;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.json.JSONArray;
import org.junit.Test;

public class TimelineIncrementalTest {
    @Test public void snapshotsStayFrozenAcrossPageBoundariesAndSkippedPublications() {
        var random = new Random(52);
        VersionedList<Integer> list = VersionedList.empty();
        var expected = new ArrayList<Integer>();
        var retained = new ArrayList<List<Integer>>();
        var copies = new ArrayList<List<Integer>>();
        for (int i = 0; i < 1100; ++i) {
            list = list.appending(i);
            expected.add(i);
            int index = random.nextInt(i + 1);
            var next = list.replacing(index, -i - 1);
            assertEquals(index == i, VersionedList.samePrefix(list, next));
            list = next;
            expected.set(index, -i - 1);
            if (i % 31 == 0) {
                retained.add(list);
                copies.add(List.copyOf(expected));
                var copy = VersionedList.copyOf(expected);
                assertEquals(list, copy);
                assertEquals(list.hashCode(), copy.hashCode());
                assertEquals(expected, copy);
            }
        }
        assertEquals(copies, retained);
        assertThrows(UnsupportedOperationException.class, () -> retained.get(1).set(1, 42));
        assertThrows(IndexOutOfBoundsException.class, () -> retained.get(0).get(-1));
    }

    @Test public void visibleTailCanSkipFramesWhilePrependAndEarlierEditsInvalidateIt() {
        var t = new Timeline();
        t.notice("old", "前文");
        t.delta("a/answer", Timeline.Kind.ASSISTANT, "第");
        var first = t.snapshot();
        var projection = new MessageProjection();
        var visible = projection.project(first, Set.of());
        t.delta("a/answer", Timeline.Kind.ASSISTANT, "二");
        t.snapshot();
        t.delta("a/answer", Timeline.Kind.ASSISTANT, "帧");
        var current = t.snapshot();
        assertEquals(MessageProjection.Change.LAST_VISIBLE, projection.updateTail(first, current));
        assertEquals("第", first.get(1).text());
        assertEquals("第二帧", visible.get(1).text());
        assertSame(first.get(0), current.get(0));
        t.notice("old", "已更正");
        t.delta("a/answer", Timeline.Kind.ASSISTANT, "！");
        assertEquals(MessageProjection.Change.REBUILD, projection.updateTail(current, t.snapshot()));
        t.prepend(new JSONArray().put(object("id", "earlier", "items", new JSONArray().put(
                object("type", "agentMessage", "id", "m", "text", "更早的回答")))));
        assertEquals(List.of("更早的回答", "已更正", "第二帧！"), t.snapshot().stream().map(Timeline.Row::text).toList());
        t.finish(object("status", "completed", "id", "a"));
        assertFalse(t.snapshot().get(2).streaming());
        assertTrue(first.get(1).streaming());
        t.clear();
        t.delta("a/answer", Timeline.Kind.ASSISTANT, "新会话");
        assertFalse(VersionedList.samePrefix(current, t.snapshot()));
        assertEquals(1, t.snapshot().size());
    }

    @Test public void collapsedCommandHoldsNewestOutputAndExpansionPreservesFailureSummary() {
        var t = new Timeline();
        t.item("t", object("type", "commandExecution", "id", "1", "command", "false", "exitCode", 1), true);
        t.item("t", object("type", "commandExecution", "id", "2", "command", "ls"), false);
        var first = t.snapshot();
        var projection = new MessageProjection();
        var collapsed = projection.project(first, Set.of());
        assertEquals(1, collapsed.size());
        String key = collapsed.get(0).key();
        var old = projection.group(key);
        t.delta("t/2", Timeline.Kind.TOOL, "file1\n");
        var second = t.snapshot();
        assertEquals(MessageProjection.Change.COLLAPSED_OUTPUT, projection.updateTail(first, second));
        assertSame(old.card, projection.group(key).card);
        assertFalse(old.commands.get(1).text().contains("file1"));
        assertTrue(projection.group(key).commands.get(1).text().endsWith("file1\n"));
        var visible = projection.project(second, Set.of(key));
        assertEquals(3, visible.size());
        t.delta("t/2", Timeline.Kind.TOOL, "file2\n");
        var next = t.snapshot();
        assertEquals(MessageProjection.Change.LAST_VISIBLE, projection.updateTail(second, next));
        assertEquals(1, projection.group(key).failures);
        assertTrue(visible.get(2).text().endsWith("file1\nfile2\n"));
        assertEquals(key, projection.parent("t/2"));
        t.item("t", object("type", "commandExecution", "id", "2", "exitCode", 1), true);
        assertEquals(MessageProjection.Change.REBUILD, projection.updateTail(next, t.snapshot()));
        projection.project(t.snapshot(), Set.of(key));
        assertEquals(2, projection.group(key).failures);
        assertFalse(projection.group(key).card.streaming());
    }

    @Test public void multiImageGroupsRespectTurnAndUserAndDoNotHideNewText() {
        var t = new Timeline();
        t.item("a", object("id","1","type","imageView","path","/tmp/a.jpg"), true);
        var one = t.snapshot();
        t.item("a", object("id","2","type","imageView","path","/tmp/a.jpg"), true);
        t.item("b", object("id","3","type","imageView","path","/tmp/c.jpg"), true);
        t.item("b", object("id","4","type","userMessage","content",new JSONArray().put(
                object("type","localImage","path","/tmp/c.jpg"))), true);
        t.item("b", object("id","5","type","agentMessage","text",""), false);
        var grouped = t.snapshot();
        assertEquals(3, grouped.size());
        assertEquals(1, one.get(0).images().size());
        assertEquals(2, grouped.get(0).images().size());
        assertTrue(grouped.get(2).title().startsWith("已发送"));
        t.delta("b/5", Timeline.Kind.ASSISTANT, "可见");
        assertEquals("可见", t.snapshot().get(3).text());
    }

    @Test public void randomInterleavingsMatchForcedFullProjection() {
        var t = new Timeline();
        var oracle = new Timeline();
        var random = new Random(4261);
        for (int i = 0; i < 850; ++i) {
            int action = random.nextInt(9);
            String id = "id" + random.nextInt(18);
            String turn = "t" + (i / 47);
            for (Timeline target : List.of(t, oracle)) {
                switch (action) {
                    case 0 -> target.notice("event/" + id, "修改 " + i);
                    case 1 -> target.item(turn, object("type", "imageView", "path", "/tmp/" + id + ".png", "id", id), true);
                    case 2 -> target.item(turn, object("type", "agentMessage", "text", "完成" + i, "id", id), true);
                    case 3 -> target.item(turn, object("type", "agentMessage", "text", "", "id", id), false);
                    case 4 -> target.item(turn, object("type", "commandExecution", "command", "ls", "id", id), false);
                    case 5 -> target.delta(turn + "/" + id, Timeline.Kind.TOOL, "++");
                    default -> target.delta(turn + "/" + id, Timeline.Kind.ASSISTANT, "段" + i);
                }
                if (i % 47 == 46) target.finish(object("status", "completed", "id", turn));
            }
            if (random.nextInt(4) == 0) continue;
            oracle.prepend(new JSONArray());
            assertEquals("event " + i, oracle.snapshot(), t.snapshot());
        }
    }
}
