package com.chabagan.ops.core.observe;

import java.time.Instant;
import java.util.List;

/** Change history: configuration revisions and the four change streams. Always scoped to one dataset; a null path means any path. */
public interface ChangeEventSource {
    List<ChangeEvent> changeEvents(String datasetId, String path, Instant from, Instant to, int limit, int offset);

    List<ConfigRevision> configRevisions(String datasetId, String path, int limit, int offset);
}
