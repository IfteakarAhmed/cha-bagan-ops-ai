package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.attribution.AttributionTestSupport.MAPPER;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.json;
import static com.chabagan.ops.app.incident.LifecycleSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.app.store.IncidentRepository;
import com.chabagan.ops.core.incident.Snapshot;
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
import org.springframework.test.web.servlet.MvcResult;

/** The incident lifecycle through the API, with the events it leaves behind. Needs the compose database. */
@SpringBootTest(properties = {"ops.agent.path=src/test/resources/gate/agent-open.yaml",
        "ops.safety.path=src/test/resources/gate/safety-open.yaml",
        "ops.verification.path=src/test/resources/gate/verification-sim.yaml", "ops.verification.auto=false"})
@AutoConfigureMockMvc
class IncidentLifecycleApiTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    com.chabagan.ops.app.worker.ActionExecutor worker;
    @Autowired
    IncidentProjector projector;
    @Autowired
    IncidentRepository incidents;

    @BeforeEach
    @AfterEach
    void clean() {
        AttributionTestSupport.clean(jdbc);
    }

    /** The stored row equals the incident rebuilt from its events alone. */
    private void assertRowIsTheFold(String id) {
        Snapshot fold = projector.rebuild(id).orElseThrow();
        IncidentRepository.Incident row = incidents.find(id).orElseThrow();
        assertThat(row.status()).isEqualTo(fold.status().name());
        assertThat(row.severity()).isEqualTo(fold.severity());
        assertThat(row.severityReason()).isEqualTo(fold.severityReason());
        assertThat(row.severitySetBy()).isEqualTo(fold.severitySetBy());
        assertThat(row.openedAt()).isEqualTo(fold.openedAt());
        assertThat(row.openedBy()).isEqualTo(fold.openedBy());
        assertThat(row.updatedAt()).isEqualTo(fold.updatedAt());
        assertThat(row.closedAt()).isEqualTo(fold.closedAt());
        assertThat(row.lastEventId()).isEqualTo(fold.lastEventId());
        assertThat(row.datasetId()).isEqualTo(fold.datasetId());
        assertThat(row.service()).isEqualTo(fold.service());
    }

    @Test
    void attributionMovesDetectedThroughAttributingToAttributedWithAnEventForEachStep() throws Exception {
        Opened o = open(mvc, jdbc, "ATTRIBUTED");
        assertThat(walk(mvc, o.incidentId())).containsExactly("DETECTED>ATTRIBUTING", "ATTRIBUTING>ATTRIBUTED");
        assertThat(types(mvc, o.incidentId())).startsWith("incident_detected", "status_changed", "cause_attributed",
                "status_changed");
        assertThat(status(mvc, o.incidentId())).isEqualTo("ATTRIBUTED");
        assertRowIsTheFold(o.incidentId());
    }

    @Test
    void aDeclinedAttributionEndsInNeedsReviewAndAHumanCorrectionRoutesThroughAttributing() throws Exception {
        Opened o = open(mvc, jdbc, "DECLINED");
        assertThat(walk(mvc, o.incidentId())).containsExactly("DETECTED>ATTRIBUTING", "ATTRIBUTING>NEEDS_REVIEW");
        assertThat(status(mvc, o.incidentId())).isEqualTo("NEEDS_REVIEW");
        // a reviewer names a cause from the stored revisions
        Map<String, Object> rev = jdbc.queryForMap("SELECT object_kind, object_name, field, commit_sha FROM config_revisions "
                + "WHERE dataset_id = ? ORDER BY committed_at DESC LIMIT 1", o.datasetId());
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("decision", "correct");
        body.put("object_kind", rev.get("object_kind"));
        body.put("object_name", rev.get("object_name"));
        body.put("field", rev.get("field"));
        body.put("change_event", rev.get("commit_sha"));
        body.put("reason", "the reviewer chose this revision");
        ok(post(mvc, "/incidents/" + o.incidentId() + "/attribution", body, SRE));
        assertThat(walk(mvc, o.incidentId())).containsExactly("DETECTED>ATTRIBUTING", "ATTRIBUTING>NEEDS_REVIEW",
                "NEEDS_REVIEW>ATTRIBUTING", "ATTRIBUTING>ATTRIBUTED");
        assertRowIsTheFold(o.incidentId());
    }

    @Test
    void theForwardPathToResolvedNeedsApprovalVerificationAndAHumanClosure() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        String base = "/incidents/" + id;

        // plan with one action that needs approval -> AWAITING_APPROVAL
        JsonNode planned = ok(post(mvc, base + "/plans", plan("P-1", action("A-1", true)), AGENT));
        assertThat(planned.get("status").asText()).isEqualTo("AWAITING_APPROVAL");
        assertThat(planned.get("approver_roles").toString()).contains("sre_oncall", "platform_engineer")
                .doesNotContain("auto_agent");

        // executing it without approval: 409 APPROVAL_MISSING, state kept, refusal recorded
        JsonNode refused = error(post(mvc, base + "/actions", run("P-1", "A-1", "k-1"), AGENT), 409, "APPROVAL_MISSING");
        assertThat(refused.get("detail").get("approver_roles").toString()).contains("sre_oncall");
        assertThat(refused.get("detail").get("current_status").asText()).isEqualTo("AWAITING_APPROVAL");
        assertThat(types(mvc, id)).contains("action_refused");
        assertThat(status(mvc, id)).isEqualTo("AWAITING_APPROVAL");

        // the agent may not approve; a person may
        error(post(mvc, base + "/approvals", Map.of("plan_id", "P-1", "decision", "approve"), AGENT), 403, "FORBIDDEN_ROLE");
        JsonNode approved = ok(post(mvc, base + "/approvals", Map.of("plan_id", "P-1", "decision", "approve"), SRE));
        assertThat(approved.get("status").asText()).isEqualTo("EXECUTING");

        // execute: accepted and queued, nothing applied in the request; the worker then runs the only action of the plan
        JsonNode executed = accepted(post(mvc, base + "/actions", run("P-1", "A-1", "k-1"), AGENT));
        assertThat(executed.get("replayed").asBoolean()).isFalse();
        assertThat(executed.get("action_status").asText()).isEqualTo("QUEUED");
        assertThat(executed.get("status").asText()).isEqualTo("EXECUTING");
        assertThat(types(mvc, id)).contains("action_requested").doesNotContain("action_executed");
        worker.drain();
        assertThat(status(mvc, id)).isEqualTo("VERIFYING");

        // the same key again, now that the incident has moved on: 200 with the original outcome, recorded, applied once
        JsonNode replay = ok(post(mvc, base + "/actions", run("P-1", "A-1", "k-1"), AGENT));
        assertThat(replay.get("replayed").asBoolean()).isTrue();
        assertThat(replay.get("action_status").asText()).isEqualTo("EXECUTED");
        assertThat(replay.get("outcome").get("result").asText()).isEqualTo("applied");
        assertThat(replay.get("original_event").get("id").asLong()).isEqualTo(executed.get("event").get("id").asLong());
        assertThat(replay.get("final_event").get("type").asText()).isEqualTo("action_executed");
        assertThat(types(mvc, id).stream().filter("action_requested"::equals).count()).isEqualTo(1);
        assertThat(types(mvc, id).stream().filter("action_executed"::equals).count()).isEqualTo(1);
        assertThat(types(mvc, id).stream().filter("action_replayed"::equals).count()).isEqualTo(1);

        // closing now: VERIFYING, but nothing verified. 409 VERIFICATION_MISSING, recorded, still VERIFYING
        JsonNode noVerification = error(post(mvc, base + "/closure", Map.of("recovery", "rolled back",
                "budget_consumed_percent", 7.2), MANAGER), 409, "VERIFICATION_MISSING");
        assertThat(noVerification.get("detail").get("current_status").asText()).isEqualTo("VERIFYING");
        assertThat(status(mvc, id)).isEqualTo("VERIFYING");
        assertThat(types(mvc, id).stream().filter("action_refused"::equals).count()).isEqualTo(2);

        // verify, then the agent still cannot close; a manager can
        ok(post(mvc, base + "/verification", Map.of("recovered", true, "reason", "indicator back under target"), AGENT));
        assertThat(status(mvc, id)).isEqualTo("VERIFYING");   // recovery verified is not a closure
        error(post(mvc, base + "/closure", Map.of("recovery", "rolled back", "budget_consumed_percent", 7.2), AGENT), 403,
                "FORBIDDEN_ROLE");
        JsonNode closed = ok(post(mvc, base + "/closure", Map.of("recovery", "rolled back", "budget_consumed_percent", 7.2),
                MANAGER));
        assertThat(closed.get("status").asText()).isEqualTo("RESOLVED");

        JsonNode detail = getJson(mvc, base);
        assertThat(detail.get("closure").get("budget_consumed_percent").asDouble()).isEqualTo(7.2);
        assertThat(detail.get("closed_at").isNull()).isFalse();
        assertThat(walk(mvc, id)).containsExactly("DETECTED>ATTRIBUTING", "ATTRIBUTING>ATTRIBUTED", "ATTRIBUTED>PLANNING",
                "PLANNING>AWAITING_APPROVAL", "AWAITING_APPROVAL>EXECUTING", "EXECUTING>VERIFYING", "VERIFYING>RESOLVED");
        assertThat(types(mvc, id)).contains("plan_proposed", "approval_requested", "approval_decided", "action_executed",
                "recovery_verified", "incident_resolved");
        // every event names who did it and in which role
        for (JsonNode e : getJson(mvc, base + "/timeline").get("events")) {
            assertThat(e.get("actor").asText()).isNotBlank();
            assertThat(e.get("role").asText()).isNotBlank();
            assertThat(e.get("at").asText()).isNotBlank();
        }
        assertRowIsTheFold(id);
    }

    @Test
    void theReturnPathsKeepTheirReasonsAndTheOriginalClosure() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        String base = "/incidents/" + id;
        ok(post(mvc, base + "/plans", plan("P-1", withAction(action("A-1", false), "circuit_break")), PLATFORM));
        assertThat(status(mvc, id)).isEqualTo("PLANNING");   // nothing needs approval: stays in PLANNING until acted on
        accepted(post(mvc, base + "/actions", withAction(run("P-1", "A-1", "k-1"), "circuit_break"), AGENT));
        worker.drain();
        assertThat(status(mvc, id)).isEqualTo("VERIFYING");

        // the indicator did not recover: back to PLANNING with the reason recorded
        JsonNode failed = ok(post(mvc, base + "/verification", Map.of("recovered", true, "reason", "a person says so; the measurement says otherwise"), AGENT));
        assertThat(failed.get("status").asText()).isEqualTo("PLANNING");
        assertThat(types(mvc, id)).contains("verification_failed");

        // the platform cannot proceed: escalate; a human resumes and the escalating reason is preserved
        ok(post(mvc, base + "/escalation", Map.of("reason", "second fix would fight the controller"), AGENT));
        assertThat(status(mvc, id)).isEqualTo("ESCALATED");
        JsonNode resumed = ok(post(mvc, base + "/resume", Map.of("reason", "I own it now"), PLATFORM));
        assertThat(resumed.get("status").asText()).isEqualTo("PLANNING");
        JsonNode resumeEvent = null;
        for (JsonNode e : getJson(mvc, base + "/timeline").get("events")) {
            if (e.get("type").asText().equals("incident_resumed")) {
                resumeEvent = e;
            }
        }
        assertThat(resumeEvent.get("payload").get("escalated_reason").asText()).isEqualTo("second fix would fight the controller");

        // a second attempt works and a human closes it
        ok(post(mvc, base + "/plans", plan("P-2", action("A-2", false)), PLATFORM));
        accepted(post(mvc, base + "/actions", run("P-2", "A-2", "k-2"), AGENT));
        worker.drain();
        ok(post(mvc, base + "/verification", Map.of("recovered", true), SRE));
        ok(post(mvc, base + "/closure", Map.of("recovery", "second attempt held", "budget_consumed_percent", 3), SRE));
        assertThat(status(mvc, id)).isEqualTo("RESOLVED");

        // evidence the recovery never worked: reopen. The original closure stays, with the reason for reopening.
        ok(post(mvc, base + "/reopen", Map.of("reason", "errors came back after an hour"), SRE));
        JsonNode detail = getJson(mvc, base);
        assertThat(detail.get("status").asText()).isEqualTo("ATTRIBUTING");
        assertThat(detail.get("closed_at").isNull()).isTrue();
        assertThat(detail.get("closure").get("recovery").asText()).isEqualTo("second attempt held");
        assertThat(types(mvc, id)).contains("incident_reopened", "incident_resolved");
        assertThat(walk(mvc, id)).endsWith("VERIFYING>RESOLVED", "RESOLVED>ATTRIBUTING");
        assertRowIsTheFold(id);
    }

    @Test
    void anInvalidTransitionIsRefusedNamesTheStatusAndIsRecorded() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        String base = "/incidents/" + id;
        int before = types(mvc, id).size();
        JsonNode e = error(post(mvc, base + "/verification", Map.of("recovered", true), SRE), 409, "INVALID_TRANSITION");
        assertThat(e.get("detail").get("current_status").asText()).isEqualTo("ATTRIBUTED");
        assertThat(e.get("detail").get("prior_state_retained").asBoolean()).isTrue();
        assertThat(e.get("message").asText()).contains("ATTRIBUTED");
        // a different transition problem has a different shape: closing with nothing verified is VERIFICATION_MISSING
        error(post(mvc, base + "/closure", Map.of("recovery", "x", "budget_consumed_percent", 1), SRE), 409, "VERIFICATION_MISSING");
        error(post(mvc, base + "/resume", Map.of("reason", "x"), SRE), 409, "INVALID_TRANSITION");
        error(post(mvc, base + "/reopen", Map.of("reason", "x"), SRE), 409, "INVALID_TRANSITION");
        error(post(mvc, base + "/escalation", Map.of("reason", "x"), SRE), 409, "INVALID_TRANSITION");
        assertThat(status(mvc, id)).isEqualTo("ATTRIBUTED");
        List<String> after = types(mvc, id);
        assertThat(after.size()).isEqualTo(before + 5);
        assertThat(after.subList(before, after.size())).containsOnly("action_refused");
    }

    @Test
    void patchCanSendAnAttributedIncidentBackToReviewAndOnlyThat() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        String base = "/incidents/" + id;
        error(send(mvc, "PATCH", base, Map.of("status", "NEEDS_REVIEW", "reason", "not convinced"), MANAGER), 403, "FORBIDDEN_ROLE");
        error(send(mvc, "PATCH", base, Map.of("status", "RESOLVED", "reason", "x"), SRE), 400, "INVALID_INPUT");
        JsonNode r = ok(send(mvc, "PATCH", base, Map.of("status", "NEEDS_REVIEW", "reason", "not convinced"), SRE));
        assertThat(r.get("status").asText()).isEqualTo("NEEDS_REVIEW");
        assertThat(walk(mvc, id)).endsWith("ATTRIBUTED>NEEDS_REVIEW");
        error(send(mvc, "PATCH", base, Map.of("status", "NEEDS_REVIEW", "reason", "again"), SRE), 409, "INVALID_TRANSITION");
        // severity and status together are atomic: a refused status leaves the severity untouched
        String sev = getJson(mvc, base).get("severity").asText();
        String other = sev.equals("SEV-3") ? "SEV-2" : "SEV-3";
        error(send(mvc, "PATCH", base, Map.of("severity", other, "status", "NEEDS_REVIEW", "reason", "both"), SRE), 409,
                "INVALID_TRANSITION");
        assertThat(getJson(mvc, base).get("severity").asText()).isEqualTo(sev);
        assertRowIsTheFold(id);
    }

    @Test
    void everyIncidentOfEveryScenarioIsReproducibleFromItsEvents() throws Exception {
        int seen = 0;
        for (JsonNode c : AttributionTestSupport.cases().get("cases")) {
            String ds = AttributionTestSupport.replay(mvc, "corrected/" + c.get("fixture").asText());
            String id = AttributionTestSupport.attribute(mvc, ds).get("incident_id").asText();
            assertRowIsTheFold(id);
            seen++;
        }
        assertThat(seen).isGreaterThanOrEqualTo(8);
    }

    @Test
    void aDeclinedCauseStaysUnattributedButTheLadderStillPagesAndTicketsByBurn() throws Exception {
        int declinedWithFire = 0;
        for (JsonNode c : AttributionTestSupport.cases().get("cases")) {
            String ds = AttributionTestSupport.replay(mvc, "corrected/" + c.get("fixture").asText());
            JsonNode view = AttributionTestSupport.attribute(mvc, ds);
            if (!"DECLINED".equals(view.get("attribution").get("status").asText())) {
                continue;
            }
            JsonNode detail = getJson(mvc, "/incidents/" + view.get("incident_id").asText());
            assertThat(detail.get("severity").asText()).isEqualTo("UNATTRIBUTED");
            JsonNode ind = detail.get("indicator");
            assertThat(ind.get("available").asBoolean()).isTrue();
            JsonNode decision = ind.get("services").get(0).get("indicator").get("ladder").get("decision");
            if (decision.get("fires").asBoolean()) {
                declinedWithFire++;
                assertThat(decision.get("fired")).isNotEmpty();
                assertThat(detail.get("severity_reason").asText()).contains("not downgraded");
                for (JsonNode fired : decision.get("fired")) {
                    assertThat(detail.get("severity_reason").asText())
                            .contains(fired.get("action").asText() + " tier " + fired.get("tier").asInt());
                }
            }
        }
        assertThat(declinedWithFire).as("a declined scenario whose burn fires the ladder").isPositive();
    }

    @Test
    void listFiltersAndTheDetailViewReadFromStoredEvents() throws Exception {
        Opened a = open(mvc, jdbc, "ATTRIBUTED");
        Opened d = open(mvc, jdbc, "DECLINED");
        JsonNode all = getJson(mvc, "/incidents");
        assertThat(all).hasSize(2);
        assertThat(getJson(mvc, "/incidents?status=NEEDS_REVIEW")).hasSize(1);
        assertThat(getJson(mvc, "/incidents?status=NEEDS_REVIEW").get(0).get("incident_id").asText()).isEqualTo(d.incidentId());
        assertThat(getJson(mvc, "/incidents?status=PLANNING")).isEmpty();
        assertThat(getJson(mvc, "/incidents?service=" + all.get(0).get("service").asText()).size()).isPositive();
        assertThat(getJson(mvc, "/incidents?severity=UNATTRIBUTED")).hasSize(1);
        // the detail still reads when the dataset it came from is gone
        jdbc.update("DELETE FROM datasets WHERE dataset_id = ?", a.datasetId());
        JsonNode detail = getJson(mvc, "/incidents/" + a.incidentId());
        assertThat(detail.get("indicator").get("available").asBoolean()).isFalse();
        assertThat(detail.get("attribution").get("generated").get("status").asText()).isEqualTo("ATTRIBUTED");
        assertThat(detail.get("history")).isNotEmpty();
        assertThat(detail.has("blast_radius")).isTrue();
    }

    @Test
    void historyAnswersForIncidentsPlansAndActionsAndNeverSubstitutesAnId() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        ok(post(mvc, "/incidents/" + id + "/plans", plan("P-7", action("A-7", false)), SRE));
        accepted(post(mvc, "/incidents/" + id + "/actions", run("P-7", "A-7", "k-7"), SRE));
        worker.drain();
        assertThat(getJson(mvc, "/history/" + id).get("events").size()).isGreaterThan(5);
        JsonNode plan = getJson(mvc, "/history/P-7");
        assertThat(plan.get("entity_id").asText()).isEqualTo("P-7");
        assertThat(plan.get("events").get(0).get("type").asText()).isEqualTo("plan_proposed");
        assertThat(getJson(mvc, "/history/A-7").get("events").get(0).get("type").asText()).isEqualTo("action_requested");
        assertThat(types(mvc, id)).contains("action_executed");
        error(mvc.perform(get("/history/" + id + "-nope")).andReturn(), 404, "UNKNOWN_REFERENCE");
    }

    @Test
    void adminResetClearsEverythingAndRestartsTheIncidentSequence() throws Exception {
        String first = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        jdbc.queryForObject("SELECT nextval('incident_seq')", Long.class);   // the sequence is well past 1 now
        error(post(mvc, "/admin/reset", Map.of(), SRE), 403, "FORBIDDEN_ROLE");
        error(post(mvc, "/admin/reset", Map.of(), null), 403, "FORBIDDEN_ROLE");
        assertThat(getJson(mvc, "/incidents")).isNotEmpty();
        JsonNode r = ok(post(mvc, "/admin/reset", Map.of(), "Platform engineer"));
        assertThat(r.get("reset").asBoolean()).isTrue();
        assertThat(r.get("removed").get("incidents").asLong()).isPositive();
        for (String t : List.of("events", "incidents", "corrections", "datasets", "request_observations", "log_lines")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + t, Long.class)).as(t).isZero();
        }
        assertThat(getJson(mvc, "/incidents")).isEmpty();
        error(mvc.perform(get("/incidents/" + first)).andReturn(), 404, "UNKNOWN_REFERENCE");
        assertThat(open(mvc, jdbc, "ATTRIBUTED").incidentId()).isEqualTo("INC-0001");   // the sequence starts again

    }
}
