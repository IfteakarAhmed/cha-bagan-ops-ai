package com.chabagan.ops.core.incident;

import java.util.Map;

/**
 * The driving port: what the REST API and the UI ask of the platform. Bodies and results are plain maps so the core
 * needs no JSON library; the adapter validates the body in the order of statement Section 12 (fields, identifiers,
 * idempotency, authorisation and approval, state). {@code caller} is who asks and in which role: the role is the one
 * the transport authenticated, never one stated in the body.
 */
public interface IncidentCommand {

    /** Who asks. */
    record Caller(String actor, String role) {
    }

    /** Propose a plan. Without {@code actions} the plan comes from the recovery ladder; every action goes through the safety gate. */
    Map<String, Object> propose(String incidentId, Map<String, Object> body, Caller caller);

    Map<String, Object> decide(String incidentId, Map<String, Object> body, Caller caller);

    Map<String, Object> execute(String incidentId, Map<String, Object> body, Caller caller);

    /** Take back an executed action: queued like an execution, restores the recorded prior values. */
    Map<String, Object> undo(String incidentId, String actionId, Map<String, Object> body, Caller caller);

    Map<String, Object> verify(String incidentId, Map<String, Object> body, Caller caller);

    Map<String, Object> close(String incidentId, Map<String, Object> body, Caller caller);

    Map<String, Object> escalate(String incidentId, Map<String, Object> body, Caller caller);

    Map<String, Object> resume(String incidentId, Map<String, Object> body, Caller caller);

    Map<String, Object> reopen(String incidentId, Map<String, Object> body, Caller caller);
}
