package com.chabagan.ops.core.observe;

import java.time.Instant;
import java.util.List;

/** Metric samples and the request rows of a dataset. Times are optional bounds (inclusive start, exclusive end). */
public interface MetricsQuery {
    List<MetricSample> samples(String datasetId, String name, Instant from, Instant to, int limit, int offset);

    List<RequestObservation> requests(String datasetId, Instant from, Instant to, int limit, int offset);
}
