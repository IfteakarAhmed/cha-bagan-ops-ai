package com.chabagan.ops.core.safety;

import com.chabagan.ops.core.remediation.Idempotency;
import com.chabagan.ops.core.remediation.ProposedAction;
import com.chabagan.ops.core.remediation.Rung;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Builders for the guard tests: plain data, no scenario and no record id of the product. */
final class Kit {

    static final Instant NOW = Instant.parse("2030-01-01T02:05:00+06:00");

    private Kit() {
    }

    static SafetyConfig config() {
        return new SafetyConfig(
                List.of("human_recency", "emergency", "self_heal_owner", "sync_window", "idempotency", "blast_radius",
                        "autonomy_level", "approval"),
                new SafetyConfig.HumanRecency(Duration.ofMinutes(30), "humans", List.of()),
                new SafetyConfig.Emergency(""),
                new SafetyConfig.GitOps("controllers", "windows", List.of(), List.of(), null),
                new SafetyConfig.BlastRadiusLimit(List.of("ONE", "SOME", "ALL"), "SOME", 3),
                new SafetyConfig.Agent(Level.L1, false, Map.of(), 3, 2));
    }

    static SafetyConfig config(SafetyConfig.HumanRecency h, SafetyConfig.BlastRadiusLimit b, SafetyConfig.Agent a) {
        SafetyConfig c = config();
        return new SafetyConfig(c.chain(), h == null ? c.humanRecency() : h, c.emergency(), c.gitops(),
                b == null ? c.blastRadius() : b, a == null ? c.agent() : a);
    }

    static Rung rung(String id, Idempotency idem, boolean reversible, boolean changesTarget, String via, Level level) {
        return new Rung(id, id.replace('_', ' '), 1, idem, reversible, "undo it", "one route", via, changesTarget, false, id,
                level, new Rung.Conditions(true, Set.of(), Set.of(), Set.of(), null, null), "", "");
    }

    /** An idempotent, reversible, cluster-side action that changes its target, needing L2. */
    static ProposedAction action() {
        return new ProposedAction("ACT-1", rung("fix", Idempotency.IDEMPOTENT, true, true, "cluster", Level.L2), "thing/x",
                "because", "ONE", Level.L2, false);
    }

    static ProposedAction action(Rung r, Level required, boolean requested) {
        return new ProposedAction("ACT-1", r, "thing/x", "because", "ONE", required, requested);
    }

    static ChangeFact change(String author, Instant at, String message) {
        return new ChangeFact("REV-1", "abc123", "repo/mesh", "x/y.yaml", author, at, null, null, message, false);
    }

    static GateContext.Builder ctx() {
        return GateContext.builder(action(), NOW, config());
    }

    static GateContext.Builder ctx(ProposedAction a) {
        return GateContext.builder(a, NOW, config());
    }
}
