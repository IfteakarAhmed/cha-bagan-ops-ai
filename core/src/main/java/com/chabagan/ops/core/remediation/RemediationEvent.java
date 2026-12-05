package com.chabagan.ops.core.remediation;

import java.time.Instant;
import java.util.Map;

/**
 * A fact an adapter produced while it worked (pr_opened, ci_passed, ci_failed, pr_merged, sync_applied,
 * remediation_compensated, ...). The adapter returns them in order; the executor records each one as a history event,
 * so the adapter never writes to the event store itself.
 */
public record RemediationEvent(String type, Instant at, Map<String, Object> payload) {

    public RemediationEvent {
        payload = payload == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(payload));
    }
}
