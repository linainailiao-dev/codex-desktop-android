package com.ai.codex.nativechat.files;

import java.io.InterruptedIOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Locate only unambiguous literal replacements. All state belongs to one document load. */
final class FragmentSearch {
    private static final int ABSENT = -1, AMBIGUOUS = -2;
    private static final int BUCKETS = 2048;
    private static final int MAX_WINDOW = 16;

    private static final class Word {
        final String literal;
        int index = ABSENT;
        Word next;
        Word(String literal) { this.literal = literal; }
    }

    private final Map<String, Word> words = new HashMap<>();

    FragmentSearch(String text, List<ChatFiles.Spot> targets) throws InterruptedIOException {
        int width = MAX_WINDOW;
        for (var spot : targets) {
            if (!spot.fragment() || spot.anchor().isEmpty()) continue;
            String literal = spot.anchor();
            words.computeIfAbsent(literal, Word::new);
            width = Math.min(width, literal.length());
        }
        if (words.size() < 8 || width < 3 || text.length() < 8192) direct(text);
        else scan(text, width);
    }

    int uniqueIndex(String literal) {
        Word word = words.get(literal);
        return word == null ? ABSENT : word.index;
    }

    private void direct(String text) throws InterruptedIOException {
        for (var word : words.values()) {
            SourcePositions.checkCancelled();
            int index = text.indexOf(word.literal);
            word.index = index < 0 || text.indexOf(word.literal, index + 1) < 0 ? index : AMBIGUOUS;
        }
    }

    private static int bucket(String value, int end) {
        return (value.charAt(end - 1) * 31 + value.charAt(end)) & (BUCKETS - 1);
    }

    // A multi-pattern Horspool search over a common prefix length. Hash collisions only
    // reduce the skip distance. Every candidate is checked against the entire literal.
    private void scan(String text, int width) throws InterruptedIOException {
        int[] shift = new int[BUCKETS];
        Word[] candidates = new Word[BUCKETS];
        Arrays.fill(shift, width - 1);
        for (var word : words.values()) {
            for (int j = 1; j < width; j++) {
                int b = bucket(word.literal, j);
                shift[b] = Math.min(shift[b], width - 1 - j);
            }
            int key = bucket(word.literal, width - 1);
            word.next = candidates[key];
            candidates[key] = word;
        }
        int budget = Math.max(4096, text.length() / 2);
        int remaining = words.size(), iterations = 0;
        for (int end = width - 1; end < text.length(); ) {
            if ((iterations++ & 4095) == 0) SourcePositions.checkCancelled();
            int key = bucket(text, end);
            if (shift[key] > 0) {
                end += shift[key];
                continue;
            }
            int start = end - width + 1;
            for (Word w = candidates[key]; w != null; w = w.next) {
                // Degenerate prefixes or an adversarial bucket must not multiply the scan cost.
                if (--budget < 0) { direct(text); return; }
                if (w.index == AMBIGUOUS || !text.startsWith(w.literal, start)) continue;
                if (w.index == ABSENT) w.index = start;
                else {
                    w.index = AMBIGUOUS;
                    if (--remaining == 0) return;
                }
            }
            end++; // Preserve overlapping occurrences.
        }
    }
}
