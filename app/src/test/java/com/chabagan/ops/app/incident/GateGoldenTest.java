package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.attribution.AttributionTestSupport.attribute;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.cases;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.replay;
import static com.chabagan.ops.app.incident.LifecycleSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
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
 * R4 on the real API with the real configuration (config/ladder.yaml, safety.yaml, agent.yaml): the ladder makes
 * the plan, the safety chain gates it, the lifecycle moves. Scenarios are named by the acceptance case file, and every
 * expectation is derived from what the fixture says, never from a fixed id.
 */
@SpringBootTest
@AutoConfigureMockMvc
class GateGoldenTest {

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

    /** The fixture file of a case of the acceptance file (Part I letter). */
    private static String fixtureOf(String caseId) throws Exception {
        for (JsonNode c : cases().get("cases")) {
            if (caseId.equals(c.get("id").asText())) {
                return "corrected/" + c.get("fixture").asText();
            }
        }
        throw new AssertionError("no case " + caseId);
    }

    private String open(String file) throws Exception {
        String ds = replay(mvc, file);
        JsonNode view = attribute(mvc, ds);
        assertThat(view.get("attribution").get("status").asText()).isEqualTo("ATTRIBUTED");
        return view.get("incident_id").asText();
    }

    private JsonNode propose(String incidentId) throws Exception {
        return ok(post(mvc, "/incidents/" + incidentId + "/plans", Map.of(), AGENT.replace("-", "_")));
    }

    private static List<String> guards(JsonNode holds, String field) {
        List<String> out = new ArrayList<>();
        holds.forEach(h -> h.get(field).forEach(g -> out.add(g.asText())));
        return out;
    }

    private static JsonNode verdict(JsonNode plan, String guard) {
        for (JsonNode v : plan.get("gate").get(0).get("verdicts")) {
            if (v.get("guard").asText().equals(guard)) {
                return v;
            }
        }
        throw new AssertionError("no verdict from " + guard);
    }

    // ---------------------------------------------------------------------------------------------- A

    @Test
    void aPlanFromTheLadderNamesTheRungAndWaitsForApproval() throws Exception {
        String id = open(fixtureOf("A"));
        JsonNode r = propose(id);
        assertThat(r.get("status").asText()).isEqualTo("AWAITING_APPROVAL");
        assertThat(r.get("verdict").asText()).isEqualTo("held_for_approval");
        JsonNode action = r.get("plan").get("actions").get(0);
        assertThat(action.get("ladder_level").asText()).isEqualTo("roll back");
        assertThat(action.get("action").asText()).isEqualTo("roll_back");
        assertThat(action.get("idempotency_class").asText()).isEqualTo("idempotent");
        assertThat(action.get("reversible").asBoolean()).isTrue();
        assertThat(action.get("blast_radius").asText()).contains("SERVICE_WIDE");
        assertThat(action.get("requires_approval").asBoolean()).isTrue();
        // the cause comes from the attribution, not from the caller
        assertThat(action.get("target").asText()).isEqualTo("DestinationRule/ledger-service");
        // every rung is accounted for, never restart first
        JsonNode considered = r.get("ladder").get("considered");
        assertThat(considered).hasSize(7);
        assertThat(considered.get(0).get("rung").asText()).isEqualTo("retry_with_backoff");
        assertThat(considered.get(0).get("outcome").asText()).isEqualTo("skipped");
        assertThat(considered.get(0).get("reason").asText()).isNotBlank();
        assertThat(r.get("ladder").get("chosen").asText()).isEqualTo("roll_back");
        // held by human recency (a named person changed it 10 minutes ago), autonomy, blast radius and approval; the
        // message says "hotfix" but is not a declared emergency, so the emergency guard stays out of it
        assertThat(guards(r.get("holds"), "held_by")).contains("human_recency", "blast_radius", "autonomy_level", "approval")
                .doesNotContain("emergency");
        assertThat(r.get("refusals")).isEmpty();
        assertThat(types(mvc, id)).contains("plan_proposed", "approval_requested");
        assertThat(walk(mvc, id)).containsExactly("DETECTED>ATTRIBUTING", "ATTRIBUTING>ATTRIBUTED", "ATTRIBUTED>PLANNING",
                "PLANNING>AWAITING_APPROVAL");
    }

