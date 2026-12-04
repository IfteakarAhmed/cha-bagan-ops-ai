package com.chabagan.ops.core.incident;

/** The lifecycle statuses of statement Section 9. A status is a decision state, never a processing state. */
public enum IncidentStatus {
    DETECTED, ATTRIBUTING, ATTRIBUTED, NEEDS_REVIEW, PLANNING, AWAITING_APPROVAL, EXECUTING, VERIFYING, RESOLVED, ESCALATED
}
