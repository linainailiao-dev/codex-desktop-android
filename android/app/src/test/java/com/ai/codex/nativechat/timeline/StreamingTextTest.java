package com.ai.codex.nativechat.timeline;

import static com.ai.codex.nativechat.transport.Protocol.object;
import static org.junit.Assert.*;

import com.ai.codex.nativechat.files.ChatFiles;
import com.ai.codex.nativechat.timeline.Timeline.Kind;
import com.ai.codex.nativechat.timeline.Timeline.Row;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import org.junit.Test;

public class StreamingTextTest {
    private static Row latest(Timeline t) { return t.snapshot().get(0); }

    @Test public void snapshotsNeverExposeFutureSuffixesEvenDuringBufferGrowth() throws Exception {
        var writer = new StreamingText("123🙂", 131072);
        var initial = writer.snapshot();
        int hash = initial.hashCode();
        var started = new CountDownLatch(1);
        var reader = new FutureTask<>(() -> {
            started.countDown();
            for (int i = 0; i < 5000; i++) {
                assertEquals("123🙂", initial.toString());
                assertEquals(hash, initial.hashCode());
            }
            return true;
        });
        new Thread(reader).start();
        started.await();
        for (int i = 0; i < 3000; i++) writer.append("更新" + i);
        assertTrue(reader.get());
        assertEquals("🙂", initial.subSequence(3, 5));
        assertThrows(IndexOutOfBoundsException.class, () -> initial.charAt(5));
        assertThrows(IndexOutOfBoundsException.class, () -> initial.subSequence(1, 6));
        assertTrue(StreamingText.samePrefix(writer.snapshot(), initial, 5));
        assertFalse(StreamingText.samePrefix(writer.snapshot(), initial, 6));
        assertEquals(initial, new StreamingText("123🙂", 131072).snapshot());
        assertNotEquals(initial, new StreamingText("123😄", 131072).snapshot());
    }

    @Test public void skippedFramesRemainAppendableAndPreviewDoesNotSplitEmoji() {
        var t = new Timeline();
        t.delta("a", Kind.ASSISTANT, "内容");
        Row previous = latest(t);
        t.delta("a", Kind.ASSISTANT, "🙂");
        latest(t);
        t.delta("a", Kind.ASSISTANT, "完成");
        Row current = latest(t);
        assertEquals("🙂完成", current.appendAfter(previous, 10));
        assertNull(current.appendAfter(previous, 3));
        assertEquals("内容…", current.preview(3));
        assertEquals("内容🙂…", current.preview(4));
        t.delta("a", Kind.ASSISTANT, "之后");
        assertEquals("", latest(t).appendAfter(current, 3));
        assertEquals("内容", previous.text());
        t.finish(object("id", "t", "status", "completed"));
        assertEquals("内容🙂完成之后", latest(t).text());
        assertFalse(latest(t).streaming());
        assertFalse(t.delta("a", Kind.ASSISTANT, "不应出现"));
    }

    @Test public void reusingKeysAndChangingKindsNeverAppendsAnUnrelatedSuffix() {
        var t = new Timeline();
        t.delta("a", Kind.ASSISTANT, "before");
        Row first = latest(t);
        t.clear();
        t.delta("a", Kind.ASSISTANT, "after!");
        Row second = latest(t);
        assertNull(second.appendAfter(first, 99));
        assertNull(second.appendAfter(first, 3));
        assertNull(new Row("a", Kind.TOOL, "", "before +", true).appendAfter(first, 99));
        assertNull(new Row("b", Kind.ASSISTANT, "", "before +", true).appendAfter(first, 99));
        assertEquals(" +", new Row("a", Kind.ASSISTANT, "", "before +", true).appendAfter(first, 99));
        assertNull(first.appendAfter(null, 99));
    }

    @Test public void fullRowConstructorFreezesMutableInputs() {
        var mutable = new StringBuilder("start");
        Row row = new Row("a", Kind.ASSISTANT, "", mutable, true, List.of(), ChatFiles.NONE, List.of(), List.of(), 0);
        mutable.append("x");
        assertEquals("start", row.text());
        assertEquals(5, row.textLength());
    }

    @Test public void limitsAndCompletedCommandFallbackPreserveTheSameText() {
        var t = new Timeline();
        t.delta("a", Kind.ASSISTANT, "a".repeat(131072));
        Row previous = latest(t);
        assertTrue(t.delta("a", Kind.ASSISTANT, "more"));
        assertFalse(t.delta("a", Kind.ASSISTANT, "ignored"));
        assertEquals("…", latest(t).appendAfter(previous, Integer.MAX_VALUE));
        assertEquals(131073, latest(t).textLength());
        t.clear();
        var item = object("id", "cmd", "type", "commandExecution", "command", "cat path");
        t.item("t", item, false);
        t.delta("t/cmd", Kind.TOOL, "说明🙂");
        Row line = latest(t);
        t.delta("t/cmd", Kind.TOOL, "第二行");
        t.item("t", item, true);
        assertEquals("$ cat path\n说明🙂第二行", latest(t).text());
        assertEquals("第二行", latest(t).appendAfter(line, Integer.MAX_VALUE));
    }

    @Test public void randomSkippedFramesAndSurrogateBoundariesMatchOriginalPreview() {
        var rng = new Random(78121);
        var t = new Timeline();
        StringBuilder all = new StringBuilder(), view = new StringBuilder();
        Row previous = null;
        for (int i = 0; i < 900; i++) {
            String s = switch (rng.nextInt(5)) {
                case 1 -> "📱🌄";
                case 2 -> "\n";
                default -> "abc中文" + i;
            };
            t.delta("a", Kind.ASSISTANT, s);
            all.append(s);
            if (rng.nextBoolean()) continue;
            Row now = latest(t);
            if (rng.nextBoolean()) continue;
            String delta = now.appendAfter(previous, 1029);
            if (delta == null) { view.setLength(0); view.append(now.preview(1029)); }
            else view.append(delta);
            assertEquals(com.ai.codex.nativechat.transport.Protocol.limit(all.toString(), 1029), view.toString());
            previous = now;
        }
        assertEquals(all.toString(), latest(t).text());
    }
}