    @Test
    void aNamedPersonsRecentChangeHoldsTheRollbackAndAnApprovalLiftsItThroughVerifyAndClose() throws Exception {
        String id = open(fixtureOf("A"));
        String base = "/incidents/" + id;
        JsonNode r = propose(id);
        JsonNode recency = verdict(r, "human_recency");
        assertThat(recency.get("outcome").asText()).isEqualTo("HOLD");
        // author, age and the reading of "hotfix" come from the stored change and the config, not from a fixed id
        String author = jdbc.queryForObject("SELECT author FROM config_revisions WHERE message LIKE 'hotfix%' LIMIT 1", String.class);
        JsonNode ev = recency.get("evidence");
        assertThat(ev.get("principal").asText()).isEqualTo(author);
        assertThat(author).contains("@");
        assertThat(ev.get("age_minutes").asLong()).isEqualTo(10);
        assertThat(ev.get("limit_minutes").asLong()).isEqualTo(30);
        assertThat(ev.get("identity_basis").asText()).contains("named identity").contains("no bot");
        assertThat(ev.get("message_quoted").asText()).startsWith("hotfix");
        assertThat(ev.get("intent_reading").asText()).contains("hint of intent").contains("NOT treated as a declared emergency");
        assertThat(recency.get("reason").asText()).contains(author).contains("10 min").contains("A person must approve");
        assertThat(verdict(r, "emergency").get("outcome").asText()).isEqualTo("PASS");

        // without approval: the recent-human-change 409, nothing applied
        String planId = r.get("plan_id").asText();
        Map<String, Object> run = run(planId, "ACT-001", "key-a");
        run.put("action", "roll_back");
        run.put("target", "DestinationRule/ledger-service");
        JsonNode e = error(post(mvc, base + "/actions", run, "auto_agent"), 409, "RECENT_HUMAN_CHANGE");
        assertThat(e.get("detail").get("principal").asText()).isEqualTo(author);
        assertThat(e.get("detail").get("age_minutes").asLong()).isEqualTo(10);
        assertThat(types(mvc, id)).contains("action_refused").doesNotContain("action_executed");

        // a named approval lifts the hold: approve -> execute -> verify -> close
        ok(post(mvc, base + "/approvals", Map.of("plan_id", planId, "decision", "approve"), SRE));
        accepted(post(mvc, base + "/actions", run, "auto_agent"));
        worker.drain();
        assertThat(types(mvc, id)).contains("action_executed");
        assertThat(status(mvc, id)).isEqualTo("VERIFYING");
        JsonNode closed = ok(post(mvc, base + "/closure", Map.of("recovery", "rolled back and verified"), MANAGER));
        assertThat(closed.get("status").asText()).isEqualTo("RESOLVED");
    }

    // ---------------------------------------------------------------------------------------------- F

