package com.ai.codex.nativechat.collections;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;

/**
 * Immutable ordered snapshots shared between a writer and readers on other threads.
 * Completed items live in copy-on-write pages. The changing tail is kept separately:
 * replacing it allocates only one small header and cannot retain previous versions.
 */
public final class VersionedList<E> extends AbstractList<E> implements RandomAccess {
    private static final int SHIFT = 6;
    private static final int PAGE = 1 << SHIFT;
    private static final int MASK = PAGE - 1;
    private static final Object[][] EMPTY = new Object[0][];
    private final Object[][] pages;
    private final E last;
    private final int count;

    private VersionedList(Object[][] pages, E last, int count) {
        this.pages = pages;
        this.last = last;
        this.count = count;
    }

    public static <E> VersionedList<E> empty() { return new VersionedList<>(EMPTY, null, 0); }

    public static <E> VersionedList<E> copyOf(List<? extends E> rows) {
        int n = rows.size();
        if (n == 0) return empty();
        Object[][] pages = new Object[(n - 1 + MASK) >>> SHIFT][];
        int i = 0;
        for (int p = 0; p < pages.length; p++) {
            Object[] page = pages[p] = new Object[Math.min(PAGE, n - 1 - i)];
            for (int j = 0; j < page.length; j++) page[j] = Objects.requireNonNull(rows.get(i++));
        }
        return new VersionedList<>(pages, Objects.requireNonNull(rows.get(n - 1)), n);
    }

    @Override public int size() { return count; }

    @Override @SuppressWarnings("unchecked") public E get(int index) {
        if (index < 0 || index >= count) throw new IndexOutOfBoundsException(Integer.toString(index));
        return index == count - 1 ? last : (E) pages[index >>> SHIFT][index & MASK];
    }

    public VersionedList<E> replacing(int index, E value) {
        Objects.requireNonNull(value);
        if (get(index) == value) return this;
        if (index == count - 1) return new VersionedList<>(pages, value, count);
        int p = index >>> SHIFT;
        Object[][] updated = pages.clone();
        updated[p] = pages[p].clone();
        updated[p][index & MASK] = value;
        return new VersionedList<>(updated, last, count);
    }

    public VersionedList<E> appending(E value) {
        Objects.requireNonNull(value);
        if (count == 0) return new VersionedList<>(EMPTY, value, 1);
        int p = (count - 1) >>> SHIFT, slot = (count - 1) & MASK;
        Object[][] updated = Arrays.copyOf(pages, p + 1);
        updated[p] = slot == 0 ? new Object[1] : Arrays.copyOf(pages[p], slot + 1);
        updated[p][slot] = last;
        return new VersionedList<>(updated, value, count + 1);
    }

    /** True is sufficient proof even if the UI skipped an arbitrary number of frames. */
    public static boolean samePrefix(List<?> a, List<?> b) {
        return a instanceof VersionedList<?> x && b instanceof VersionedList<?> y
                && x.count > 0 && x.count == y.count && x.pages == y.pages;
    }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (other instanceof VersionedList<?> that && samePrefix(this, that))
            return last.equals(that.last);
        return super.equals(other);
    }

    @Override public int hashCode() { return super.hashCode(); }
}
