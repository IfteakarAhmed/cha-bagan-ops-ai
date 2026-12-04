package com.chabagan.ops.core.observe;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * What a replayed dataset says about itself. {@code facts} holds the remaining context entries as received
 * (canary routes, controllers, pods, retry policy, sync windows, ...). {@code edgePath} keeps the fixture's
 * structure: a nested list is a set of parallel branches.
 */
public record ScenarioContext(
        String datasetId,
        String path,
        String scenario,
        String title,
        String reading,
        Instant windowStart,
        Instant windowEnd,
        Integer stepSeconds,
        Instant decisionTime,
        List<ServiceInfo> services,
        List<Object> edgePath,
        String declaredEmergencyPattern,
        Map<String, Object> facts) {

    /** Replay "now": the decision time when the fixture states one, else the end of its window. */
    public Instant now() {
        return decisionTime != null ? decisionTime : windowEnd;
    }
}
