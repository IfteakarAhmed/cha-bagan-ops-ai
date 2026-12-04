package com.chabagan.ops.core.incident;

import java.time.Instant;
import java.util.Map;

/** The incident as its events say it is. The {@code incidents} row is a copy of this. */
public record Snapshot(String incidentId, String datasetId, String service, IncidentStatus status, Instant openedAt,
        String openedBy, Instant updatedAt, String severity, String severityReason, String severitySetBy,
        boolean verified, Map<String, Object> verification, Map<String, Object> closure, Instant closedAt,
        long lastEventId) {
}
