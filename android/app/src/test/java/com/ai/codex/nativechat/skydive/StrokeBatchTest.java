package com.ai.codex.nativechat.skydive;

import static com.ai.codex.nativechat.transport.Protocol.object;
import static org.junit.Assert.*;
import com.ai.codex.nativechat.skydive.StrokeBatch.Step;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import org.json.JSONObject;
import org.junit.Test;

public class StrokeBatchTest {
    private Step step(String kind, long time, JSONObject cmd) {
        return new Step("at" + time, kind, cmd, 0, time, time);
    }

    private Step point(String kind, long time) {
        return step(kind, time, object("x", 100 + time, "y", 80));
    }

    @Test public void completeDragsAndOrdinaryCommandsNeverWaitForMorePackets() {
        for (String field : List.of("to", "end", "path", "points")) {
            var batch = new StrokeBatch();
            batch.append(step("drag", 7, object(field, object("x", 3, "y", 4))));
            assertEquals(0, batch.remaining(7));
        }
        for (String kind : List.of("tap", "move", "text", "release", "pinch", "stop")) {
            var batch = new StrokeBatch();
            batch.append(point(kind, 5));
            assertEquals(0, batch.remaining(5));
        }
    }

    @Test public void timerBoundsTheFirstPartialAndStillCollectsFollowingMoves() {
        var batch = new StrokeBatch();
        batch.append(point("drag", 0));
        assertEquals(12, batch.remaining(0));
        for (int i = 1; i < 32; i++) {
            batch.append(point("move", i));
            assertTrue(i + batch.remaining(i) <= 32);
        }
        assertEquals(0, batch.remaining(32));
        batch.published();
        batch.append(point("move", 45));
        assertEquals(12, batch.remaining(45));
        batch.append(point("release", 46));
        assertEquals(0, batch.remaining(46));
        batch.append(point("drag", 80));
        batch.reset();
        batch.append(point("move", 82));
        assertEquals(0, batch.remaining(82));
    }

    @Test public void endPointBelongsToStrokeAndNeverSwallowsAnotherPathOrRelease() {
        var last = step("drag", 2, object("end", object("x", 55, "y", 80)));
        var group = List.of(point("drag", 0), point("move", 1), last, point("move", 3), point("release", 4));
        assertEquals(3, StrokeBatch.end(group, 0));
        assertFalse(StrokeBatch.keepDown(group, 3));
        assertFalse(StrokeBatch.keepDown(group.subList(0, 3), 3));
        assertTrue(StrokeBatch.keepDown(group.subList(0, 2), 2));
        for (String field : List.of("start", "from", "path", "points")) {
            var next = step("drag", 2, object(field, object()));
            assertEquals(1, StrokeBatch.end(List.of(point("drag", 0), next), 0));
        }
        assertEquals(1, StrokeBatch.end(List.of(point("drag", 0), point("release", 1)), 0));
    }

    @Test public void onlyAnUnclaimedContinuationOfTheSameSessionAndWindowCanMerge() {
        var tail = new StrokeBatch.Waiting(List.of(point("drag", 0)), 11, 17);
        var more = List.of(point("move", 1), point("move", 2));
        assertFalse(tail.append(more, 12, 17));
        assertFalse(tail.append(more, 11, 18));
        assertFalse(tail.append(List.of(point("click", 3)), 11, 17));
        assertFalse(tail.append(List.of(point("release", 3)), 11, 17));
        assertTrue(tail.append(more, 11, 17));
        var work = tail.take();
        assertEquals(3, work.size());
        assertEquals("at2", work.get(2).id());
        assertFalse(tail.append(more, 11, 17));
        assertThrows(IllegalStateException.class, tail::take);
    }

    @Test public void crowdedInputRemainsBoundedAndPreservesOrder() {
        var first = new ArrayList<>(List.of(point("drag", 0)));
        var tail = new StrokeBatch.Waiting(first, 2, 3);
        first.clear();
        for (int i = 1; i < StrokeBatch.MAX_STEPS; i++)
            assertTrue(tail.append(List.of(point("move", i)), 2, 3));
        assertFalse(tail.append(Collections.singletonList(point("move", 900)), 2, 3));
        var items = tail.take();
        assertEquals(384, StrokeBatch.end(items, 0));
        for (int i = 0; i < items.size(); i++) assertEquals(i, items.get(i).queued());
    }

    @Test public void aClaimRacingAnArrivalNeverLosesOrDuplicatesTheArrival() throws Exception {
        for (int i = 0; i < 25; i++) {
            var tail = new StrokeBatch.Waiting(List.of(point("drag", 0)), 1, 2);
            var signal = new CountDownLatch(1);
            var claim = new FutureTask<>(() -> { signal.await(); return tail.take(); });
            new Thread(claim).start();
            signal.countDown();
            boolean merged = tail.append(List.of(point("move", 1)), 1, 2);
            assertEquals(merged ? 2 : 1, claim.get().size());
        }
    }
}
