package com.chabagan.ops.core.remediation;

/** A field no longer holds what the command expected. Permanent: trying again cannot help. Nothing was changed. */
public class PreconditionFailedException extends RuntimeException {

    private final String objectRef;
    private final String field;
    private final String expected;
    private final String actual;

    public PreconditionFailedException(String objectRef, String field, String expected, String actual) {
        super(objectRef + " field '" + field + "' is " + (actual == null ? "not set" : "'" + actual + "'")
                + " but the action expected " + expected + "; it changed since it was planned, so nothing was applied");
        this.objectRef = objectRef;
        this.field = field;
        this.expected = expected;
        this.actual = actual;
    }

    public String objectRef() {
        return objectRef;
    }

    public String field() {
        return field;
    }

    public String expected() {
        return expected;
    }

    public String actual() {
        return actual;
    }
}
