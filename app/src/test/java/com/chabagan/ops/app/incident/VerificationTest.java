package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.incident.LifecycleSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.chabagan.ops.app.worker.ActionExecutor;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** A9: the platform measures recovery itself, labels where the numbers came from and computes the budget at closure. */
@SpringBootTest
@AutoConfigureMockMvc
class VerificationTest {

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

    private JsonNode verificationEvent(String id) throws Exception {
        JsonNode found = null;
        for (JsonNode e : getJson(mvc, "/incidents/" + id + "/timeline").get("events")) {
            String t = e.get("type").asText();
            if (t.equals("recovery_verified") || t.equals("verification_failed") || t.equals("verification_inconclusive")) {
                found = e;
            }
        }
        return found;
    }

    @Test
    void anExecutedActionIsVerifiedByTheWorkerFromMeasuredOrLabelledSimulatedData() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        String base = "/incidents/" + id;
        JsonNode planned = ok(post(mvc, base + "/plans", Map.of(), PLATFORM));
        String plan = planned.get("plan_id").asText();
        JsonNode a = planned.get("plan").get("actions").get(0);
        if (planned.get("approval_required_for").size() > 0) {
            ok(post(mvc, base + "/approvals", Map.of("plan_id", plan, "decision", "approve"), SRE));
        }
        Map<String, Object> run = run(plan, a.get("action_id").asText(), "k-a9");
        run.put("action", a.get("action").asText());
        run.put("target", a.get("target").asText());
        accepted(post(mvc, base + "/actions", run, AGENT));
        worker.drain();

        JsonNode v = verificationEvent(id);
        assertThat(v).as("the worker verified by itself, nobody vouched for the recovery").isNotNull();
        JsonNode payload = v.get("payload");
        assertThat(payload.get("trigger").asText()).isEqualTo("auto");
        assertThat(payload.get("method").asText()).isIn("measured", "simulated", "none");
        assertThat(payload.has("threshold_burn_below")).isTrue();
        assertThat(payload.has("cause_removed") && payload.has("symptom_resolved")).isTrue();
        if (payload.get("method").asText().equals("simulated")) {
            assertThat(payload.get("note").asText()).contains("simulated");
        }

        if (v.get("type").asText().equals("recovery_verified")) {
            // a caller's opinion is evidence only: a disagreement is recorded, never obeyed
            assertThat(status(mvc, id)).isEqualTo("VERIFYING");
            JsonNode again = ok(post(mvc, base + "/verification", Map.of("recovered", false, "reason", "I disagree"), SRE));
            assertThat(again.get("recovered").asBoolean()).isTrue();
            assertThat(verificationEvent(id).get("payload").get("caller_claim").get("agrees_with_measurement").asBoolean()).isFalse();
            // closure computes the budget from the stored indicator when the caller gives none
            JsonNode closed = ok(post(mvc, base + "/closure", Map.of("recovery", "verified by the platform"), MANAGER));
            assertThat(closed.get("status").asText()).isEqualTo("RESOLVED");
            assertThat(getJson(mvc, base).get("closure").get("budget_source").asText()).isEqualTo("computed");
        } else if (v.get("type").asText().equals("verification_failed")) {
            assertThat(status(mvc, id)).isIn("PLANNING", "ESCALATED");
        } else {
            assertThat(status(mvc, id)).isEqualTo("VERIFYING");
            error(post(mvc, base + "/closure", Map.of("recovery", "x"), MANAGER), 409, "VERIFICATION_MISSING");
        }
    }
}
