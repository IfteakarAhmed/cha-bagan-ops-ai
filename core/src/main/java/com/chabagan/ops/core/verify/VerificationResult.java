package com.chabagan.ops.core.verify;

import com.chabagan.ops.core.slo.Indicator;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The outcome of re-measuring the indicator after a change. {@code method} says where the post-action numbers came from:
 * {@code measured} (request rows after the change) or {@code simulated} (the simulated cluster, config-driven).
 * Cause removed and symptom resolved are separate facts: a removed cause with a persisting symptom is not a recovery.
 */
public record VerificationResult(Status status, String method, Indicator before, Indicator after, double threshold,
        Instant postFrom, Instant postTo, long postRows, Boolean causeRemoved, boolean symptomResolved, String reason) {

    public enum Status { RECOVERED, NOT_RECOVERED, INSUFFICIENT_DATA }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", status.name());
        m.put("method", method);
        m.put("before", before == null ? null : brief(before));
        m.put("after", after == null ? null : brief(after));
        m.put("threshold_burn_below", threshold);
        m.put("post_window", Map.of("from", String.valueOf(postFrom), "to", String.valueOf(postTo), "rows", postRows));
        m.put("cause_removed", causeRemoved);
        m.put("symptom_resolved", symptomResolved);
        m.put("reason", reason);
        return m;
    }

    private static Map<String, Object> brief(Indicator i) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("errors", i.errors());
        m.put("total", i.total());
        m.put("error_rate", i.errorRate());
        m.put("burn_rate", i.burnRate());
        return m;
    }
}
