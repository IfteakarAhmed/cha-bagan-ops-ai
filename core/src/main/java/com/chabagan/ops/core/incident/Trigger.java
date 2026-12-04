package com.chabagan.ops.core.incident;

/** What happened to an incident. Each trigger is legal from some states only; the states decide (State pattern). */
public enum Trigger {
    START_ATTRIBUTION,
    ATTRIBUTE,
    DECLINE,
    REVIEW_INPUT,
    /** Addition beyond Section 9: a reviewer sends an attributed incident back to review (PATCH status). */
    RETURN_TO_REVIEW,
    BEGIN_PLANNING,
    REQUEST_APPROVAL,
    APPROVE,
    REJECT,
    BEGIN_EXECUTION,
    COMPLETE_EXECUTION,
    NOT_RECOVERED,
    CLOSE,
    ESCALATE,
    RESUME,
    REOPEN
}
