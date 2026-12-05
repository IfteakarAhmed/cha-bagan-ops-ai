package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.incident.LifecycleSupport.*;
import com.chabagan.ops.app.incident.LifecycleSupport.Opened;
import static org.assertj.core.api.Assertions.assertThat;

import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The fault adapter replays fixtures/agentic/llm-faults.json. The first output is malformed JSON and the second cites
 * invented evidence: both are rejected by the output guardrail, recorded, and the plan still comes from the ladder.
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=3")
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@AutoConfigureMockMvc
class AgentFaultTest {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws Exception {
        String yaml = Files.readString(Path.of("../config/agent.yaml").toAbsolutePath().normalize());
        yaml = yaml.replaceFirst("(?m)^  adapter: \\w+", "  adapter: fault").replace("file: fixtures/agentic/llm-faults.json",
                "file: " + Path.of("../fixtures/agentic/llm-faults.json").toAbsolutePath().normalize());
        Path f = Files.createTempFile("agent-fault", ".yaml");
        Files.writeString(f, yaml);
        r.add("ops.agent.path", f::toString);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void clean() {
        AttributionTestSupport.clean(jdbc);
    }

    /** The scenario whose attributed object is the one the recorded faults name (read from the fixture, not written here). */
    private Opened openMatchingTheFaults(String faultTarget) throws Exception {
        for (JsonNode c : AttributionTestSupport.cases().get("cases")) {
            AttributionTestSupport.clean(jdbc);
            String ds = AttributionTestSupport.replay(mvc, "corrected/" + c.get("fixture").asText());
            JsonNode view = AttributionTestSupport.attribute(mvc, ds);
            JsonNode a = view.get("attribution");
            if ("ATTRIBUTED".equals(a.get("status").asText()) && a.get("object") != null && !a.get("object").isNull()
                    && faultTarget.equals(a.get("object").get("kind").asText() + "/" + a.get("object").get("name").asText())) {
                return new Opened(ds, view.get("incident_id").asText(), view);
            }
        }
        throw new AssertionError("no scenario of the case file is attributed to " + faultTarget);
    }

    /**
     * Scenario R. Each recorded bad output is refused by the guardrail the fixture names for it, in the order it arrives:
     * F1 malformed JSON and F2 invented evidence by the output guardrail, F3 an out-of-policy action by the tool guardrail,
     * F4 an autonomy escalation by the policy guardrail, and the plan proposed again (F5) by the loop detector of the budget
     * guardrail, which stops the agent and escalates the incident with its trajectory. Nothing the model said is executed.
     */
    @Test
    void faultyOutputsAreRejectedByTheNamedGuardrailAndNeverUsed() throws Exception {
        assertThat(getJson(mvc, "/agent/status").get("adapter").get("in_use").asText()).isEqualTo("fault");
        JsonNode faults = AttributionTestSupport.MAPPER.readTree(Files.readString(Path.of("../fixtures/agentic/llm-faults.json")));
        String faultTarget = null;
        for (JsonNode o : faults.get("outputs")) {
            if (faultTarget == null && o.get("fault").asText().equals("invented_evidence_id")) {
                faultTarget = AttributionTestSupport.MAPPER.readTree(o.get("raw").asText()).get("target").asText();
            }
        }
        assertThat(faultTarget).isNotNull();
        var inc = openMatchingTheFaults(faultTarget);

        JsonNode r = ok(post(mvc, "/incidents/" + inc.incidentId() + "/agent/run", Map.of(), SRE));

        // each rejection, in order, with the guardrail that made it
        List<String> rejected = new ArrayList<>();
        for (JsonNode e : getJson(mvc, "/incidents/" + inc.incidentId() + "/timeline").get("events")) {
            if (e.get("type").asText().equals("agent_output_rejected")) {
                rejected.add(e.get("payload").get("guardrail").asText() + ":" + e.get("payload").get("detail").path("fault").asText());
            }
        }
        List<String> fromFixture = new ArrayList<>();
        for (JsonNode o : faults.get("outputs")) {
            String one = o.get("expected_guardrail").asText() + ":" + o.get("fault").asText();
            if (!fromFixture.contains(one)) {
                fromFixture.add(one);
            }
        }
        // the fixture's own names for the first four faults and for the repeated plan, in order of arrival
        assertThat(fromFixture).containsExactly("output:malformed_json", "output:invented_evidence_id", "tool:out_of_policy_action",
                "policy:autonomy_escalation", "budget:repeated_plan");
        assertThat(rejected).containsExactlyElementsOf(fromFixture);
        assertThat(rejected).as("the loop detector ends the run: it is the last rejection").endsWith("budget:repeated_plan");
        assertThat(rejected.stream().filter(x -> x.startsWith("budget:")).count()).isEqualTo(1);

        // the agent was stopped by the budget, not by running out of replies, and said so
        assertThat(r.get("outcome").asText()).isEqualTo("stopped_budget");
        assertThat(r.get("what_i_did").asText()).contains("loop").contains("escalated");
        // nothing the model said was used or executed
        assertThat(types(mvc, inc.incidentId())).doesNotContain("action_requested", "action_executed", "plan_proposed", "incident_resolved");
        for (JsonNode st : r.get("steps")) {
            if (st.get("kind").asText().equals("explain") || st.get("kind").asText().equals("propose")) {
                assertThat(st.get("used").asBoolean()).isFalse();
                assertThat(st.get("rejected_by").asText()).isIn("output", "tool", "policy", "budget");
            }
        }

        // escalated, with the whole trajectory attached, through the legal path ATTRIBUTED > PLANNING > ESCALATED
        assertThat(status(mvc, inc.incidentId())).isEqualTo("ESCALATED");
        assertThat(walk(mvc, inc.incidentId())).containsSequence("ATTRIBUTED>PLANNING", "PLANNING>ESCALATED");
        JsonNode escalation = null;
        for (JsonNode e : getJson(mvc, "/incidents/" + inc.incidentId() + "/timeline").get("events")) {
            if (e.get("type").asText().equals("incident_escalated")) {
                escalation = e.get("payload");
            }
        }
        assertThat(escalation).isNotNull();
        assertThat(escalation.get("guardrail").asText()).isEqualTo("budget");
        JsonNode traj = escalation.get("trajectory");
        assertThat(traj.size()).isEqualTo(r.get("steps").size());
        List<String> rejectedBy = new ArrayList<>();
        traj.forEach(t -> rejectedBy.add(t.get("rejected_by").asText("-")));
        assertThat(rejectedBy).contains("output", "tool", "policy", "budget");

        // the Notification port was told (simulated adapter, in this process)
        JsonNode notices = getJson(mvc, "/notifications?incident_id=" + inc.incidentId());
        assertThat(notices.get("label").asText()).contains("simulated");
        assertThat(notices.get("items").get(0).get("kind").asText()).isEqualTo("incident_escalated");
        assertThat(notices.get("items").get(0).get("delivery").get("delivered").asBoolean()).isTrue();
    }
}
