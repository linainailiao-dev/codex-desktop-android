package com.ai.codex.nativechat.timeline;

import com.ai.codex.nativechat.files.ChatImage;

import com.ai.codex.nativechat.timeline.Timeline.Kind;
import com.ai.codex.nativechat.timeline.Timeline.Row;
import com.ai.codex.nativechat.collections.VersionedList;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Worker-owned projection. Only immutable lists and rows cross the UI boundary. */
final class TimelineProjection {
    private VersionedList<Row> visible = VersionedList.empty();
    private String changedKey;
    private Row before;
    private boolean rebuild;

    void clear() {
        visible = VersionedList.empty();
        changedKey = null;
        before = null;
        rebuild = false;
    }

    void invalidate() { rebuild = true; }

    // Keep the original identity across a burst of writes before the next publication.
    void changing(String key, Row old) {
        if (rebuild) return;
        if (changedKey == null) {
            changedKey = key;
            before = old;
        } else if (!changedKey.equals(key)) rebuild = true;
    }

    boolean dirty() { return rebuild || changedKey != null; }

    List<Row> current() { return visible; }

    List<Row> publish(java.util.Map<String, Row> items) {
        Row row = rebuild ? null : items.get(changedKey);
        int last = visible.size() - 1;
        if (row != null && row.images().isEmpty() && hasBody(row) && before == null) {
            visible = visible.appending(row);
        } else if (row != null && row.images().isEmpty() && hasBody(row)
                && last >= 0 && visible.get(last) == before) {
            visible = visible.replacing(last, row);
        } else {
            visible = project(items.values(), items.size());
        }
        changedKey = null;
        before = null;
        rebuild = false;
        return visible;
    }

    private static boolean hasBody(Row row) { return row.tool() || row.textLength() != 0; }

    private static VersionedList<Row> project(Iterable<Row> items, int size) {
        var output = new ArrayList<Row>(size);
        Gallery gallery = null;
        for (Row row : items) {
            if (hasBody(row)) {
                if (gallery != null) {
                    output.add(gallery.row());
                    gallery = null;
                }
                output.add(row);
            }
            if (row.images().isEmpty()) continue;
            if (gallery != null && gallery.accepts(row)) gallery.add(row.images());
            else {
                if (gallery != null) output.add(gallery.row());
                gallery = new Gallery(row);
            }
        }
        if (gallery != null) output.add(gallery.row());
        return VersionedList.copyOf(output);
    }

    private record ImageId(String source, String viewKey) {
        ImageId(ChatImage image) { this(image.source(), image.viewKey()); }
    }

    /** Preserve image order and turn boundaries, and freeze each gallery only once. */
    private static final class Gallery {
        final String key;
        final boolean sent, viewed;
        final List<ChatImage> first;
        private HashSet<ImageId> seen;
        private ArrayList<ChatImage> merged;

        Gallery(Row row) {
            key = row.key() + "/images";
            sent = row.kind() == Kind.USER;
            first = row.images();
            viewed = first.get(0).viewed();
        }

        boolean accepts(Row row) {
            int slash = row.key().indexOf('/');
            return !sent && row.kind() != Kind.USER && slash > 0
                    && viewed == row.images().get(0).viewed()
                    && key.regionMatches(0, row.key(), 0, slash + 1);
        }

        void add(List<ChatImage> images) {
            if (merged == null) {
                merged = new ArrayList<>(first);
                seen = new HashSet<>();
                for (ChatImage image : first) seen.add(new ImageId(image));
            }
            for (ChatImage image : images) if (seen.add(new ImageId(image))) merged.add(image);
        }

        Row row() {
            List<ChatImage> images = merged == null ? first : List.copyOf(merged);
            int n = images.size();
            String title = (sent ? "已发送图片" : "图片") + (n == 1 ? "" : " · " + n + " 张");
            if (viewed) title = n == 1 ? "已查看图片 · " + images.get(0).label() : "已查看 " + n + " 张图片";
            return new Row(key, Kind.IMAGES, title, "", false, images);
        }
    }
}
