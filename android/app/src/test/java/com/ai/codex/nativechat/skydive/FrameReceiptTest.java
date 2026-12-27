package com.ai.codex.nativechat.skydive;

import static org.junit.Assert.*;
import org.junit.Test;

public class FrameReceiptTest {
    @Test public void switchingTwiceBeforeFirstReceiptRejectsBothPreviousPages() {
        var gate = new FrameReceipt();
        assertTrue(gate.track(2, 10));
        assertTrue(gate.track(3, 11));
        assertTrue(gate.track(4, 12));
        assertFalse(gate.matches(4, 2, 4, 14, 80));
        assertFalse(gate.matches(4, 3, 4, 14, 80));
        assertFalse(gate.matches(4, 4, 3, 14, 80));
        assertFalse(gate.matches(4, 4, 4, 12, 80));
        assertFalse(gate.matches(4, 4, 4, 13, 0));
        gate.confirm(3);
        assertEquals(-1, gate.ready());
        assertTrue(gate.matches(4, 4, 4, 13, 80));
        assertEquals(-1, gate.ready());
        gate.confirm(4);
        assertEquals(4, gate.ready());
    }

    @Test public void aPeriodicCheckDoesNotExtendTheBaselineAndPauseClearsTheReceipt() {
        var gate = new FrameReceipt();
        gate.track(4, 12);
        assertFalse(gate.track(4, 14));
        assertTrue(gate.matches(4, 4, 4, 14, 80));
        gate.confirm(4);
        gate.track(-1, 15);
        assertEquals(-1, gate.ready());
        assertFalse(gate.matches(-1, -1, -1, 16, 80));
        gate.confirm(4);
        assertEquals(-1, gate.ready());
        gate.track(5, 17);
        assertFalse(gate.matches(5, 4, 4, 19, 90));
    }
}
