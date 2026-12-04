package com.chabagan.ops.app.store;

import com.chabagan.ops.core.observe.ScenarioContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** A stored dataset: its context plus what ingest recorded about it. */
public record DatasetInfo(
        ScenarioContext context,
        String format,
        String directorySource,
        Map<String, Integer> counts,
        Map<String, Integer> duplicatesDropped,
        Map<String, Integer> flagCounts,
        List<String> unknownServices,
        Instant loadedAt,
        Instant lastReplayedAt) {
}
