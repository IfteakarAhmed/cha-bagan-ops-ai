package com.chabagan.ops.core.observe;

/** What a metric value means. */
public enum MetricKind {
    /** Cumulative counter point (monotonic, may reset). */
    COUNTER,
    /** Gauge point. */
    GAUGE,
    /** A total over {@code [windowStart, windowEnd]}, as in the five-minute baseline fixtures. */
    WINDOW_TOTAL
}
