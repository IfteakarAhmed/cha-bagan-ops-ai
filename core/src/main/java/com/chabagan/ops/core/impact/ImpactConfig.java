package com.chabagan.ops.core.impact;

import java.util.List;
import java.util.Set;

/**
 * The R3 configuration as plain data (config/impact.yaml). Counter names, replica metrics and the severity rules
 * live here; the engine names nothing of its own.
 *
 * @param retry null when no retry counters are configured (no amplification is computed)
 * @param replicas null when replica counts are not configured
 */
public record ImpactConfig(Retry retry, Replicas replicas, SeverityRules severity) {

    /** Counters of the retry amplification: attempts sent, retries among them, retries that succeeded. */
    public record Retry(String attempts, String retries, String retrySuccess) {
    }

    /** Where the replicas of a service are listed and counted. */
    public record Replicas(String contextKey, String label, String ready, String desired) {
    }

    /**
     * {@code sev1Actions}: ladder actions that make a fired tier page-worthy (SEV-1). {@code routeMinShare}: the share
     * of user-visible failures on one route at which the incident counts as confined to that route.
     */
    public record SeverityRules(Set<String> sev1Actions, double routeMinShare, long routeMinFailures) {
        public SeverityRules {
            sev1Actions = Set.copyOf(sev1Actions);
            if (!(routeMinShare > 0 && routeMinShare <= 1)) {
                throw new IllegalArgumentException("route_confinement.min_share must be in (0, 1], got " + routeMinShare);
            }
        }
    }

    public static ImpactConfig defaults() {
        return new ImpactConfig(null, null, new SeverityRules(Set.of("page"), 0.9, 1));
    }

    public List<String> retryCounters() {
        return retry == null ? List.of() : List.of(retry.attempts(), retry.retries());
    }
}
