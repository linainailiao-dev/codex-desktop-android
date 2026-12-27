package com.ai.codex.picker;

import java.io.File;
import java.util.ArrayList;
import java.util.Random;
import java.util.function.LongSupplier;

/** Materialize a different unsorted list before each measurement. No real project path is read. */
public final class DirectoryProbe {
    public static LongSupplier prepare(int count) {
        var entries = new ArrayList<PickerTree.Entry>(count);
        var random = new Random(720);
        String[] words = {"图像", "App", "源文件", "Class", "test", "TEST", "ä", "ärea", "txt", "子目录"};
        for (int i = 0; i < count; i++) {
            String name = words[random.nextInt(words.length)] + random.nextInt(count) + "-" + i + ".java";
            entries.add(new PickerTree.Entry(new File("/synthetic/directory/" + name), i % 9 == 0, i * 20L, i));
        }
        return () -> {
            PickerOrder.DEFAULT.sort(entries);
            long hash = 0;
            for (var row : entries) hash = 31 * hash + row.modified();
            return hash;
        };
    }
}
