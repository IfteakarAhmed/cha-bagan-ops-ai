package com.chabagan.ops.core.incident;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The incident rebuilt from events alone. */
class IncidentProjectionTest {

    private long n;
    private final List<Fact> facts = new ArrayList<>();

    private void add(String type, String actor, Map<String, Object> payload) {
        facts.add(new Fact(++n, type, actor, "r", Instant.parse("2026-01-01T00:00:00Z").plusSeconds(n), payload));
    }

    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            out.put((String) kv[i], kv[i + 1]);
        }
        return out;
    }

    private void move(String from, String to) {
        add(EventTypes.STATUS_CHANGED, "x", m("from", from, "to", to));
    }

    @Test
    void emptyStreamHasNoIncident() {
        assertThat(IncidentProjection.fold(List.of())).isEmpty();
        add(EventTypes.SEVERITY_CHANGED, "x", m("after", m("severity", "SEV-3")));
        assertThat(IncidentProjection.fold(facts)).isEmpty();
    }

    @Test
    void foldsStatusSeverityVerificationAndClosure() {
        add(EventTypes.INCIDENT_DETECTED, "system", m("incident_id", "I-1", "dataset_id", "d", "service", "svc"));
        move("DETECTED", "ATTRIBUTING");
        add(EventTypes.SEVERITY_CHANGED, "system", m("after", m("severity", "SEV-1", "severity_reason", "burn", "severity_set_by", "platform")));
        add(EventTypes.SEVERITY_CHANGED, "dana", m("after", m("severity", "SEV-2", "severity_reason", "scoped", "severity_set_by", "dana")));
        move("ATTRIBUTING", "VERIFYING");
        Snapshot s = IncidentProjection.fold(facts).orElseThrow();
        assertThat(s.status()).isEqualTo(IncidentStatus.VERIFYING);
        assertThat(s.incidentId()).isEqualTo("I-1");
        assertThat(s.datasetId()).isEqualTo("d");
        assertThat(s.service()).isEqualTo("svc");
        assertThat(s.openedBy()).isEqualTo("system");
        assertThat(s.severity()).isEqualTo("SEV-2");
        assertThat(s.severitySetBy()).isEqualTo("dana");
        assertThat(s.verified()).isFalse();

        add(EventTypes.RECOVERY_VERIFIED, "agent", m("recovered", true));
        assertThat(IncidentProjection.fold(facts).orElseThrow().verified()).isTrue();
        add(EventTypes.INCIDENT_RESOLVED, "sre", m("recovery", "rolled back"));
        move("VERIFYING", "RESOLVED");
        Snapshot done = IncidentProjection.fold(facts).orElseThrow();
        assertThat(done.status()).isEqualTo(IncidentStatus.RESOLVED);
        assertThat(done.closedAt()).isNotNull();
        assertThat(done.closure()).containsEntry("recovery", "rolled back");
        assertThat(done.lastEventId()).isEqualTo(facts.get(facts.size() - 1).id());

        move("RESOLVED", "ATTRIBUTING");   // reopen: closure kept, no longer closed, verification no longer counts
        Snapshot reopened = IncidentProjection.fold(facts).orElseThrow();
        assertThat(reopened.status()).isEqualTo(IncidentStatus.ATTRIBUTING);
        assertThat(reopened.closedAt()).isNull();
        assertThat(reopened.closure()).containsEntry("recovery", "rolled back");
        assertThat(reopened.verified()).isFalse();
    }

    @Test
    void aFailedVerificationAndHistoryOnlyEventsDoNotChangeStatus() {
        add(EventTypes.INCIDENT_DETECTED, "system", m("incident_id", "I-2", "dataset_id", "d", "service", "svc"));
        move("DETECTED", "VERIFYING");
        add(EventTypes.RECOVERY_VERIFIED, "agent", m("recovered", true));
        add(EventTypes.ACTION_REPLAYED, "agent", m());
        add(EventTypes.ACTION_REFUSED, "agent", m());
        assertThat(IncidentProjection.fold(facts).orElseThrow().status()).isEqualTo(IncidentStatus.VERIFYING);
        add(EventTypes.VERIFICATION_FAILED, "agent", m("recovered", false));
        move("VERIFYING", "PLANNING");
        Snapshot s = IncidentProjection.fold(facts).orElseThrow();
        assertThat(s.status()).isEqualTo(IncidentStatus.PLANNING);
        assertThat(s.verified()).isFalse();
        assertThat(s.verification()).containsEntry("recovered", false);
    }
}
