package com.chabagan.ops.core.observe;

import java.time.Instant;
import java.util.Set;

/**
 * One request seen at the edge (Section 10). Identity is the derived id within its dataset; two rows with
 * identical values are still two requests.
 */
public record RequestObservation(
        String id,
        Instant timestamp,
        String route,
        String service,
        String outcome,
        int attemptNumber,
        boolean canary,
        boolean meshRejected,
        long latencyMs,
        Set<String> flags) {
}
