package com.chabagan.ops.core.observe;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

/**
 * One value of one series. A counter or gauge point has {@code windowStart == windowEnd}; a window total spans its
 * window. {@code value == null} marks a scrape gap: it is kept as a gap, never filled in. Counter resets are not
 * corrected here. {@code flags} belong to the series.
 */
public record MetricSample(
        String seriesId,
        String name,
        Map<String, String> labels,
        MetricKind kind,
        Instant windowStart,
        Instant windowEnd,
        Double value,
        Set<String> flags) {
}
