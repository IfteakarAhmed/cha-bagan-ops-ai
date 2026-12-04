package com.chabagan.ops.core.incident;

/** Closure was attempted with no recorded, passed verification for the current attempt. */
public final class VerificationMissingException extends RuntimeException {

    private final transient IncidentStatus current;

    public VerificationMissingException(IncidentStatus current) {
        super("A verification that the indicator recovered must be recorded before the incident is closed");
        this.current = current;
    }

    public IncidentStatus current() {
        return current;
    }
}
