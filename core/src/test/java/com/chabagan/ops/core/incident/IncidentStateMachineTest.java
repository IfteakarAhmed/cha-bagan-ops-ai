package com.chabagan.ops.core.incident;

import static com.chabagan.ops.core.incident.IncidentStatus.*;
import static com.chabagan.ops.core.incident.Trigger.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The Section 9 lifecycle: the table below is the statement's transition list, nothing else is legal. */
class IncidentStateMachineTest {

    /** Statement Section 9 plus the one addition (RETURN_TO_REVIEW). */
    private static final Map<IncidentStatus, Map<Trigger, IncidentStatus>> LEGAL = new EnumMap<>(IncidentStatus.class);

    static {
        LEGAL.put(DETECTED, Map.of(START_ATTRIBUTION, ATTRIBUTING));
        LEGAL.put(ATTRIBUTING, Map.of(ATTRIBUTE, ATTRIBUTED, DECLINE, NEEDS_REVIEW));
        LEGAL.put(ATTRIBUTED, Map.of(BEGIN_PLANNING, PLANNING, RETURN_TO_REVIEW, NEEDS_REVIEW));
        LEGAL.put(NEEDS_REVIEW, Map.of(REVIEW_INPUT, ATTRIBUTING));
        LEGAL.put(PLANNING, Map.of(REQUEST_APPROVAL, AWAITING_APPROVAL, BEGIN_EXECUTION, EXECUTING, ESCALATE, ESCALATED));
        LEGAL.put(AWAITING_APPROVAL, Map.of(APPROVE, EXECUTING, REJECT, NEEDS_REVIEW));
        LEGAL.put(EXECUTING, Map.of(COMPLETE_EXECUTION, VERIFYING, ESCALATE, ESCALATED));
        LEGAL.put(VERIFYING, Map.of(CLOSE, RESOLVED, NOT_RECOVERED, PLANNING, ESCALATE, ESCALATED));
        LEGAL.put(RESOLVED, Map.of(REOPEN, ATTRIBUTING));
        LEGAL.put(ESCALATED, Map.of(RESUME, PLANNING));
    }

    @Test
    void everyStatusHasAStateAndTheTableCoversAllOfThem() {
        assertThat(LEGAL.keySet()).containsExactlyInAnyOrder(IncidentStatus.values());
        for (IncidentStatus s : IncidentStatus.values()) {
            assertThat(Incident.of(s, false).status()).isEqualTo(s);
        }
    }

    @Test
    void everyLegalTransitionLeadsWhereTheStatementSays() {
        for (var from : LEGAL.entrySet()) {
            for (var t : from.getValue().entrySet()) {
                Incident i = Incident.of(from.getKey(), true);   // verified, so closing is not blocked by the guard
                Transition done = i.apply(t.getKey());
                assertThat(done).isEqualTo(new Transition(from.getKey(), t.getValue(), t.getKey()));
                assertThat(i.status()).isEqualTo(t.getValue());
            }
        }
    }

    @Test
    void everyOtherPairIsRefusedAndLeavesTheStatusAlone() {
        int refused = 0;
        for (IncidentStatus from : IncidentStatus.values()) {
            for (Trigger t : Trigger.values()) {
                if (LEGAL.get(from).containsKey(t)) {
                    continue;
                }
                Incident i = Incident.of(from, true);
                assertThatThrownBy(() -> i.apply(t)).as(from + " + " + t).isInstanceOf(IllegalTransitionException.class)
                        .satisfies(e -> {
                            IllegalTransitionException x = (IllegalTransitionException) e;
                            assertThat(x.current()).isEqualTo(from);
                            assertThat(x.attempted()).isEqualTo(t);
                            assertThat(x.allowed()).isEqualTo(LEGAL.get(from).keySet());
                        });
                assertThat(i.status()).isEqualTo(from);
                refused++;
            }
        }
        assertThat(refused).isEqualTo(IncidentStatus.values().length * Trigger.values().length
                - LEGAL.values().stream().mapToInt(Map::size).sum());
    }

    @Test
    void resolvedIsReachedOnlyFromVerifyingAndOnlyWithAVerification() {
        for (IncidentStatus from : IncidentStatus.values()) {
            for (Trigger t : Trigger.values()) {
                if (LEGAL.get(from).get(t) == RESOLVED) {
                    assertThat(from).isEqualTo(VERIFYING);
                    assertThat(t).isEqualTo(CLOSE);
                }
            }
        }
        Incident noVerification = Incident.of(VERIFYING, false);
        assertThatThrownBy(() -> noVerification.apply(CLOSE)).isInstanceOf(VerificationMissingException.class);
        assertThat(noVerification.status()).isEqualTo(VERIFYING);
        // with no verification the refusal is the verification one in every status, never a silent pass
        for (IncidentStatus s : IncidentStatus.values()) {
            assertThatThrownBy(() -> Incident.of(s, false).apply(CLOSE)).isInstanceOf(VerificationMissingException.class);
        }
        assertThat(Incident.of(VERIFYING, true).apply(CLOSE).to()).isEqualTo(RESOLVED);
    }

    @Test
    void aVerificationBelongsToOneAttempt() {
        Incident i = Incident.of(VERIFYING, true);
        i.apply(NOT_RECOVERED);                       // back to PLANNING: the old verification no longer counts
        assertThat(i.verified()).isFalse();
        Incident resolved = Incident.of(VERIFYING, true);
        resolved.apply(CLOSE);
        assertThat(resolved.verified()).isTrue();     // kept while RESOLVED, so the closure can still be explained
        resolved.apply(REOPEN);
        assertThat(resolved.verified()).isFalse();
    }

    @Test
    void attributionRoutesStopAtTheOutcomeAndRefuseAnythingLater() {
        assertThat(Incident.routeToAttributionOutcome(DETECTED, ATTRIBUTED)).contains(List.of(START_ATTRIBUTION, ATTRIBUTE));
        assertThat(Incident.routeToAttributionOutcome(DETECTED, NEEDS_REVIEW)).contains(List.of(START_ATTRIBUTION, DECLINE));
        assertThat(Incident.routeToAttributionOutcome(NEEDS_REVIEW, ATTRIBUTED)).contains(List.of(REVIEW_INPUT, ATTRIBUTE));
        assertThat(Incident.routeToAttributionOutcome(ATTRIBUTED, NEEDS_REVIEW)).contains(List.of(RETURN_TO_REVIEW));
        assertThat(Incident.routeToAttributionOutcome(ATTRIBUTED, ATTRIBUTED)).contains(List.of());
        assertThat(Incident.routeToAttributionOutcome(NEEDS_REVIEW, NEEDS_REVIEW)).contains(List.of());
        for (IncidentStatus later : Set.of(PLANNING, AWAITING_APPROVAL, EXECUTING, VERIFYING, RESOLVED, ESCALATED)) {
            assertThat(Incident.routeToAttributionOutcome(later, ATTRIBUTED)).isEqualTo(Optional.empty());
            assertThat(Incident.routeToAttributionOutcome(later, NEEDS_REVIEW)).isEqualTo(Optional.empty());
        }
        // every route is itself a legal walk
        for (IncidentStatus from : EnumSet.of(DETECTED, ATTRIBUTING, NEEDS_REVIEW, ATTRIBUTED)) {
            for (IncidentStatus outcome : List.of(ATTRIBUTED, NEEDS_REVIEW)) {
                Incident i = Incident.of(from, false);
                Incident.routeToAttributionOutcome(from, outcome).orElseThrow().forEach(i::apply);
                assertThat(i.status()).isEqualTo(outcome);
            }
        }
    }
}
