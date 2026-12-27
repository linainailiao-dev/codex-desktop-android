package com.ai.codex.nativechat.skydive;

import static org.junit.Assert.*;
import org.junit.Test;

public class FrameCadenceTest {
    @Test public void lastSkippedUpdateCanBeRetrievedOnceInTheSameWindowOnly() {
        var cadence = new FrameCadence();
        assertEquals(0, cadence.delay(1, 0));
        assertTrue(cadence.delay(1, 12) > 0);
        assertTrue(cadence.takePending(1));
        assertFalse(cadence.takePending(1));
        assertTrue(cadence.delay(1, 20) > 0);
        assertFalse(cadence.takePending(2));
        assertFalse(cadence.takePending(1));
        assertEquals(0, cadence.delay(2, 23));
        assertTrue(cadence.delay(2, 24) > 0);
        assertFalse(cadence.takePending(-1));
        assertThrows(IllegalArgumentException.class, () -> cadence.delay(-1, 26));
    }

    @Test public void newerFrameSupersedesPendingWakeAndTransitionNeverWaitsBehindPreviousPage() {
        var cadence = new FrameCadence();
        cadence.delay(8, 100);
        assertTrue(cadence.delay(8, 110) > 0);
        assertEquals(0, cadence.delay(8, 166));
        assertFalse(cadence.takePending(8));
        assertEquals(0, cadence.delay(9, 167));
        assertTrue(cadence.delay(9, 168) > 0);
        assertEquals(0, cadence.delay(10, 169));
        assertFalse(cadence.takePending(9));
    }

    @Test public void interactionBoostIsBoundedAndExpiresEvenWithConstantFrames() {
        var cadence = new FrameCadence();
        cadence.interaction(1000);
        assertEquals(0, cadence.delay(7, 1000));
        assertTrue(cadence.delay(7, 1016) > 0);
        assertEquals(0, cadence.delay(7, 1033));
        assertEquals(0, cadence.delay(7, 1899));
        assertTrue(cadence.delay(7, 1932) > 0);
        assertEquals(0, cadence.delay(7, 1965));
        cadence.interaction(1966);
        assertEquals(0, cadence.delay(7, 1998));
    }

    @Test public void activeAndIdlePacingAcrossPanelRefreshRates() {
        for (int hz : new int[] {60, 90, 120}) {
            var cadence = new FrameCadence();
            int busy = 0, idle = 0;
            for (int i = 0; i < hz * 3; i++) {
                long now = Math.round(1000.0 * i / hz);
                if (i == 0 || i == hz / 2) cadence.interaction(now);
                if (cadence.delay(88, now) != 0) continue;
                if (i < hz) busy++;
                if (i >= 2 * hz) idle++;
            }
            assertEquals(30, busy);
            assertEquals(15, idle);
        }
    }

    @Test public void accelerationEndsBeforeTheRegularOneSecondReport() {
        int elapsed = 0;
        for (int i = 0; i < 4; i++) elapsed += FrameCadence.receiptDelay(i);
        assertEquals(840, elapsed);
        assertEquals(-1, FrameCadence.receiptDelay(4));
        assertEquals(-1, FrameCadence.receiptDelay(200));
    }
}
