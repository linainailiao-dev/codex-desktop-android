package com.ai.codex.nativechat.files;

import android.content.Context;
import com.ai.codex.CodexChatFileProvider;
import com.ai.codex.InputStreams;
import io.github.rosemoe.sora.lang.styling.Styles;
import io.github.rosemoe.sora.text.Content;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** A bounded read of the same file grant as the attachment card. No paths in error messages. */
public record ViewerSource(Content content, Styles styles, List<ChatFiles.Spot> spots, String encoding,
                    int size, boolean moved, boolean missing) {
    private static final int LIMIT = 4 * 1024 * 1024;
    private static final Set<String> TEXT = Set.of(("java kt kts gradle xml json json5 jsonc jsonl js jsx mjs cjs ts tsx mts cts "
            + "css scss sass less html htm vue svelte astro svg md mdx markdown rst txt log csv tsv conf cfg ini properties "
            + "toml yaml yml go mod sum rs c cc cpp cxx h hpp hh m mm cs swift dart py pyi pyw rb php lua sql sh zsh bash "
            + "fish ps1 bat cmd pl r scala groovy smali aidl proto diff patch kotlin lock pro cmake make mk gitignore "
            + "gitattributes dockerignore editorconfig npmrc graphql gql zig nim ex exs tex vim asm s inc").split(" "));
    private static final Set<String> NAMES = Set.of("dockerfile", "makefile", "readme", "license", "notice", "copying",
            "gradlew", "gemfile", "jenkinsfile", "procfile", "justfile", "cmakelists.txt", "changelog");

    public static String extension(String path) {
        String name = new File(path).getName().toLowerCase(Locale.ROOT);
        return name.substring(name.lastIndexOf('.') + 1);
    }

    public static boolean supports(String path) {
        return TEXT.contains(extension(path)) || NAMES.contains(new File(path).getName().toLowerCase(Locale.ROOT));
    }

    public static ViewerSource load(Context app, String path, List<ChatFiles.Spot> targets) throws IOException {
        byte[] data;
        try {
            var uri = CodexChatFileProvider.prepare(app, path);
            try (var input = app.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException();
                data = InputStreams.readNBytes(input, LIMIT + 1);
            }
        } catch (Exception denied) {
            throw new IOException("文件已移动、已删除或不允许读取。");
        }
        if (data.length > LIMIT) throw new IOException("文件超过 4 MiB，请使用其他应用查看。");
        var buf = ByteBuffer.wrap(data);
        Charset charset = StandardCharsets.UTF_8;
        if (data.length >= 2 && (buf.getShort(0) == (short) 0xfeff || buf.getShort(0) == (short) 0xfffe))
            charset = StandardCharsets.UTF_16;
        else if (data.length >= 3 && buf.getShort(0) == (short) 0xefbb && data[2] == (byte) 0xbf)
            buf.position(3);
        String text;
        try {
            text = charset.newDecoder().decode(buf).toString();
        } catch (CharacterCodingException invalid) {
            throw new IOException("无法识别文本编码，请使用其他应用查看。");
        }
        if (text.indexOf(0) >= 0) throw new IOException("此文件不是纯文本，请使用其他应用查看。");
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        int lines = 1, width = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') { lines++; width = 0; }
            else width++;
            if (lines > 120000 || width > 120000)
                throw new IOException("文件行数或单行过长，请使用其他应用查看。");
        }
        var content = new Content(text);
        var positions = new ArrayList<ChatFiles.Spot>();
        var wanted = new HashMap<String, List<Integer>>();
        for (var spot : targets) {
            if (spot.fragment() || spot.anchor().isEmpty()) continue;
            int expected = spot.first() + spot.offset();
            if (spot.first() == 0 || expected > lines || !content.getLineString(expected - 1).strip().equals(spot.anchor()))
                wanted.put(spot.anchor(), new ArrayList<>());
        }
        if (!wanted.isEmpty()) for (int line = 0; line < lines; line++) {
            var found = wanted.get(content.getLineString(line).strip());
            if (found != null) found.add(line + 1);
        }
        boolean moved = false, missing = false;
        for (var spot : targets) {
            int first = spot.first();
            // An unnumbered replacement only identifies a position if its literal
            // replacement text occurs exactly once in the current file.
            if (spot.fragment()) {
                int index = text.indexOf(spot.anchor());
                if (index < 0 || text.indexOf(spot.anchor(), index + 1) >= 0) continue;
                first = 1;
                for (int n = 0; n < index; n++) if (text.charAt(n) == '\n') first++;
            }
            var choices = spot.fragment() ? null : wanted.get(spot.anchor());
            if (choices != null) {
                int best = -1, distance = Integer.MAX_VALUE;
                boolean tie = false;
                for (int hit : choices) {
                    int candidate = hit - spot.offset();
                    if (candidate < 1) continue;
                    int diff = first == 0 ? 0 : Math.abs(candidate - first);
                    if (diff < distance) { distance = diff; best = candidate; tie = false; }
                    else if (diff == distance) tie = true;
                }
                if (best < 1 || tie || first == 0 && choices.size() != 1) { missing = true; continue; }
                moved |= first > 0 && first != best;
                first = best;
            }
            if (first < 1 || first > lines) { missing = true; continue; }
            int last = Math.min(lines, first + spot.last() - spot.first());
            var actual = new ChatFiles.Spot(first, Math.max(first, last), "", 0);
            if (!positions.contains(actual)) positions.add(actual);
        }
        Styles styles = ViewerSyntax.highlight(content, extension(path));
        return new ViewerSource(content, styles, List.copyOf(positions), charset.name(), data.length, moved, missing);
    }
}
