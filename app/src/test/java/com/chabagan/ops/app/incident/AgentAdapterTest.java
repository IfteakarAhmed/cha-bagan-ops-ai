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
 * The llm adapter configured with no key falls back to rules, says so everywhere and records adapter_fallback. Uses a
 * copy of config/agent.yaml whose adapter is llm and whose key variable is one that is never set.
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=3")
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@AutoConfigureMockMvc
class AgentAdapterTest {

    static Path file;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws Exception {
        String yaml = Files.readString(Path.of("../config/agent.yaml").toAbsolutePath().normalize());
        yaml = yaml.replace("adapter: rules ", "adapter: llm   ").replace("api_key_env: LLM_API_KEY", "api_key_env: C2_TEST_KEY_NEVER_SET");
        file = Files.createTempFile("agent-llm", ".yaml");
        Files.writeString(file, yaml);
        r.add("ops.agent.path", () -> file.toString());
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
    void llmWithoutAKeyFallsBackToRulesAndIsHonestAboutIt() throws Exception {
        JsonNode s = getJson(mvc, "/agent/status").get("adapter");
        assertThat(s.get("configured").asText()).isEqualTo("llm");
        assertThat(s.get("in_use").asText()).isEqualTo("rules");
        assertThat(s.get("is_language_model").asBoolean()).isFalse();
        assertThat(s.get("fallback_active").asBoolean()).isTrue();
        assertThat(s.get("fallback_reason").asText()).contains("C2_TEST_KEY_NEVER_SET");

        var inc = open(mvc, jdbc, "ATTRIBUTED");
        JsonNode r = ok(post(mvc, "/incidents/" + inc.incidentId() + "/agent/run", Map.of(), SRE));
        assertThat(r.get("adapter").get("in_use").asText()).isEqualTo("rules");
        assertThat(r.get("adapter").get("is_language_model").asBoolean()).isFalse();
        assertThat(r.get("adapter").get("fallback_active").asBoolean()).isTrue();
        assertThat(types(mvc, inc.incidentId())).contains("adapter_fallback");
        for (JsonNode st : r.get("steps")) {
            assertThat(st.get("adapter").asText()).isNotEqualTo("llm");
        }
    }
}
