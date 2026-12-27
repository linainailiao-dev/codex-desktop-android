package com.ai.codex.nativechat;

import com.ai.codex.nativechat.timeline.MessageProjection;
import com.ai.codex.nativechat.timeline.Timeline;
import java.util.List;
import java.util.Set;

/** Calls the same projection paths as MessageList without constructing Android Views. */
final class ProjectionDriver {
    private final MessageProjection projection = new MessageProjection();
    private List<Timeline.Row> source = List.of();
    private List<Timeline.Row> visible;

    List<Timeline.Row> update(List<Timeline.Row> rows) {
        if (projection.updateTail(source, rows) == MessageProjection.Change.REBUILD)
            visible = projection.project(rows, Set.of());
        source = rows;
        return visible;
    }
}
