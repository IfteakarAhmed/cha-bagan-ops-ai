package com.chabagan.ops.app.attribution;

import static com.chabagan.ops.app.attribution.AttributionTestSupport.MAPPER;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.attribute;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.correctedFixture;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.correctedFixtures;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.evidenceResolves;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.replay;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.texts;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * "The remediation failed" is attributed because the data says so, not because of a name or an id: renamed
 * identifiers still resolve; a serving upstream, or a down upstream whose own log names no changed field, stays
 * declined with the missing evidence. Fixtures are found by behaviour (a scenario that records a remediation attempt)
 * and every expectation is read from the fixture that is replayed.
 */
@SpringBootTest
@AutoConfigureMockMvc
class UpstreamDownVariantsTest {

    private static final Path ROOT;

    static {
        try {
            ROOT = Files.createTempDirectory("upstream-down-fixtures");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void fixturesRoot(DynamicPropertyRegistry r) {
        r.add("ops.fixtures.dir", ROOT::toString);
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

    /** The shipped corrected fixture that records a remediation attempt (the prior revision is also broken). */
    private static String failedRemediationFixture() throws Exception {
        for (String fixture : correctedFixtures()) {
            if (correctedFixture(fixture).path("context").has("remediation_attempt")) {
                return fixture;
            }
        }
        throw new AssertionError("no corrected fixture records a remediation attempt");
    }

    private static String leaf(String field) {
        return field.substring(field.lastIndexOf('.') + 1);
    }

    private JsonNode attributeVariant(String name, JsonNode fixture) throws Exception {
        Files.createDirectories(ROOT.resolve("variant"));
        Files.writeString(ROOT.resolve("variant").resolve(name + ".json"),
                MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(fixture));
        String ds = replay(mvc, "variant/" + name + ".json");
        JsonNode view = attribute(mvc, ds);
        ((ObjectNode) view).put("dataset", ds);
        return view;
    }

    @Test
    void renamedIdentifiersAreStillAttributedFromTheData() throws Exception {
        String text = MAPPER.writerWithDefaultPrettyPrinter()
                .writeValueAsString(correctedFixture(failedRemediationFixture()));
        JsonNode renamed = MAPPER.readTree(AttributionRenameTest.renamed(text, MAPPER.readTree(text)));
        JsonNode rev = renamed.get("config_revisions").get(0);
        JsonNode view = attributeVariant("renamed", renamed);
        JsonNode a = view.get("attribution");
        assertThat(a.get("status").asText()).as(a.path("summary").asText()).isEqualTo("ATTRIBUTED");
        assertThat(a.at("/object/name").asText()).isEqualTo(rev.get("object_name").asText());
        assertThat(a.at("/fields/0/field").asText()).isEqualTo(rev.get("field").asText());
        assertThat(a.at("/change_event/commit_sha").asText()).isEqualTo(rev.get("commit_sha").asText());
        evidenceResolves(jdbc, view.get("dataset").asText(), a.get("evidence"));
    }

    @Test
    void aServingUpstreamIsNotTreatedAsDownSoEjectionWithoutARevisionStaysDeclined() throws Exception {
        ObjectNode f = (ObjectNode) correctedFixture(failedRemediationFixture()).deepCopy();
        int changed = 0;
        for (JsonNode s : f.get("metric_series")) {
            if (s.get("name").asText().contains("replicas_ready")) {
                ((ObjectNode) s).put("value", 3);
                changed++;
            }
        }
        assertThat(changed).as("the fixture has a replicas-ready series").isPositive();
        JsonNode a = attributeVariant("serving", f).get("attribution");
        assertThat(a.get("status").asText()).as(a.path("summary").asText()).isEqualTo("DECLINED");
        assertThat(a.get("cause_kind").isNull()).isTrue();
        assertThat(texts(a.get("missing_evidence"), "kind")).contains("revision");
        assertThat(a.get("review_question").asText()).isNotBlank();
    }

    @Test
    void aDownUpstreamWhoseOwnLogNamesNoChangedFieldIsDeclinedNotGuessed() throws Exception {
        ObjectNode f = (ObjectNode) correctedFixture(failedRemediationFixture()).deepCopy();
        String leaf = leaf(f.get("config_revisions").get(0).get("field").asText());
        int stripped = 0;
        for (JsonNode l : f.get("log_lines")) {
            String m = l.get("message").asText();
            if (m.contains(leaf)) {
                ((ObjectNode) l).put("message", m.replace(leaf, "somethingElse"));
                stripped++;
            }
        }
        assertThat(stripped).as("a log line named the changed field").isPositive();
        JsonNode a = attributeVariant("unnamed", f).get("attribution");
        assertThat(a.get("status").asText()).as(a.path("summary").asText()).isEqualTo("DECLINED");
        assertThat(a.get("cause_kind").isNull()).isTrue();
        assertThat(texts(a.get("missing_evidence"), "kind")).contains("revision");
        assertThat(a.get("review_question").asText()).contains("no ready replica");
    }
}
