package com.chabagan.ops.core.remediation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chabagan.ops.core.safety.Level;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LadderPolicyTest {

    private static Rung rung(String id, int order, Rung.Conditions when, boolean terminal) {
        return new Rung(id, id.replace('_', ' '), order, Idempotency.IDEMPOTENT, true, "undo", Rung.FROM_IMPACT, "cluster", true,
                terminal, id, Level.L2, when, "chosen {object}", "skipped for {mechanism}");
    }

    private static Rung.Conditions kind(String k) {
        return new Rung.Conditions(false, Set.of(k), Set.of(), Set.of(), null, null);
    }

    private static final LadderConfig LADDER = new LadderConfig(List.of(
            rung("retry", 1, new Rung.Conditions(false, Set.of(), Set.of("transient"), Set.of(), null, null), false),
            rung("roll_back", 2, new Rung.Conditions(false, Set.of("CONFIG"), Set.of(), Set.of(), null, true), false),
            rung("quarantine", 3, kind("INSTANCE"), false),
            rung("escalate", 4, new Rung.Conditions(true, Set.of(), Set.of(), Set.of(), null, null), true)));

    private static LadderFacts facts(String kind, String mechanism, boolean previous) {
        return new LadderFacts(kind != null, kind, mechanism, "Obj/x", "field.a", previous, "WIDE", List.of("s1", "s2"), "s1");
    }

    @Test
    void theLeastInvasiveApplicableRungIsChosenAndEveryRungKeepsItsReason() {
        LadderDecision d = new LadderPolicy(LADDER, Map.of()).decide(facts("CONFIG", "pool", true));
        assertThat(d.chosen().id()).isEqualTo("roll_back");
        assertThat(d.considered()).extracting(LadderDecision.Considered::outcome)
                .containsExactly("skipped", "chosen", "not_reached", "not_reached");
        assertThat(d.considered().get(0).reason()).isEqualTo("skipped for pool");
        assertThat(d.considered().get(1).reason()).isEqualTo("chosen Obj/x");
        assertThat(d.reason()).isEqualTo("chosen Obj/x");
    }

    @Test
    void aRungThatWasTriedAndDidNotRecoverIsNeverProposedAgain() {
        LadderDecision d = new LadderPolicy(LADDER, Map.of())
                .decide(facts("CONFIG", "pool", true).withTried(Map.of("roll_back", "burn 98x after the change (event 7)")));
        assertThat(d.chosen().id()).isEqualTo("escalate");
        assertThat(d.considered().get(1).outcome()).isEqualTo("skipped");
        assertThat(d.considered().get(1).reason()).contains("already tried and did not recover").contains("event 7");
    }

    @Test
    void aMoreSpecificCauseStopsAtAnEarlierRung() {
        assertThat(new LadderPolicy(LADDER, Map.of()).decide(facts("CONFIG", "transient", true)).chosen().id()).isEqualTo("retry");
    }

    @Test
    void withNothingApplicableTheLadderEndsInEscalation() {
        assertThat(new LadderPolicy(LADDER, Map.of()).decide(facts("CONFIG", "pool", false)).chosen().id()).isEqualTo("escalate");
        assertThat(new LadderPolicy(LADDER, Map.of()).decide(facts(null, null, false)).chosen().terminal()).isTrue();
    }

    @Test
    void autonomyPerActionComesFromTheOverridesAndBlastRadiusFromTheImpact() {
        LadderPolicy p = new LadderPolicy(LADDER, Map.of("roll_back", Level.L3));
        ProposedAction a = p.action(LADDER.find("roll_back").orElseThrow(), "A-1", "Obj/x", "why", facts("CONFIG", "pool", true), false);
        assertThat(a.autonomyRequired()).isEqualTo(Level.L3);
        assertThat(a.blastRadius()).isEqualTo("WIDE (s1, s2)");
        assertThat(a.safety()).isEqualTo(ProposedAction.SAFE);
        assertThat(a.classification()).containsKeys("idempotency_class", "reversible", "reversibility", "blast_radius", "safety_class",
                "autonomy_required");
    }

    @Test
    void rungsAreFoundByIdOrByTheWordsPeopleUseAndNothingElse() {
        assertThat(LADDER.find("roll back")).isPresent();
        assertThat(LADDER.find("Roll-Back")).isPresent();
        assertThat(LADDER.find("restart_service")).isEmpty();
        assertThat(LADDER.ids()).doesNotContain("restart");
    }

    @Test
    void aLadderMustEndInEscalationAndHaveUniqueRungs() {
        assertThatThrownBy(() -> new LadderConfig(List.of(rung("roll_back", 1, kind("CONFIG"), false)))).hasMessageContaining("escalate");
        assertThatThrownBy(() -> new LadderConfig(List.of(rung("a", 1, kind("X"), false), rung("a", 2, kind("Y"), false),
                rung("escalate", 3, new Rung.Conditions(true, Set.of(), Set.of(), Set.of(), null, null), true)))).hasMessageContaining("unique");
    }

    @Test
    void theClassificationFollowsIdempotencyAndReversibility() {
        Rung risky = new Rung("x", "x", 1, Idempotency.NON_IDEMPOTENT, true, "undo", "b", "cluster", true, false, "x", Level.L2, kind("K"), "", "");
        Rung irreversible = new Rung("y", "y", 1, Idempotency.IDEMPOTENT, false, "none", "b", "cluster", true, false, "y", Level.L2, kind("K"), "", "");
        assertThat(new ProposedAction("A", risky, "t", "r", "b", Level.L2, false).safety()).isEqualTo(ProposedAction.NEEDS_APPROVAL);
        assertThat(new ProposedAction("A", irreversible, "t", "r", "b", Level.L2, false).safety()).isEqualTo(ProposedAction.IRREVERSIBLE);
    }
}
