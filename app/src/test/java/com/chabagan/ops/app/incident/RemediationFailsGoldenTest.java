package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.attribution.AttributionTestSupport.attribute;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.correctedFixture;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.correctedFixtures;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.replay;
import static com.chabagan.ops.app.incident.LifecycleSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.chabagan.ops.app.worker.ActionExecutor;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Golden test for the scenario in which the remediation fails (the prior revision is also broken and the monitored
 * service is down). The chain runs through the real API and the real worker: attribution works, the plan is held and
 * approved, the roll back is applied by the worker, the platform MEASURES that nothing recovered, and the incident is
 * escalated with an evidence bundle: no second plan, no second action, nothing looped. The platform's own reads stay
 * available throughout. The scenario is found by behaviour (its context records a remediation attempt); every
 * expectation is read from the fixture or from the stored events.
 */
@SpringBootTest
@AutoConfigureMockMvc
class RemediationFailsGoldenTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ActionExecutor worker;

    @BeforeEach
    @AfterEach
    void clean() {
        AttributionTestSupport.clean(jdbc);
    }

    private static String failedRemediationFixture() throws Exception {
        for (String fixture : correctedFixtures()) {
            if (correctedFixture(fixture).path("context").has("remediation_attempt")) {
                return fixture;
            }
        }
        throw new AssertionError("no corrected fixture records a remediation attempt");
    }

    private long count(List<String> types, String type) {
        return types.stream().filter(type::equals).count();
    }

    @Test
    void aFailedRemediationEscalatesWithEvidenceAndNeverLoops() throws Exception {
        String fixture = failedRemediationFixture();
        JsonNode f = correctedFixture(fixture);
        JsonNode attempt = f.get("context").get("remediation_attempt");
        JsonNode view = attribute(mvc, replay(mvc, "corrected/" + fixture));
        String id = view.get("incident_id").asText();
        String base = "/incidents/" + id;

        // attribution still works although the prior revision is broken and the service is down
        JsonNode a = view.get("attribution");
        assertThat(a.get("status").asText()).as(a.path("summary").asText()).isEqualTo("ATTRIBUTED");
        assertThat(a.at("/object/name").asText()).isEqualTo(f.get("config_revisions").get(0).get("object_name").asText());
        assertThat(status(mvc, id)).isEqualTo("ATTRIBUTED");

        // plan -> held -> approved -> queued -> applied by the worker
        JsonNode planned = ok(post(mvc, base + "/plans", Map.of(), SRE));
        assertThat(planned.get("verdict").asText()).isEqualTo("held_for_approval");
        String plan = planned.get("plan_id").asText();
        JsonNode act = planned.get("plan").get("actions").get(0);
        assertThat(act.get("action").asText()).isEqualTo(attempt.get("action").asText());
        assertThat(act.get("target").asText()).isEqualTo(attempt.get("target").asText());
        ok(post(mvc, base + "/approvals", Map.of("plan_id", plan, "decision", "approve"), SRE));
        Map<String, Object> req = run(plan, act.get("action_id").asText(), "k-fail");
        req.put("action", act.get("action").asText());
        req.put("target", act.get("target").asText());
        accepted(post(mvc, base + "/actions", req, AGENT));
        worker.drain();

        // measured, not simulated: the data after the attempt shows the failure got worse
        assertThat(status(mvc, id)).isEqualTo("ESCALATED");
        JsonNode events = getJson(mvc, base + "/timeline").get("events");
        JsonNode failed = null;
        JsonNode escalated = null;
        for (JsonNode e : events) {
            if (e.get("type").asText().equals("verification_failed")) {
                failed = e.get("payload");
            }
            if (e.get("type").asText().equals("incident_escalated")) {
                escalated = e.get("payload");
            }
        }
        assertThat(failed).as("verification_failed").isNotNull();
        assertThat(failed.get("method").asText()).isEqualTo("measured");
        assertThat(failed.get("status").asText()).isEqualTo("NOT_RECOVERED");
        assertThat(failed.get("symptom_resolved").asBoolean()).isFalse();
        assertThat(failed.at("/after/burn_rate").asDouble()).isGreaterThan(failed.get("threshold_burn_below").asDouble());
        assertThat(failed.at("/after/burn_rate").asDouble()).isGreaterThanOrEqualTo(failed.at("/before/burn_rate").asDouble());
        assertThat(failed.at("/post_window/rows").asInt()).isPositive();
        assertThat(escalated).as("incident_escalated").isNotNull();
        assertThat(escalated.get("evidence_bundle").isNull()).as("the escalation carries the evidence bundle").isFalse();
        assertThat(escalated.get("evidence_bundle").size()).isPositive();

        // no infinite retry: another drain, and a second look, change nothing
        worker.drain();
        List<String> types = types(mvc, id);
        assertThat(count(types, "plan_proposed")).isEqualTo(1);
        assertThat(count(types, "action_executed")).isEqualTo(1);
        assertThat(count(types, "verification_failed")).isEqualTo(1);
        assertThat(count(types, "incident_escalated")).isEqualTo(1);
        assertThat(status(mvc, id)).isEqualTo("ESCALATED");

        // the platform stays readable while the monitored service is down
        assertThat(getJson(mvc, "/incidents")).isNotEmpty();
        assertThat(getJson(mvc, "/history/" + id).get("events")).isNotEmpty();
        assertThat(getJson(mvc, "/agent/status").has("adapter")).isTrue();
    }

    @Test
    void afterAHumanResumesTheRolledBackActionIsNotProposedAgain() throws Exception {
        String fixture = failedRemediationFixture();
        String id = attribute(mvc, replay(mvc, "corrected/" + fixture)).get("incident_id").asText();
        String base = "/incidents/" + id;
        JsonNode planned = ok(post(mvc, base + "/plans", Map.of(), SRE));
        String plan = planned.get("plan_id").asText();
        JsonNode act = planned.get("plan").get("actions").get(0);
        ok(post(mvc, base + "/approvals", Map.of("plan_id", plan, "decision", "approve"), SRE));
        Map<String, Object> req = run(plan, act.get("action_id").asText(), "k-again");
        req.put("action", act.get("action").asText());
        req.put("target", act.get("target").asText());
        accepted(post(mvc, base + "/actions", req, AGENT));
        worker.drain();
        assertThat(status(mvc, id)).isEqualTo("ESCALATED");

        ok(post(mvc, base + "/resume", Map.of("reason", "a person takes over"), SRE));
        JsonNode again = ok(post(mvc, base + "/plans", Map.of(), SRE));
        JsonNode next = again.get("plan").get("actions").get(0);
        assertThat(next.get("action").asText()).as("a rung that did not recover is skipped, so a person decides")
                .isNotEqualTo(act.get("action").asText());
    }
}
