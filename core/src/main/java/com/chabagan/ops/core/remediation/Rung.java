package com.chabagan.ops.core.remediation;

import com.chabagan.ops.core.safety.Level;
import java.util.Set;

/**
 * One rung of the recovery ladder (config/ladder.yaml). {@code id} is the action name a plan uses, {@code level} the
 * words a person reads ("roll back"). {@code order} runs from least to most invasive. {@code changesTarget} is true
 * when the action alters the mesh object the incident is about (the guards about human, emergency and self-heal
 * ownership only apply then). {@code appliesVia} is {@code cluster} (direct to the running cluster) or {@code git}.
 * {@code terminal} means the rung hands the incident to a human instead of changing anything.
 */
public record Rung(
        String id,
        String level,
        int order,
        Idempotency idempotency,
        boolean reversible,
        String reversibility,
        String blastRadius,
        String appliesVia,
        boolean changesTarget,
        boolean terminal,
        String autonomyKey,
        Level autonomy,
        Conditions when,
        String chosenBecause,
        String skipReason) {

    /** What must hold for the rung to be chosen. Empty sets mean "any". */
    public record Conditions(boolean always, Set<String> causeKinds, Set<String> mechanisms, Set<String> scopes,
            Boolean attributed, Boolean hasPreviousValue) {
    }

    public static final String FROM_IMPACT = "from_impact";
}
