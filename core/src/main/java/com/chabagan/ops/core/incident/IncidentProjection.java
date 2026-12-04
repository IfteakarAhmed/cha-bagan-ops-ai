package com.chabagan.ops.core.incident;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Rebuilds an incident from its events and nothing else (the read side of Event Sourcing + CQRS). The stored row is
 * only a cache of this fold; a test replays the events and compares.
 */
public final class IncidentProjection {

    private IncidentProjection() {
    }

    /** Folds one incident's events, oldest first. Empty when the stream holds no {@code incident_detected}. */
    public static Optional<Snapshot> fold(List<Fact> facts) {
        String id = null;
        String dataset = null;
        String service = null;
        IncidentStatus status = null;
        Instant openedAt = null;
        String openedBy = null;
        Instant updatedAt = null;
        String severity = null;
        String severityReason = null;
        String severitySetBy = null;
        boolean verified = false;
        Map<String, Object> verification = null;
        Map<String, Object> closure = null;
        Instant closedAt = null;
        long last = 0;
        for (Fact f : facts) {
            last = f.id();
            switch (f.type()) {
                case EventTypes.INCIDENT_DETECTED -> {
                    id = str(f.payload().get("incident_id"));
                    dataset = str(f.payload().get("dataset_id"));
                    service = str(f.payload().get("service"));
                    status = IncidentStatus.DETECTED;
                    openedAt = f.at();
                    openedBy = f.actor();
                    updatedAt = f.at();
                }
                case EventTypes.STATUS_CHANGED -> {
                    status = IncidentStatus.valueOf(str(f.payload().get("to")));
                    updatedAt = f.at();
                    closedAt = status == IncidentStatus.RESOLVED ? f.at() : null;
                    if (status != IncidentStatus.RESOLVED) {
                        verified = false;
                    }
                }
                case EventTypes.RECOVERY_VERIFIED -> {
                    verified = true;
                    verification = f.payload();
                }
                case EventTypes.VERIFICATION_FAILED -> {
                    verified = false;
                    verification = f.payload();
                }
                case EventTypes.INCIDENT_RESOLVED -> closure = f.payload();
                case EventTypes.SEVERITY_CHANGED -> {
                    if (f.payload().get("after") instanceof Map<?, ?> after) {
                        severity = str(after.get("severity"));
                        severityReason = str(after.get("severity_reason"));
                        severitySetBy = str(after.get("severity_set_by"));
                        updatedAt = f.at();
                    }
                }
                default -> {
                    // history only; no effect on the incident's state
                }
            }
        }
        if (status == null) {
            return Optional.empty();
        }
        return Optional.of(new Snapshot(id, dataset, service, status, openedAt, openedBy, updatedAt, severity,
                severityReason, severitySetBy, verified, verification, closure, closedAt, last));
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
