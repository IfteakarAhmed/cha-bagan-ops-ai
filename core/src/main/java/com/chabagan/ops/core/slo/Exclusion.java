package com.chabagan.ops.core.slo;

import com.chabagan.ops.core.observe.RequestObservation;
import java.util.Locale;

/**
 * A Specification over one request: does this exclusion rule remove it from the user-visible indicator?
 * Each exclusion explains itself, so a reviewer can disagree with a rule and see what it did.
 */
public interface Exclusion {

    String id();

    boolean matches(RequestObservation request);

    /** What the rule means, e.g. "rollout = canary". */
    String describe();

    /** For example "removed 4,242 requests: rollout = canary". */
    default String explain(long removed) {
        return String.format(Locale.US, "removed %,d request%s: %s", removed, removed == 1 ? "" : "s", describe());
    }
}
