package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.incident.LifecycleSupport.*;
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
        yaml = yaml.replace("adapter: rules ", "adapter: fault ").replace("file: fixtures/agentic/llm-faults.json",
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

    @Test
    void faultyOutputsAreRejectedByTheNamedGuardrailAndNeverUsed() throws Exception {
        assertThat(getJson(mvc, "/agent/status").get("adapter").get("in_use").asText()).isEqualTo("fault");
        var inc = open(mvc, jdbc, "ATTRIBUTED");
        JsonNode r = ok(post(mvc, "/incidents/" + inc.incidentId() + "/agent/run", Map.of(), SRE));
        List<String> rejected = new ArrayList<>();
        for (JsonNode e : getJson(mvc, "/incidents/" + inc.incidentId() + "/timeline").get("events")) {
            if (e.get("type").asText().equals("agent_output_rejected")) {
                rejected.add(e.get("payload").get("guardrail").asText() + ":" + e.get("payload").get("detail").path("fault").asText());
            }
        }
        assertThat(rejected).startsWith("output:malformed_json", "output:invented_evidence_id");
        assertThat(r.get("what_i_did").asText()).isNotBlank();
        // nothing the model said was executed
        assertThat(types(mvc, inc.incidentId())).doesNotContain("action_requested", "action_executed");
        for (JsonNode st : r.get("steps")) {
            if (st.get("kind").asText().equals("explain") || st.get("kind").asText().equals("propose")) {
                assertThat(st.get("used").asBoolean()).isFalse();
                assertThat(st.get("rejected_by").asText()).isEqualTo("output");
            }
        }
    }
}
