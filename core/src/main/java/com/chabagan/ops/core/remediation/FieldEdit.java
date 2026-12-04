package com.chabagan.ops.core.remediation;

/**
 * One edit to one field of one object, with its precondition. {@code value == null} removes the field. The
 * precondition is checked against the value the cluster holds at the moment of the edit, never against what the
 * plan assumed: {@link Precondition#EQUALS} the expected value, {@link Precondition#ABSENT} (no such field) or
 * {@link Precondition#EXISTS} (some value, unknown to the planner).
 */
public record FieldEdit(String field, Precondition precondition, String expected, String value) {

    public enum Precondition { EQUALS, ABSENT, EXISTS }

    public static FieldEdit expecting(String field, String expected, String value) {
        return expected == null ? new FieldEdit(field, Precondition.EXISTS, null, value)
                : new FieldEdit(field, Precondition.EQUALS, expected, value);
    }

    public static FieldEdit adding(String field, String value) {
        return new FieldEdit(field, Precondition.ABSENT, null, value);
    }

    /** Edit that expects the exact value {@code expected}, or no value at all when it is null. */
    public static FieldEdit exactly(String field, String expected, String value) {
        return expected == null ? new FieldEdit(field, Precondition.ABSENT, null, value)
                : new FieldEdit(field, Precondition.EQUALS, expected, value);
    }

    /** Does the cluster's current value satisfy the precondition? */
    public boolean holds(String current) {
        return switch (precondition) {
            case EQUALS -> expected.equals(current);
            case ABSENT -> current == null;
            case EXISTS -> current != null;
        };
    }

    public String describeExpectation() {
        return switch (precondition) {
            case EQUALS -> "'" + expected + "'";
            case ABSENT -> "no value";
            case EXISTS -> "some value";
        };
    }
}