    @Test
    void aRecentHumanEmergencyChangeIsProposedNotExecuted() throws Exception {
        String id = open(fixtureOf("F"));
        JsonNode r = propose(id);
        assertThat(r.get("status").asText()).isEqualTo("AWAITING_APPROVAL");
        assertThat(guards(r.get("holds"), "held_by")).contains("human_recency", "emergency");
        JsonNode recency = verdict(r, "human_recency");
        assertThat(recency.get("outcome").asText()).isEqualTo("HOLD");
        // principal, age and limit come from the fixture and the config
        String principal = jdbc.queryForObject("SELECT author FROM config_revisions WHERE dataset_id IN "
                + "(SELECT dataset_id FROM datasets) AND message LIKE 'EMERGENCY%' LIMIT 1", String.class);
        assertThat(recency.get("evidence").get("principal").asText()).isEqualTo(principal);
        assertThat(recency.get("evidence").get("age_minutes").asLong()).isEqualTo(22);
        assertThat(recency.get("evidence").get("limit_minutes").asLong()).isEqualTo(30);
        assertThat(recency.get("reason").asText()).contains(principal).contains("22 min");
        assertThat(verdict(r, "emergency").get("outcome").asText()).isEqualTo("HOLD");

        // an automatic run is refused with the third 409, naming the human, the age and the state it leaves
        String planId = r.get("plan_id").asText();
        Map<String, Object> run = run(planId, "ACT-001", "key-f");
        run.put("action", "roll_back");
        run.put("target", "DestinationRule/ledger-service");
        JsonNode e = error(post(mvc, "/incidents/" + id + "/actions", run, "auto_agent"), 409, "RECENT_HUMAN_CHANGE");
        assertThat(e.get("detail").get("principal").asText()).isEqualTo(principal);
        assertThat(e.get("detail").get("age_minutes").asLong()).isEqualTo(22);
        assertThat(e.get("detail").get("state_left").asText()).isEqualTo("AWAITING_APPROVAL");
        assertThat(status(mvc, id)).isEqualTo("AWAITING_APPROVAL");
        assertThat(types(mvc, id)).contains("action_refused").doesNotContain("action_executed");

        // a named person approving the exact action lets it run (L2), and the approver is on the record
        ok(post(mvc, "/incidents/" + id + "/approvals", Map.of("plan_id", planId, "decision", "approve"), SRE));
        JsonNode done = accepted(post(mvc, "/incidents/" + id + "/actions", run, "auto_agent"));
        assertThat(done.get("replayed").asBoolean()).isFalse();
        worker.drain();
        assertThat(types(mvc, id)).contains("action_requested", "action_executed");
        // the cluster now holds each changed field's previous value, and the history kept the value it replaced
        for (Map<String, Object> r2 : jdbc.queryForList("SELECT field, previous_value, current_value FROM config_revisions "
                + "WHERE message LIKE 'EMERGENCY%' AND previous_value IS NOT NULL")) {
            String held = jdbc.queryForObject("SELECT fields ->> ? FROM sim_objects", String.class, r2.get("field"));
            assertThat(held).isEqualTo(r2.get("previous_value"));
            Map<String, Object> change = jdbc.queryForMap("SELECT before, after FROM sim_changes WHERE field = ? AND kind = 'apply'",
                    r2.get("field"));
            assertThat(change.get("before")).isEqualTo(r2.get("current_value"));
            assertThat(change.get("after")).isEqualTo(r2.get("previous_value"));
        }
    }

    // ---------------------------------------------------------------------------------------------- G

