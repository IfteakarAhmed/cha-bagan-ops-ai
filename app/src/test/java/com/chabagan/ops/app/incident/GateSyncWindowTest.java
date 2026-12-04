package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.attribution.AttributionTestSupport.attribute;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.replay;
import static com.chabagan.ops.app.incident.LifecycleSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.chabagan.ops.app.ingest.PathResolver;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * The sync-window variant: a self-healing controller is active, but a deny window is open, so it will not revert an
 * out-of-band fix. The proposal is not refused; it waits for a person. The window is the one the official variant file
 * (advanced/variants/gitops-sync-window.json) declares. That file has no configuration revision records, which R2 needs
 * in this build, so its window is grafted onto the self-heal fixture of the corrected set; nothing else changes.
 */
@SpringBootTest
@AutoConfigureMockMvc
class GateSyncWindowTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path FIXTURES = fixtures();

    private static Path fixtures() {
        try {
            Path root = Files.createTempDirectory("fixtures-syncwindow");
            Path source = PathResolver.resolve("fixtures");
            JsonNode window = JSON.readTree(Files.readString(source.resolve("advanced/variants/gitops-sync-window.json")))
                    .path("context").path("sync_windows");
            Path selfHeal = null;
            for (JsonNode c : JSON.readTree(Files.readString(PathResolver.resolve("tests/acceptance/cases-part1.json"))).get("cases")) {
                if (c.has("controller") && c.get("controller").path("self_heal").asBoolean()) {
                    selfHeal = source.resolve("corrected").resolve(c.get("fixture").asText());
                }
            }
            ObjectNode fixture = (ObjectNode) JSON.readTree(Files.readString(selfHeal));
            ((ObjectNode) fixture.get("context")).set("sync_windows", window);
            Files.createDirectories(root.resolve("corrected"));
            Files.writeString(root.resolve("corrected/self-heal-with-deny-window.json"), JSON.writeValueAsString(fixture));
            return root;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("ops.fixtures.dir", FIXTURES::toString);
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
    void anOpenDenyWindowIsNotARefusalTheProposalWaits() throws Exception {
        String ds = replay(mvc, "corrected/self-heal-with-deny-window.json");
        JsonNode view = attribute(mvc, ds);
        String id = view.get("incident_id").asText();
        JsonNode r = ok(post(mvc, "/incidents/" + id + "/plans", Map.of(), "auto_agent"));
        assertThat(r.get("refusals")).isEmpty();
        assertThat(r.get("verdict").asText()).isEqualTo("held_for_approval");
        assertThat(r.get("status").asText()).isEqualTo("AWAITING_APPROVAL");
        JsonNode verdicts = r.get("gate").get(0).get("verdicts");
        assertThat(outcome(verdicts, "self_heal_owner")).isEqualTo("PASS");
        assertThat(outcome(verdicts, "sync_window")).isEqualTo("HOLD");
        JsonNode window = null;
        for (JsonNode v : verdicts) {
            if (v.get("guard").asText().equals("sync_window")) {
                window = v;
            }
        }
        assertThat(window.get("evidence").get("kind").asText()).isEqualTo("deny");
        assertThat(window.get("evidence").get("ends_at_local").asText()).startsWith("04:00");
        assertThat(window.get("reason").asText()).contains("until 04:00").contains("Git");
        assertThat(types(mvc, id)).doesNotContain("action_refused", "incident_escalated");
    }

    private static String outcome(JsonNode verdicts, String guard) {
        for (JsonNode v : verdicts) {
            if (v.get("guard").asText().equals(guard)) {
                return v.get("outcome").asText();
            }
        }
        throw new AssertionError(guard);
    }
}
