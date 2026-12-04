package com.chabagan.ops.core.impact;

import java.util.List;

/** A severity with the reason it was set and every rule that was weighed, so the decision explains itself. */
public record Severity(String level, String reason, List<Factor> factors) {

    public static final String SEV1 = "SEV-1";
    public static final String SEV2 = "SEV-2";
    public static final String SEV3 = "SEV-3";
    public static final String UNATTRIBUTED = "UNATTRIBUTED";

    /** One rule of the policy: whether it matched, and what it saw. The first matching rule decides. */
    public record Factor(String rule, boolean matched, String detail) {
    }

    public static boolean isHumanSettable(String level) {
        return SEV1.equals(level) || SEV2.equals(level) || SEV3.equals(level);
    }
}