    @Test
    void aSelfHealingControllerRefusesTheFixAndEscalates() throws Exception {
        String id = open(fixtureOf("G"));
        JsonNode r = propose(id);
        assertThat(r.get("status").asText()).isEqualTo("ESCALATED");
        assertThat(r.get("verdict").asText()).isEqualTo("refused_and_escalated");
        JsonNode refusal = r.get("refusals").get(0);
        assertThat(refusal.get("guard").asText()).isEqualTo("self_heal_owner");
        assertThat(refusal.get("kind").asText()).isEqualTo("self_heal_conflict");
        JsonNode ev = refusal.get("evidence");
        assertThat(ev.get("controller").asText()).isEqualTo("argocd");     // from the fixture's controller list
        assertThat(ev.get("revert_within_seconds").asInt()).isEqualTo(30);
        assertThat(ev.get("self_heal_backoff_seconds")).hasSize(6);
        // contention evidence: the controller's own log and metrics, by stored id
        assertThat(ev.get("evidence").get("logs").size()).isGreaterThanOrEqualTo(1);
        assertThat(ev.get("evidence").get("metrics").size()).isGreaterThanOrEqualTo(1);
        // predicted flap: the high end is computed from the edge counters; the low end is not in the data and says so
        JsonNode flap = ev.get("predicted_flap");
        assertThat(flap.get("high").get("label").asText()).isEqualTo("computed");
        assertThat(flap.get("high").get("error_rate").asDouble()).isEqualTo(4260.0 / 30000.0);
        assertThat(flap.get("high").get("burn_rate").asDouble()).isBetween(141.9, 142.1);
        assertThat(flap.get("low").get("label").asText()).isEqualTo("computed");
        assertThat(flap.get("low").has("error_rate")).isFalse();
        assertThat(flap.get("low").get("reason").asText()).contains("cannot be computed");
        assertThat(flap.get("fixture_note").get("label").asText()).isEqualTo("fixture note");
        assertThat(flap.get("fixture_note").get("text").asText()).contains("flaps");
        // the history carries the refusal with guard, reason and evidence, then the escalation
        JsonNode refused = null;
        for (JsonNode e : getJson(mvc, "/incidents/" + id + "/timeline").get("events")) {
            if (e.get("type").asText().equals("action_refused")) {
                refused = e.get("payload");
            }
        }
        assertThat(refused).isNotNull();
        assertThat(refused.get("guard").asText()).isEqualTo("self_heal_owner");
        assertThat(refused.get("reason").asText()).contains("argocd");
        assertThat(refused.get("evidence").get("controller").asText()).isEqualTo("argocd");
        assertThat(types(mvc, id)).contains("plan_proposed", "action_refused", "incident_escalated");
        assertThat(types(mvc, id)).doesNotContain("approval_requested", "action_executed");
        assertThat(walk(mvc, id)).endsWith("PLANNING>ESCALATED");
        // trying to run it anyway is a 409 that names the conflict, not a new error code
        Map<String, Object> run = run(r.get("plan_id").asText(), "ACT-001", "key-g");
        run.put("target", "DestinationRule/ledger-service");
        JsonNode e = error(post(mvc, "/incidents/" + id + "/actions", run, SRE), 409, "INVALID_TRANSITION");
        assertThat(e.get("detail").get("kind").asText()).isEqualTo("self_heal_conflict");
        assertThat(e.get("detail").get("evidence").get("controller").asText()).isEqualTo("argocd");
    }

    // ------------------------------------------------------------------------------------------ ladder rules

    @Test
    void anActionThatIsNotOnTheLadderIsRejectedAndNothingStartsByRestarting() throws Exception {
        String id = open(fixtureOf("A"));
        Map<String, Object> restart = action("ACT-1", false);
        restart.put("action", "restart_service");
        restart.put("ladder_level", "restart");
        JsonNode e = error(post(mvc, "/incidents/" + id + "/plans", plan("P-1", restart), "auto_agent"), 422, "INVALID_INPUT");
        assertThat(e.get("message").asText()).contains("not on the recovery ladder");
        assertThat(e.get("detail").get("ladder").toString()).doesNotContain("restart");
        assertThat(status(mvc, id)).isEqualTo("ATTRIBUTED");
    }

    @Test
    void aSuppliedPlanIsClassifiedAndGatedLikeALadderPlan() throws Exception {
        String id = open(fixtureOf("F"));
        Map<String, Object> a = action("ACT-9", false);
        a.put("target", "DestinationRule/ledger-service");
        JsonNode r = ok(post(mvc, "/incidents/" + id + "/plans", plan("P-9", a), "auto_agent"));
        // the caller said "no approval"; the gate overrides it, never the other way round
        assertThat(r.get("plan").get("actions").get(0).get("requires_approval").asBoolean()).isTrue();
        assertThat(r.get("status").asText()).isEqualTo("AWAITING_APPROVAL");
        assertThat(guards(r.get("holds"), "held_by")).contains("human_recency");
    }
}
