package com.chabagan.ops.core.remediation;

import com.chabagan.ops.core.safety.Level;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * An action as proposed, with the three classifications of R4 (idempotency class, reversibility, blast radius), its
 * safety classification and the autonomy level it needs. {@code approvalRequested} is the proposer's own request:
 * the gate can add to it, never remove it.
 */
public record ProposedAction(
        String actionId,
        Rung rung,
        String target,
        String reason,
        String blastRadius,
        Level autonomyRequired,
        boolean approvalRequested) {

    public static final String SAFE = "safe_to_automate";
    public static final String NEEDS_APPROVAL = "needs_approval";
    public static final String IRREVERSIBLE = "irreversible";

    public String action() {
        return rung.id();
    }

    /** Idempotent and reversible: eligible for autonomy. Irreversible or not reversible: never. Otherwise a human decides. */
    public String safety() {
        if (rung.idempotency() == Idempotency.IRREVERSIBLE || !rung.reversible()) {
            return IRREVERSIBLE;
        }
        return rung.idempotency() == Idempotency.IDEMPOTENT ? SAFE : NEEDS_APPROVAL;
    }

    public Map<String, Object> classification() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("idempotency_class", rung.idempotency().name().toLowerCase(java.util.Locale.ROOT));
        m.put("reversible", rung.reversible());
        m.put("reversibility", rung.reversibility());
        m.put("blast_radius", blastRadius);
        m.put("safety_class", safety());
        m.put("autonomy_required", autonomyRequired.name());
        return m;
    }
}
