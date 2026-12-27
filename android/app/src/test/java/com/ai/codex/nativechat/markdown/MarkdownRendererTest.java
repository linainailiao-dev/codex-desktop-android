package com.ai.codex.nativechat.markdown;

import static org.junit.Assert.*;

import java.util.List;
import org.junit.Test;

public class MarkdownRendererTest {
    @Test public void plainMultilineMessagesNeedNoSpansOrCopy() {
        String plain = "消息 1，emoji 🙂。\n正文 foo-bar 2 * 3 = 6\n\n缩进了  # 标题\n";
        var renderer = new MarkdownRenderer(0, null);
        assertSame(plain, renderer.render(plain, true));
        assertSame(plain, renderer.render(plain, false));
    }

    @Test public void allSupportedFormattingTriggersStayOnTheStyledPath() {
        for (String sample : List.of("# 标题", "v\n## 二级", "- 项目", "a\n* 项目", "**粗体**", "\u0060代码\u0060",
                "  ~~~java\nclass X {}\n~~~", "[文档](https://example.org/)", "<HTTP://EXAMPLE.ORG>")) {
            assertTrue(sample, MarkdownRenderer.requiresRendering(sample, true));
        }
        assertFalse(MarkdownRenderer.requiresRendering("**用户原文**", false));
        assertTrue(MarkdownRenderer.requiresRendering("[用户链接](https://example.org/)", false));
    }
}
