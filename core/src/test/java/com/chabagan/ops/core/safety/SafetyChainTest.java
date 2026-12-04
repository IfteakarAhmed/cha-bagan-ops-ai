package com.chabagan.ops.core.safety;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chabagan.ops.core.safety.guard.ApprovalGuard;
import com.chabagan.ops.core.safety.guard.AutonomyLevelGuard;
import com.chabagan.ops.core.safety.guard.BlastRadiusGuard;
import com.chabagan.ops.core.safety.guard.EmergencyGuard;
import com.chabagan.ops.core.safety.guard.HumanRecencyGuard;
import com.chabagan.ops.core.safety.guard.IdempotencyGuard;
import com.chabagan.ops.core.safety.guard.SelfHealOwnerGuard;
import com.chabagan.ops.core.safety.guard.SyncWindowGuard;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SafetyChainTest {

    private static List<Guard> eight() {
        return new ArrayList<>(List.of(new ApprovalGuard(), new AutonomyLevelGuard(), new BlastRadiusGuard(), new IdempotencyGuard(),
                new SyncWindowGuard(), new SelfHealOwnerGuard(), new EmergencyGuard(), new HumanRecencyGuard()));
    }

    /** A guard written for the test: it touches no existing class. */
    private record Custom(String id, Outcome outcome, List<String> trace) implements Guard {
        @Override
        public Verdict check(GateContext context, List<Verdict> earlier) {
            trace.add(id);
            return new Verdict(id, outcome, "custom " + outcome, Map.of());
        }
    }

    @Test
    void theChainRunsInTheConfiguredOrderNotTheOrderTheGuardsWereFound() {
        SafetyChain chain = SafetyChain.of(eight(), Kit.config().chain());
        assertThat(chain.order()).containsExactly("human_recency", "emergency", "self_heal_owner", "sync_window", "idempotency",
                "blast_radius", "autonomy_level", "approval");
        Decision d = chain.run(Kit.ctx().blast("SOME", List.of("a")).approverRoles(List.of("sre")).build());
        assertThat(d.verdicts().stream().map(Verdict::guard).toList()).containsExactlyElementsOf(chain.order());
    }

    @Test
    void aRefusalEndsTheChainAndHoldsAreAllReported() {
        List<String> trace = new ArrayList<>();
        SafetyChain chain = new SafetyChain(List.of(new Custom("a", Outcome.HOLD, trace), new Custom("b", Outcome.HOLD, trace),
                new Custom("c", Outcome.REFUSE, trace), new Custom("d", Outcome.PASS, trace)));
        Decision d = chain.run(Kit.ctx().build());
        assertThat(trace).containsExactly("a", "b", "c");                  // d never ran
        assertThat(d.refused()).isTrue();
        assertThat(d.refusal().guard()).isEqualTo("c");
        assertThat(d.holds()).extracting(Verdict::guard).containsExactly("a", "b");
        assertThat(d.outcome()).isEqualTo(Decision.REFUSED);
        assertThat(d.executable(true)).isFalse();                          // an approval never overrides a refusal
    }

    @Test
    void heldActionsRunOnlyWithAnApproval() {
        Decision d = new SafetyChain(List.of(new Custom("a", Outcome.HOLD, new ArrayList<>()))).run(Kit.ctx().build());
        assertThat(d.outcome()).isEqualTo(Decision.HELD);
        assertThat(d.heldBy()).isEqualTo("a");
        assertThat(d.executable(false)).isFalse();
        assertThat(d.executable(true)).isTrue();
    }

    @Test
    void aNewGuardJoinsTheChainWithoutEditingAnyExistingGuard() {
        List<String> trace = new ArrayList<>();
        List<Guard> available = eight();
        available.add(new Custom("change_freeze", Outcome.REFUSE, trace));            // the only new thing
        List<String> order = new ArrayList<>(Kit.config().chain());
        order.add(order.indexOf("idempotency"), "change_freeze");                     // and one name in the config
        SafetyChain chain = SafetyChain.of(available, order);
        assertThat(chain.order()).containsSubsequence("sync_window", "change_freeze", "idempotency");
        Decision d = chain.run(Kit.ctx().build());
        assertThat(d.refusal().guard()).isEqualTo("change_freeze");
        assertThat(trace).containsExactly("change_freeze");
        // the existing guards before it ran unchanged
        assertThat(d.verdicts().stream().map(Verdict::guard).toList()).containsExactly("human_recency", "emergency",
                "self_heal_owner", "sync_window", "change_freeze");
    }

    @Test
    void noGuardIsSilentlySkippedOrInvented() {
        List<Guard> available = eight();
        available.add(new Custom("extra", Outcome.PASS, new ArrayList<>()));
        assertThatThrownBy(() -> SafetyChain.of(available, Kit.config().chain())).hasMessageContaining("extra")
                .hasMessageContaining("not in safety.chain");
        List<String> unknown = new ArrayList<>(Kit.config().chain());
        unknown.add("ghost");
        assertThatThrownBy(() -> SafetyChain.of(eight(), unknown)).hasMessageContaining("ghost");
    }
}
