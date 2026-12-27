package com.ai.codex.nativechat.session;

import static org.junit.Assert.*;
import org.junit.Test;

public class TurnProgressTest {
    private long now;
    private final TurnProgress progress = new TurnProgress(() -> now);

    @Test public void lateProbeCannotOverrideNewActivity() {
        progress.activity("开始");
        now = 20_000L;
        assertTrue(progress.probeDue());
        long ticket = progress.startProbe();
        assertEquals(Long.MAX_VALUE, progress.nextDeadline(false));
        ++now;
        progress.activity("回复");
        assertFalse(progress.finishProbe(ticket));
        assertEquals("回复", progress.label());
        assertEquals(now + 20_000L, progress.nextDeadline(false));
        now += 20_000L;
        assertTrue(progress.finishProbe(progress.startProbe()));
        assertEquals(now + 30_000L, progress.nextDeadline(false));
    }

    @Test public void notificationsAndActiveToolsHaveIndependentDeadlines() {
        progress.activity("开始");
        progress.tool("a", "终端", false);
        progress.tool("b", "文件", false);
        assertTrue(progress.label().contains("等 2 项"));
        progress.tool("a", "", true);
        assertTrue(progress.label().contains("文件"));
        progress.applied(true);
        assertEquals(3_200L, progress.nextDeadline(true));
        now += 3_200L;
        assertTrue(progress.label().contains("3 秒无更新"));
        progress.waiting("待确认");
        assertEquals(20_000L, progress.nextDeadline(true));
        assertEquals("待确认", progress.label());
        progress.reset();
        assertFalse(progress.usingTool());
        assertFalse(progress.waiting());
        assertEquals(Long.MAX_VALUE, progress.nextDeadline(false));
    }
}
