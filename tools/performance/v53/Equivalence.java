package com.ai.codex.nativechat.files;

import android.net.Uri;
import android.text.Spanned;
import android.text.style.ClickableSpan;
import android.view.View;
import com.ai.codex.nativechat.markdown.MarkdownRenderer;
import com.ai.codex.nativechat.transport.EventLines;
import io.github.rosemoe.sora.text.Content;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Random;

/** Deterministic differential checks outside every timed sample. */
public final class Equivalence {
    private static final class Link extends ClickableSpan {
        private final String target;
        Link(Uri uri, boolean agent) { target = agent + " " + uri; }
        @Override public void onClick(View view) { }
    }

    private final MessageDigest digest;
    private final Random rng = new Random(69021);

    private Equivalence() throws Exception { digest = MessageDigest.getInstance("SHA-256"); }

    private void add(int n) {
        for (int i = 0; i < 32; i += 8) digest.update((byte) (n >>> i));
    }

    private void add(String s) {
        add(s.length());
        for (int i = 0; i < s.length(); i++) {
            digest.update((byte) (s.charAt(i) >>> 8));
            digest.update((byte) s.charAt(i));
        }
    }

    private void finish(String label, int count) {
        var hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        System.out.println("checked," + label + "," + count + "," + hex);
    }

    private void markdown() {
        var renderer = new MarkdownRenderer(0xff123456, Link::new);
        String[] parts = {"", "\n", "    ", "普通文字🙂", "# 标题", "## 二级", "###### 标题\n",
                "- 文字", "* 项目", "**粗体**", "\u0060inline\u0060", "\u0060\u0060\u0060java", "~~~",
                " [**访问**](<https://example.org/example>)", "<HTTP://example.org/a>", "https://example.org/a(b)；",
                "![图](https://example.org/1)", "\\[跳过](https://example.org/2)", " \u3000", "[文件](./a.java)",
                "[假链接](javascript:abc)", "[命令](file:///tmp/a.txt)", "[\u0060链接\u0060](https://example.org/3)",
                "[说明](https://example.org/1 \"title\")", "\n \t~~~\n", "[]", "https://[bad", "末行", "\n\n"};
        for (int i = 0; i < 500; i++) {
            StringBuilder input = new StringBuilder();
            for (int j = 0, length = rng.nextInt(17); j < length; j++) input.append(parts[rng.nextInt(parts.length)]);
            for (boolean styled : new boolean[] {false, true}) {
                var rendered = renderer.render(input.toString(), styled);
                add(rendered.toString());
                if (rendered instanceof Spanned s) {
                    for (Object span : s.getSpans(0, s.length(), Object.class)) {
                        add(span.getClass().getName());
                        add(s.getSpanStart(span)); add(s.getSpanEnd(span)); add(s.getSpanFlags(span));
                        if (span instanceof Link link) add(link.target);
                    }
                }
                add(-1);
            }
        }
        finish("markdown", 1000);
    }

    private void syntax() {
        String[] languages = {"java", "kt", "gradle", "py", "sql", "lua", "js", "ts", "cpp", "go", "rs", "sh",
                "xml", "html", "vue", "json", "yaml", "properties", "md", "diff", "css", "patch", "toml"};
        String[] parts = {"# 标题", "\t * text", "- edit", "+++ code", "@@ -1,2", "　", "", "   ", "/*", "*/",
                "//", "-", "/", "    if (true) return \u0060x\u0060;", "val n = 10;", "class Sample(", " <!-- ",
                "-->", "</tag>", "<x class=\"demo\">", " SELECT a FROM t WHERE a == 3; --", "def a():",
                "\"foo\": true, ", "'''", "\"\"\"", "🙂 // 注释", "None False True", "“引号”", "~~",
                "~~~kotlin", "\u0060\u0060\u0060", "\t\t \t", "#!", "x\\\"y", "    ", "$HOME", "int x;", "@Test", "end"};
        int count = 0;
        for (String lang : languages) for (int trial = 0; trial < 8; trial++) {
            StringBuilder text = new StringBuilder();
            for (int j = 0; j < 120; j++) {
                for (int k = 0, n = rng.nextInt(5); k < n; k++) text.append(parts[rng.nextInt(parts.length)]);
                if (j < 119 || trial % 2 == 0) text.append('\n');
            }
            String input = text.toString();
            var content = new Content(input);
            var reader = ViewerSyntax.highlight(content, lang).getSpans().read();
            for (int line = 0; line < content.getLineCount(); line++) {
                reader.moveToLine(line);
                add(reader.getSpanCount());
                for (int i = 0; i < reader.getSpanCount(); i++) {
                    var span = reader.getSpanAt(i);
                    add(span.getColumn()); add((int) span.getStyle()); add((int) (span.getStyle() >>> 32));
                }
            }
            ViewerSyntax.ranges("prefix" + input + "suffix", 6, input.length() + 6, lang,
                    (a, b, color) -> { add(a); add(b); add(color); });
            add(-1);
            count++;
        }
        finish("syntax", count);
    }

    private void files() throws Exception {
        for (int i = 0; i < 320; i++) {
            var text = new StringBuilder();
            int lines = i % 9 == 0 ? 1300 : 180;
            for (int line = 0; line < lines; line++) {
                if (line % 17 == 0) text.append("　重复🙂 ");
                else text.append("  word-").append(rng.nextInt(150)).append(' ');
                text.append('\n');
            }
            var targets = new ArrayList<ChatFiles.Spot>();
            for (int j = 0; j < 48; j++) {
                int n = rng.nextInt(lines + 10);
                boolean literal = rng.nextBoolean();
                String anchor = switch (rng.nextInt(6)) {
                    case 0 -> "重复🙂";
                    case 1 -> "不存在";
                    case 2 -> literal ? " \n  word-" : "";
                    default -> "word-" + rng.nextInt(150);
                };
                if (literal) targets.add(new ChatFiles.Spot(0, 0, anchor, 0, true));
                else targets.add(new ChatFiles.Spot(n, n + rng.nextInt(14), anchor, rng.nextInt(10)));
            }
            var output = Variant.locations(text.toString(), targets);
            add(output.missing() ? 1 : 0); add(output.moved() ? 1 : 0); add(output.positions().size());
            for (var spot : output.positions()) { add(spot.first()); add(spot.last()); }
        }
        finish("file-locations", 320);
    }

    private void events() throws Exception {
        for (int n = 1; n <= 100; n++) {
            int block = n;
            String text = "data: 你好🙂\r\n\n\r\nline\n" + "x".repeat(16370 + n) + "\r\nend";
            var input = new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)) {
                @Override public synchronized int read(byte[] b, int off, int len) {
                    return super.read(b, off, Math.min(len, block));
                }
            };
            var lines = new EventLines(input, 16400);
            try {
                for (String line; (line = lines.next()) != null;) add(line);
                add("end of stream");
            } catch (EventLines.TooLong limit) { add("length limit"); }
        }
        finish("events", 100);
    }

    public static void main(String[] args) throws Exception {
        var self = new Equivalence();
        self.markdown();
        self.syntax();
        self.files();
        self.events();
    }
}
