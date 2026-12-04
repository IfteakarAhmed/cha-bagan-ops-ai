package com.chabagan.ops.core.impact;

import com.chabagan.ops.core.slo.Indicator;

/**
 * R3 for one incident: internal and user-visible error rates side by side, the retry amplification with its counters,
 * the blast radius and the severity with its reason.
 */
public record Impact(String service, ErrorRates errorRates, RetryAmplification retry, BlastRadius blastRadius,
        Severity severity) {

    /** {@code internal}: every attempt, before any exclusion. {@code userVisible}: what the error budget is charged on. */
    public record ErrorRates(Indicator internal, Indicator userVisible, String path, String note) {
    }
}
