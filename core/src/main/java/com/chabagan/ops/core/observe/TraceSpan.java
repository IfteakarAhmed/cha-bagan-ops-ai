package com.chabagan.ops.core.observe;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

/**
 * A trace span with canonical attribute names ({@code http.response.status_code}, never the legacy spelling).
 * {@code start}/{@code end} are null for the baseline fixtures, which carry no span times. Attribute values are
 * untrusted data.
 */
public record TraceSpan(
        String id,
        String traceId,
        String spanId,
        String parentSpanId,
        String service,
        String spanKind,
        String statusCode,
        String name,
        Instant start,
        Instant end,
        Map<String, Object> attributes,
        Set<String> flags) {
}
