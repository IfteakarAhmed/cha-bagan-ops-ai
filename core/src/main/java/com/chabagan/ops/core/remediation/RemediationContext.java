package com.chabagan.ops.core.remediation;

import java.util.Map;

/**
 * What an adapter that writes to a repository needs to know beyond the field edits: which incident the change is for,
 * which recorded change (commit) the attribution blames, why, who approved it and whether the safety chain required an
 * approval. All of it comes from the incident's own history; nothing here names a scenario or a record. It is optional:
 * the simulated cluster ignores it.
 *
 * @param changeRef the change the incident blames (a commit id as the change event carries it); null when unknown
 * @param approvedBy the person whose approval is on record, or null
 * @param requiresApproval the safety chain (or the plan) required a person's approval before the change may land
 * @param evidence the attribution's evidence block, as recorded (ids of stored records), quoted in the pull request
 */
public record RemediationContext(String incidentId, String changeRef, String planId, String reason, String approvedBy,
        boolean requiresApproval, Map<String, Object> evidence) {

    public RemediationContext {
        evidence = evidence == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(evidence));
    }
}
