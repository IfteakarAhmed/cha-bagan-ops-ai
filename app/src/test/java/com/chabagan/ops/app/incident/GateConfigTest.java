package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.attribution.AttributionTestSupport.attribute;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.cases;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.replay;
import static com.chabagan.ops.app.incident.LifecycleSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.chabagan.ops.app.ingest.PathResolver;
import com.chabagan.ops.app.safety.GuardRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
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

/** A change in the configuration files changes the outcome; the thresholds are not in the code. */
@SpringBootTest
@AutoConfigureMockMvc
class GateConfigTest {

    private static final Path DIR = dir();
    private static final Path SAFETY = DIR.resolve("safety.yaml");
    private static final Path LADDER = DIR.resolve("ladder.yaml");
    private static String originalSafety;
    private static String originalLadder;

    private static Path dir() {
        try {
            Path d = Files.createTempDirectory("gate-config");
            originalSafety = Files.readString(PathResolver.resolve("config/safety.yaml"));
            originalLadder = Files.readString(PathResolver.resolve("config/ladder.yaml"));
            Files.writeString(d.resolve("safety.yaml"), originalSafety);
            Files.writeString(d.resolve("ladder.yaml"), originalLadder);
            return d;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("ops.safety.path", SAFETY::toString);
        r.add("ops.ladder.path", LADDER::toString);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    GuardRegistry registry;

    private int bump = 0;

    @BeforeEach
    @AfterEach
    void clean() throws IOException {
        AttributionTestSupport.clean(jdbc);
        write(SAFETY, originalSafety);
        write(LADDER, originalLadder);
    }

    /** Writes the file and moves its modified time on, so the reload check always sees a change. */
    private void write(Path p, String text) throws IOException {
        Files.writeString(p, text);
        Files.setLastModifiedTime(p, FileTime.from(Instant.now().plusSeconds(++bump)));
    }

    private JsonNode planForF() throws Exception {
        AttributionTestSupport.clean(jdbc);
        String file = null;
        for (JsonNode c : cases().get("cases")) {
            if ("F".equals(c.get("id").asText())) {
                file = "corrected/" + c.get("fixture").asText();
            }
        }
        String id = attribute(mvc, replay(mvc, file)).get("incident_id").asText();
        return ok(post(mvc, "/incidents/" + id + "/plans", Map.of(), "auto_agent"));
    }

    private static String outcome(JsonNode plan, String guard) {
        for (JsonNode v : plan.get("gate").get(0).get("verdicts")) {
            if (v.get("guard").asText().equals(guard)) {
                return v.get("outcome").asText();
            }
        }
        throw new AssertionError(guard);
    }

    @Test
    void humanRecencyMinutesDecideTheOutcome() throws Exception {
        assertThat(outcome(planForF(), "human_recency")).isEqualTo("HOLD");           // 22 min old, limit 30
        write(SAFETY, originalSafety.replace("minutes: 30", "minutes: 10"));
        JsonNode shorter = planForF();
        assertThat(outcome(shorter, "human_recency")).isEqualTo("PASS");              // limit 10: no longer recent
        assertThat(outcome(shorter, "emergency")).isEqualTo("HOLD");                  // the emergency pattern still holds it
        assertThat(shorter.get("status").asText()).isEqualTo("AWAITING_APPROVAL");
    }

    @Test
    void aBotPatternMeansTheAuthorIsNeverTreatedAsHuman() throws Exception {
        assertThat(originalSafety).contains("  bot_patterns:\n");
        write(SAFETY, originalSafety.replace("  bot_patterns:\n", "  bot_patterns:\n    - '@kolapata\\.example$'\n"));
        assertThat(outcome(planForF(), "human_recency")).isEqualTo("PASS");
    }

    @Test
    void theBlastRadiusLimitComesFromTheConfig() throws Exception {
        write(SAFETY, originalSafety.replace("max_scope: CANARY_SUBSET", "max_scope: SERVICE_WIDE")
                .replace("max_services: 3", "max_services: 10"));
        assertThat(outcome(planForF(), "blast_radius")).isEqualTo("PASS");
    }

    @Test
    void theLadderIsConfigurationToo() throws Exception {
        // make roll back unattractive: the policy then falls through to the next rung that applies
        write(LADDER, originalLadder.replace("cause_kind: [CONFIG_CHANGE]\n      has_previous_value: true",
                "cause_kind: [NEVER]\n      has_previous_value: true"));
        JsonNode plan = planForF();
        assertThat(plan.get("ladder").get("chosen").asText()).isEqualTo("escalate");
        assertThat(plan.get("status").asText()).isEqualTo("ESCALATED");
    }

    @Test
    void everyGuardClassIsInTheConfiguredChainInOrder() {
        assertThat(registry.chain().order()).containsExactly("human_recency", "emergency", "self_heal_owner", "sync_window",
                "idempotency", "blast_radius", "autonomy_level", "approval");
    }
}
