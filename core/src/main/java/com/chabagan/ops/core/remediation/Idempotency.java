package com.chabagan.ops.core.remediation;

/** Section R4: every proposed action carries one of three idempotency classes. */
public enum Idempotency {
    /** Replaying it leaves the same world behind. */
    IDEMPOTENT,
    /** Replaying it leaves a different world each time. */
    NON_IDEMPOTENT,
    /** It cannot be taken back. */
    IRREVERSIBLE;

    public static Idempotency parse(String text) {
        return valueOf(text.trim().toUpperCase(java.util.Locale.ROOT).replace('-', '_'));
    }
}
