package com.chabagan.ops.app.incident;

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

/** Slice C2 on the real API: honest status, one-call agent run, autonomy and kill switch, roles. */
@SpringBootTest
@AutoConfigureMockMvc
class AgentApiTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void clean() {
        AttributionTestSupport.clean(jdbc);
    }

    @Test
    void statusReportsTheAdapterReallyInUseAndNeverCallsRulesAModel() throws Exception {
        JsonNode s = getJson(mvc, "/agent/status");
        assertThat(s.get("ready").asBoolean()).isTrue();
        JsonNode a = s.get("adapter");
        assertThat(a.get("in_use").asText()).isIn("rules", "llm", "fault");
        assertThat(a.get("is_language_model").asBoolean()).isEqualTo("llm".equals(a.get("in_use").asText()));
        assertThat(a.has("configured")).isTrue();
        assertThat(a.has("fallback_active")).isTrue();
        if ("rules".equals(a.get("in_use").asText())) {
            assertThat(a.get("description").asText()).containsIgnoringCase("no language model");
        }
        assertThat(s.get("autonomy").has("kill_switch")).isTrue();
        assertThat(s.get("guardrails")).hasSize(5);
    }

    @Test
    void oneCallRunFromAttributedExplainsWhatItDidAndNeverActsWhenGateOrLevelSaysNo() throws Exception {
        var inc = open(mvc, jdbc, "ATTRIBUTED");
        assertThat(status(mvc, inc.incidentId())).isEqualTo("ATTRIBUTED");
        JsonNode r = ok(post(mvc, "/incidents/" + inc.incidentId() + "/agent/run", Map.of(), SRE));
        assertThat(r.get("what_i_did").asText()).isNotBlank();
        assertThat(r.get("outcome").asText()).isIn("held_for_human", "proposed", "refused_and_escalated", "escalated");
        assertThat(r.get("adapter").get("is_language_model").asBoolean()).isEqualTo("llm".equals(r.get("adapter").get("in_use").asText()));
        List<String> kinds = new ArrayList<>();
        r.get("steps").forEach(x -> kinds.add(x.get("kind").asText()));
        assertThat(kinds).contains("observe", "input_guard", "explain", "propose", "plan_submit");
        List<String> types = types(mvc, inc.incidentId());
        assertThat(types).contains("agent_step", "plan_proposed", "agent_run_finished");
        // default autonomy is L1 (suggest): the agent must not have requested any action
        assertThat(types).doesNotContain("action_requested", "action_executed");
        // every agent step is recorded with the agent as actor
        for (JsonNode e : getJson(mvc, "/incidents/" + inc.incidentId() + "/timeline").get("events")) {
            if (e.get("type").asText().equals("agent_step")) {
                assertThat(e.get("actor").asText()).isEqualTo("agent");
                assertThat(e.get("payload").get("adapter").asText()).isIn("rules", "llm", "fault");
            }
        }
    }

    @Test
    void killSwitchDropsTheRunToObserveOnlyAndIsRecorded() throws Exception {
        var inc = open(mvc, jdbc, "ATTRIBUTED");
        ok(post(mvc, "/agent/kill-switch", Map.of("on", true, "reason", "drill"), SRE));
        assertThat(getJson(mvc, "/agent/status").get("autonomy").get("kill_switch").asBoolean()).isTrue();
        JsonNode r = ok(post(mvc, "/incidents/" + inc.incidentId() + "/agent/run", Map.of(), SRE));
        assertThat(r.get("outcome").asText()).isEqualTo("observe_only_kill_switch");
        assertThat(r.get("what_i_did").asText()).contains("kill switch");
        assertThat(status(mvc, inc.incidentId())).isEqualTo("ATTRIBUTED");
        assertThat(types(mvc, inc.incidentId())).doesNotContain("plan_proposed");
        ok(post(mvc, "/agent/kill-switch", Map.of("on", false, "reason", "drill over"), SRE));
        assertThat(getJson(mvc, "/agent/status").get("autonomy").get("kill_switch").asBoolean()).isFalse();
    }

    @Test
    void rolesAndValidation() throws Exception {
        var inc = open(mvc, jdbc, "ATTRIBUTED");
        String run = "/incidents/" + inc.incidentId() + "/agent/run";
        JsonNode e = error(post(mvc, run, Map.of(), "service_owner"), 403, "FORBIDDEN_ROLE");
        assertThat(e.get("detail").get("permission").asText()).isEqualTo("agent_run");
        error(post(mvc, run, Map.of(), null), 403, "FORBIDDEN_ROLE");
        error(post(mvc, "/incidents/INC-9999/agent/run", Map.of(), SRE), 404, "UNKNOWN_REFERENCE");
        // the agent itself can neither press the kill switch nor set a level
        error(post(mvc, "/agent/kill-switch", Map.of("on", true, "reason", "x"), AGENT), 403, "FORBIDDEN_ROLE");
        assertThat(status(mvc, inc.incidentId())).isEqualTo("ATTRIBUTED");
    }
}
