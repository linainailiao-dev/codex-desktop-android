package com.ai.codex.picker;

import static org.junit.Assert.*;
import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.Test;

public class PickerOrderTest {
    @Test public void preservesFoldersLocaleTiesAndAllSortDirections() {
        var rows = new ArrayList<PickerTree.Entry>();
        for (String name : List.of(".hidden", "Å.md", "a.md", "É.txt", "E\u0301.txt", "目录", "a", "1", "Z.TXT", "你好"))
            for (int i = 0; i < 30; i++) rows.add(new PickerTree.Entry(new File("/tmp/" + name + i),
                    i % 4 == 0, i % 3, (i * 17) % 5));
        var names = Collator.getInstance();
        for (var key : PickerOrder.Key.values()) for (boolean reverse : List.of(true, false)) {
            var actual = new ArrayList<>(rows);
            var expected = new ArrayList<>(rows);
            new PickerOrder(key, reverse).sort(actual);
            expected.sort((a, b) -> {
                if (a.folder() != b.folder()) return a.folder() ? -1 : 1;
                String an = a.file().getName(), bn = b.file().getName();
                int order = switch (key) {
                    case SIZE -> a.folder() ? 0 : Long.compare(a.bytes(), b.bytes());
                    case DATE -> Long.compare(a.modified(), b.modified());
                    case TYPE -> a.folder() ? 0 : suffix(an).compareTo(suffix(bn));
                    case NAME -> 0;
                };
                if (order == 0) order = names.compare(an, bn);
                if (order == 0) order = an.compareTo(bn);
                return reverse ? -Integer.signum(order) : Integer.signum(order);
            });
            assertEquals(expected, actual);
        }
    }

    private static String suffix(String name) {
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
