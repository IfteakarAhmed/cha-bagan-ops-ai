package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.incident.LifecycleSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * One test per error code and the Section 12 validation order: fields, identifiers, idempotency, authorisation and
 * approval, state. Every body is {error, message, detail}.
 */
@SpringBootTest(properties = {"ops.agent.path=src/test/resources/gate/agent-open.yaml",
        "ops.safety.path=src/test/resources/gate/safety-open.yaml",
        "ops.verification.path=src/test/resources/gate/verification-sim.yaml", "ops.verification.auto=false"})
@AutoConfigureMockMvc
class ApiErrorsTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    com.chabagan.ops.app.worker.ActionExecutor worker;

    @BeforeEach
    @AfterEach
    void clean() {
        AttributionTestSupport.clean(jdbc);
    }

    @Test
    void invalidInputIs400AndNamesTheField() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        String base = "/incidents/" + id;
        JsonNode e = error(post(mvc, base + "/plans", Map.of("plan_id", 7), SRE), 400, "INVALID_INPUT");   // an empty body is a ladder plan (A7)
        assertThat(e.get("detail").get("field").asText()).isEqualTo("plan_id");
        error(post(mvc, base + "/plans", plan("P-1"), SRE), 400, "INVALID_INPUT");          // empty actions
        error(post(mvc, base + "/plans", plan("P-1", Map.of("action_id", "A")), SRE), 400, "INVALID_INPUT");
        Map<String, Object> notBool = action("A-1", true);
        notBool.put("requires_approval", "yes");
        assertThat(error(post(mvc, base + "/plans", plan("P-1", notBool), SRE), 400, "INVALID_INPUT").get("detail").get("field")
                .asText()).isEqualTo("requires_approval");
        error(post(mvc, base + "/actions", Map.of("plan_id", "P"), SRE), 400, "INVALID_INPUT");
        error(post(mvc, base + "/closure", Map.of("recovery", "x", "budget_consumed_percent", -1), SRE), 400, "INVALID_INPUT");
        error(post(mvc, base + "/verification", Map.of("recovered", "yes"), SRE), 400, "INVALID_INPUT");   // evidence only, but typed
        error(post(mvc, base + "/approvals", Map.of("plan_id", "P", "decision", "escalate"), SRE), 400, "INVALID_INPUT");
        // not JSON, and not an object
        error(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(base + "/plans").contentType(MediaType.APPLICATION_JSON).content("not json")
                .header("X-Role", "sre_oncall")).andReturn(), 400, "INVALID_INPUT");
        error(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(base + "/plans").contentType(MediaType.APPLICATION_JSON).content("[]")
                .header("X-Actor", "t").header("X-Role", "sre_oncall")).andReturn(), 400, "INVALID_INPUT");
        // no actor at all
        error(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(base + "/escalation").contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"x\"}")
                .header("X-Role", "sre_oncall")).andReturn(), 400, "INVALID_INPUT");
    }

    @Test
    void unprocessableInputIs422() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        String base = "/incidents/" + id;
        ok(post(mvc, base + "/plans", plan("P-1", action("A-1", false), action("A-2", false)), SRE));
        error(post(mvc, base + "/plans", plan("P-1", action("A-9", false)), SRE), 422, "INVALID_INPUT");   // plan id reused
        Map<String, Object> wrong = run("P-1", "A-1", "k-1");
        wrong.put("target", "another/object");
        error(post(mvc, base + "/actions", wrong, SRE), 422, "INVALID_INPUT");                              // differs from plan
        accepted(post(mvc, base + "/actions", run("P-1", "A-1", "k-1"), SRE));
        JsonNode conflict = error(post(mvc, base + "/actions", run("P-1", "A-2", "k-1"), SRE), 422, "INVALID_INPUT");  // key reused elsewhere
        assertThat(conflict.get("detail").get("kind").asText()).isEqualTo("idempotency_key_conflict");
        assertThat(conflict.get("detail").get("used_for").get("action_id").asText()).isEqualTo("A-1");
        Map<String, Object> twice = plan("P-2", action("A-5", false), action("A-5", false));
        error(post(mvc, base + "/plans", twice, SRE), 400, "INVALID_INPUT");
    }

    @Test
    void unknownReferencesAre404AndNeverSubstituted() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        String base = "/incidents/" + id;
        JsonNode e = error(post(mvc, base + "-nope/plans", plan("P-1", action("A-1", false)), SRE), 404, "UNKNOWN_REFERENCE");
        assertThat(e.get("detail").get("incident_id").asText()).isEqualTo(id + "-nope");
        error(post(mvc, base + "/approvals", Map.of("plan_id", "P-404", "decision", "approve"), SRE), 404, "UNKNOWN_REFERENCE");
        ok(post(mvc, base + "/plans", plan("P-1", action("A-1", true)), SRE));
        error(post(mvc, base + "/approvals", Map.of("plan_id", "P-1", "action_id", "A-404", "decision", "approve"), SRE), 404,
                "UNKNOWN_REFERENCE");
        error(post(mvc, base + "/actions", run("P-1", "A-404", "k"), SRE), 404, "UNKNOWN_REFERENCE");
        error(post(mvc, base + "/actions", run("P-404", "A-1", "k"), SRE), 404, "UNKNOWN_REFERENCE");
        error(mvc.perform(get("/incidents/" + id + "-nope")).andReturn(), 404, "UNKNOWN_REFERENCE");
        error(mvc.perform(get("/incidents/" + id + "-nope/timeline")).andReturn(), 404, "UNKNOWN_REFERENCE");
        error(mvc.perform(get("/history/nothing-here")).andReturn(), 404, "UNKNOWN_REFERENCE");
        // a look-alike id is a different id
        error(post(mvc, base.replace("INC-", "INC-0") + "/closure", Map.of("recovery", "x", "budget_consumed_percent", 1), SRE), 404,
                "UNKNOWN_REFERENCE");
    }

    @Test
    void aWrongRoleIs403NamesThePermissionAndWhoHoldsIt() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        String base = "/incidents/" + id;
        Map<String, Object> close = Map.of("recovery", "x", "budget_consumed_percent", 1);
        JsonNode none = error(post(mvc, base + "/closure", close, null), 403, "FORBIDDEN_ROLE");
        assertThat(none.get("detail").get("permission").asText()).isEqualTo("close");
        assertThat(none.get("detail").get("role_known").asBoolean()).isFalse();
        JsonNode unknown = error(post(mvc, base + "/closure", close, "root"), 403, "FORBIDDEN_ROLE");
        assertThat(unknown.get("detail").get("presented_role").asText()).isEqualTo("root");
        JsonNode agent = error(post(mvc, base + "/closure", close, AGENT), 403, "FORBIDDEN_ROLE");
        assertThat(agent.get("detail").get("roles_with_permission").toString()).contains("sre_oncall", "eng_manager")
                .doesNotContain("auto_agent");
        assertThat(agent.get("message").asText()).contains("sre_oncall");
        error(post(mvc, base + "/plans", plan("P-1", action("A-1", false)), "Service owner"), 403, "FORBIDDEN_ROLE");
        error(post(mvc, base + "/escalation", Map.of("reason", "x"), "Engineering manager"), 403, "FORBIDDEN_ROLE");
        // authorisation is checked before state: the incident cannot be closed from here, but the caller may not either
        error(post(mvc, base + "/closure", close, AGENT), 403, "FORBIDDEN_ROLE");
        // nothing was recorded for a 403
        assertThat(types(mvc, id)).doesNotContain("action_refused");
        // reads need no role
        assertThat(getJson(mvc, base).get("incident_id").asText()).isEqualTo(id);
    }

    @Test
    void validationRunsInTheStatedOrder() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        // 1 fields beat 2 identifiers: bad body on an unknown incident is a 400
        error(post(mvc, "/incidents/" + id + "-nope/plans", Map.of("actions", List.of()), null), 400, "INVALID_INPUT");
        // 2 identifiers beat 4 authorisation: unknown incident with no role is a 404
        error(post(mvc, "/incidents/" + id + "-nope/closure", Map.of("recovery", "x", "budget_consumed_percent", 1), null), 404,
                "UNKNOWN_REFERENCE");
        // 4 authorisation beats 5 state: wrong role in the wrong state is a 403
        error(post(mvc, "/incidents/" + id + "/verification", Map.of("recovered", true), "Service owner"), 403, "FORBIDDEN_ROLE");
        // 3 idempotency beats 4 authorisation and 5 state: a replay is answered even by a caller who may no longer act
        String base = "/incidents/" + id;
        ok(post(mvc, base + "/plans", plan("P-1", withAction(action("A-1", false), "circuit_break")), SRE));
        accepted(post(mvc, base + "/actions", withAction(run("P-1", "A-1", "k-1"), "circuit_break"), AGENT));
        worker.drain();
        assertThat(status(mvc, id)).isEqualTo("VERIFYING");
        JsonNode replay = ok(post(mvc, base + "/actions", withAction(run("P-1", "A-1", "k-1"), "circuit_break"), "Service owner"));
        assertThat(replay.get("replayed").asBoolean()).isTrue();
        assertThat(replay.get("outcome").get("result").asText()).isEqualTo("applied");
        // 4 approval beats 5 state: an unapproved action on a plan awaiting approval is APPROVAL_MISSING, not INVALID_TRANSITION
        ok(post(mvc, base + "/verification", Map.of("recovered", true, "reason", "claimed; the measurement decides"), SRE));   // measured: not recovered -> PLANNING
        ok(post(mvc, base + "/plans", plan("P-2", action("A-2", true)), SRE));
        error(post(mvc, base + "/actions", run("P-2", "A-2", "k-2"), AGENT), 409, "APPROVAL_MISSING");
    }

    @Test
    void approvalIsPerAction() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        String base = "/incidents/" + id;
        ok(post(mvc, base + "/plans", plan("P-1", action("A-1", true), action("A-2", true), action("A-3", false)), SRE));
        assertThat(status(mvc, id)).isEqualTo("AWAITING_APPROVAL");
        JsonNode part = ok(post(mvc, base + "/approvals", Map.of("plan_id", "P-1", "action_id", "A-1", "decision", "approve"), SRE));
        assertThat(part.get("status").asText()).isEqualTo("AWAITING_APPROVAL");   // A-2 still needs one
        error(post(mvc, base + "/actions", run("P-1", "A-2", "k-2"), AGENT), 409, "APPROVAL_MISSING");
        JsonNode all = ok(post(mvc, base + "/approvals", Map.of("plan_id", "P-1", "action_id", "A-2", "decision", "approve"),
                PLATFORM));
        assertThat(all.get("status").asText()).isEqualTo("EXECUTING");
        accepted(post(mvc, base + "/actions", run("P-1", "A-1", "k-1"), AGENT));
        worker.drain();
        assertThat(status(mvc, id)).isEqualTo("EXECUTING");                       // two actions of the plan still to run
        accepted(post(mvc, base + "/actions", run("P-1", "A-2", "k-2"), AGENT));
        accepted(post(mvc, base + "/actions", run("P-1", "A-3", "k-3"), AGENT));
        worker.drain();
        assertThat(status(mvc, id)).isEqualTo("VERIFYING");

    }

    @Test
    void aRejectionNeedsAReasonAndSendsTheIncidentToReview() throws Exception {
        String other = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        ok(post(mvc, "/incidents/" + other + "/plans", plan("P-9", action("A-9", true)), SRE));
        error(post(mvc, "/incidents/" + other + "/approvals", Map.of("plan_id", "P-9", "decision", "reject"), SRE), 400,
                "INVALID_INPUT");
        JsonNode rejected = ok(post(mvc, "/incidents/" + other + "/approvals",
                Map.of("plan_id", "P-9", "decision", "reject", "reason", "wrong object"), SRE));
        assertThat(rejected.get("status").asText()).isEqualTo("NEEDS_REVIEW");
        assertThat(walk(mvc, other)).endsWith("PLANNING>AWAITING_APPROVAL", "AWAITING_APPROVAL>NEEDS_REVIEW");
        // an approval outside AWAITING_APPROVAL is an invalid transition
        error(post(mvc, "/incidents/" + other + "/approvals", Map.of("plan_id", "P-9", "decision", "approve"), SRE), 409,
                "INVALID_TRANSITION");
    }

    @Test
    void theThreeConflictsAreThreeDifferentCodes() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        String base = "/incidents/" + id;
        ok(post(mvc, base + "/plans", plan("P-1", action("A-1", true)), SRE));
        String approval = error(post(mvc, base + "/actions", run("P-1", "A-1", "k"), AGENT), 409, "APPROVAL_MISSING").get("error").asText();
        String transition = error(post(mvc, base + "/verification", Map.of("recovered", true), SRE), 409, "INVALID_TRANSITION")
                .get("error").asText();
        ok(post(mvc, base + "/approvals", Map.of("plan_id", "P-1", "decision", "approve"), SRE));
        accepted(post(mvc, base + "/actions", run("P-1", "A-1", "k"), AGENT));
        worker.drain();
        String verification = error(post(mvc, base + "/closure", Map.of("recovery", "x", "budget_consumed_percent", 1), SRE), 409,
                "VERIFICATION_MISSING").get("error").asText();
        assertThat(List.of(approval, transition, verification)).doesNotHaveDuplicates();
    }

    @Test
    void theEventStoreAllowsOneEffectPerIdempotencyKeyButKeepsEveryReplay() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        String stream = "incident:" + id;
        String insert = "INSERT INTO events (stream_id, stream_type, seq, type, payload, actor, role, at, idempotency_key) "
                + "VALUES (?, 'incident', ?, ?, '{}'::jsonb, 'a', 'r', now(), 'same-key')";
        long seq = jdbc.queryForObject("SELECT max(seq) FROM events WHERE stream_id = ?", Long.class, stream);
        jdbc.update(insert, stream, seq + 1, "action_executed");
        jdbc.update(insert, stream, seq + 2, "action_replayed");
        jdbc.update(insert, stream, seq + 3, "action_refused");
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DuplicateKeyException.class,
                () -> jdbc.update(insert, stream, seq + 4, "action_executed"));
        // the incident id column follows the stream id
        assertThat(jdbc.queryForObject("SELECT incident_id FROM events WHERE stream_id = ? AND seq = ?", String.class, stream, seq + 1))
                .isEqualTo(id);
        assertThat(new LinkedHashMap<>(jdbc.queryForMap("SELECT count(*) AS n FROM events WHERE incident_id = ?", id)).get("n"))
                .isNotNull();
    }

    @Test
    void theApiIsDescribedByOpenApi() throws Exception {
        JsonNode doc = getJson(mvc, "/v3/api-docs");
        for (String path : List.of("/incidents", "/incidents/{id}", "/incidents/{id}/timeline", "/incidents/{id}/plans",
                "/incidents/{id}/approvals", "/incidents/{id}/actions", "/incidents/{id}/verification",
                "/incidents/{id}/closure", "/incidents/{id}/escalation", "/incidents/{id}/resume", "/incidents/{id}/reopen",
                "/incidents/{id}/attribution", "/history/{entityId}", "/admin/reset")) {
            assertThat(doc.get("paths").has(path)).as(path).isTrue();
        }
    }
}
