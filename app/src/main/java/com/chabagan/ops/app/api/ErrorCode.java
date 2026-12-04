package com.chabagan.ops.app.api;

import org.springframework.http.HttpStatus;

/**
 * The error codes of the API (statement Section 12). The statement fixes the HTTP status of each situation, so each
 * code has one; the three 409s are three different codes. {@code INVALID_INPUT} is 400, or 422 when the fields are
 * well formed but contradict the stored record.
 */
public enum ErrorCode {
    /** Empty or invalid input: which field needs correcting. */
    INVALID_INPUT(HttpStatus.BAD_REQUEST),
    /** Unknown service, mesh object, revision or incident: never substituted by a valid one. */
    UNKNOWN_REFERENCE(HttpStatus.NOT_FOUND),
    /** The caller's role does not hold the permission; the body names the roles that do. */
    FORBIDDEN_ROLE(HttpStatus.FORBIDDEN),
    /** An action needs approval that has not been granted; the body names the approver roles. */
    APPROVAL_MISSING(HttpStatus.CONFLICT),
    /** The transition is not valid from the current status; the body names it and what is allowed. */
    INVALID_TRANSITION(HttpStatus.CONFLICT),
    /** The target was changed by a human too recently (raised by the R4 safety chain; declared here for the contract). */
    RECENT_HUMAN_CHANGE(HttpStatus.CONFLICT),
    /** Closure attempted with no recorded verification. */
    VERIFICATION_MISSING(HttpStatus.CONFLICT),
    /** An AI or telemetry source, or the store, is unavailable: input preserved, manual review offered. */
    SOURCE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE);

    private final HttpStatus status;

    ErrorCode(HttpStatus status) {
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }
}
