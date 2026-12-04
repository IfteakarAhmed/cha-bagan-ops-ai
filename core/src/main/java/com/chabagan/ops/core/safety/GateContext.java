package com.chabagan.ops.core.safety;

import com.chabagan.ops.core.remediation.ProposedAction;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Everything the guards read, gathered once by the application: the action, the changes to its target, the
 * controllers and windows of the scenario, the blast radius, the counts, and whether a person has approved it.
 * Time is {@code now} from the Clock port; guards never read a clock themselves.
 */
public record GateContext(
        ProposedAction action,
        String incidentId,
        Instant now,
        SafetyConfig config,
        List<ChangeFact> changes,
        Set<String> humanPrincipals,
        String emergencyPattern,
        List<Controller> controllers,
        List<SyncWindow> syncWindows,
        Map<String, Object> gitopsEvidence,
        Map<String, Object> predictedFlap,
        String scope,
        List<String> services,
        int identicalPlans,
        int actionsLastHour,
        boolean approved,
        String approvedBy,
        String idempotencyKey,
        List<String> approverRoles) {

    public static Builder builder(ProposedAction action, Instant now, SafetyConfig config) {
        return new Builder(action, now, config);
    }

    /** Defaults are "nothing known": no changes, no controllers, no windows, nothing approved. */
    public static final class Builder {
        private final ProposedAction action;
        private final Instant now;
        private final SafetyConfig config;
        private String incidentId;
        private List<ChangeFact> changes = List.of();
        private Set<String> humans = Set.of();
        private String pattern;
        private List<Controller> controllers = List.of();
        private List<SyncWindow> windows = List.of();
        private Map<String, Object> evidence = Map.of();
        private Map<String, Object> flap = Map.of();
        private String scope;
        private List<String> services = List.of();
        private int identical;
        private int lastHour;
        private boolean approved;
        private String approvedBy;
        private String key;
        private List<String> approvers = List.of();

        private Builder(ProposedAction action, Instant now, SafetyConfig config) {
            this.action = action;
            this.now = now;
            this.config = config;
        }

        public Builder incident(String v) {
            incidentId = v;
            return this;
        }

        public Builder changes(List<ChangeFact> v) {
            changes = v;
            return this;
        }

        public Builder humans(Set<String> v) {
            humans = v;
            return this;
        }

        public Builder emergencyPattern(String v) {
            pattern = v;
            return this;
        }

        public Builder controllers(List<Controller> v) {
            controllers = v;
            return this;
        }

        public Builder windows(List<SyncWindow> v) {
            windows = v;
            return this;
        }

        public Builder gitopsEvidence(Map<String, Object> v) {
            evidence = v;
            return this;
        }

        public Builder flap(Map<String, Object> v) {
            flap = v;
            return this;
        }

        public Builder blast(String scope, List<String> services) {
            this.scope = scope;
            this.services = services;
            return this;
        }

        public Builder identicalPlans(int v) {
            identical = v;
            return this;
        }

        public Builder actionsLastHour(int v) {
            lastHour = v;
            return this;
        }

        public Builder approved(String by) {
            approved = by != null;
            approvedBy = by;
            return this;
        }

        public Builder key(String v) {
            key = v;
            return this;
        }

        public Builder approverRoles(List<String> v) {
            approvers = v;
            return this;
        }

        public GateContext build() {
            return new GateContext(action, incidentId, now, config, changes, humans, pattern, controllers, windows,
                    evidence, flap, scope, services, identical, lastHour, approved, approvedBy, key, approvers);
        }
    }
}
