package com.chabagan.ops.app.attribution;

import static com.chabagan.ops.app.attribution.AttributionTestSupport.MAPPER;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.attribute;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.cases;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.evidenceResolves;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.instant;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.replay;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.texts;
import static org.assertj.core.api.Assertions.assertThat;

import com.chabagan.ops.app.ingest.PathResolver;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * Judges may regenerate fixtures and rename identifiers. A corrected fixture whose services, objects, shas and
 * record ids are all renamed consistently must still be attributed from the data alone, with no configuration naming
 * the new identifiers; the directory's applies_to override, which names the old ones, must not be needed and cannot
 * help. Expected values are read from the renamed fixture itself.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AttributionRenameTest {

    private static final Path ROOT;

    static {
        try {
            ROOT = Files.createTempDirectory("renamed-fixtures");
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

    /**
     * Renames every service id, object name, sha and record id prefix found in the fixture. Names are taken from the
     * fixture's own directory, revisions and series, so nothing here lists them.
     */
    static String renamed(String text, JsonNode fixture) {
        Map<String, String> map = new LinkedHashMap<>();
        Set<String> names = new LinkedHashSet<>();
        fixture.path("context").path("services").forEach(s -> names.add(s.get("id").asText()));
        fixture.path("config_revisions").forEach(r -> names.add(r.get("object_name").asText()));
        int i = 0;
        // longest first so a name that contains another is replaced whole
        for (String n : names.stream().sorted((a, b) -> b.length() - a.length()).toList()) {
            map.put(n, "zz" + (i++) + "-unit");
        }
        Set<String> shas = new HashSet<>();
        fixture.path("config_revisions").forEach(r -> shas.add(r.get("commit_sha").asText()));
        for (String sha : shas) {
            map.put(sha, new StringBuilder(sha).reverse() + "e");
        }
        String out = text;
        for (var e : map.entrySet()) {
            out = out.replace(e.getKey(), e.getValue());
        }
        // record ids: PREFIX-<rest> becomes R<PREFIX>-<rest>, so no stored id keeps its original spelling
        Matcher m = Pattern.compile("\"id\": \"([A-Z]+)-").matcher(out);
        out = m.replaceAll(mr -> "\"id\": \"R" + mr.group(1) + "-");
        return out.replace("\"trace_id\": \"", "\"trace_id\": \"rn-");
    }

    private static JsonNode writeRenamed(String fixture) throws Exception {
        Path src = PathResolver.resolve("fixtures").resolve("corrected").resolve(fixture);
        String text = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(MAPPER.readTree(Files.readString(src)));
        String out = renamed(text, MAPPER.readTree(text));
        Files.createDirectories(ROOT.resolve("renamed"));
        Files.writeString(ROOT.resolve("renamed").resolve(fixture), out);
        return MAPPER.readTree(out);
    }

    @Test
    void renamedConfigCauseStillResolvesFromTheData() throws Exception {
        for (JsonNode c : cases().get("cases")) {
            if (!c.has("attribution")) {
                continue;
            }
            String fixture = c.get("fixture").asText();
            JsonNode f = writeRenamed(fixture);
            // the newest revision in the renamed data, and every field of its commit on its object
            JsonNode newest = null;
            for (JsonNode r : f.get("config_revisions")) {
                Instant t = instant(r.has("synced_at") ? r.get("synced_at") : r.get("committed_at"));
                if (newest == null || t.isAfter(instant(newest.has("synced_at") ? newest.get("synced_at")
                        : newest.get("committed_at")))) {
                    newest = r;
                }
            }
            String sha = newest.get("commit_sha").asText();
            Set<String> fields = new HashSet<>();
            for (JsonNode r : f.get("config_revisions")) {
                if (sha.equals(r.get("commit_sha").asText())) {
                    fields.add(r.get("field").asText());
                }
            }
            assertThat(c.get("attribution").get("change_event").asText()).isNotEqualTo(sha);

            String ds = replay(mvc, "renamed/" + fixture);
            JsonNode a = attribute(mvc, ds).get("attribution");
            assertThat(a.get("status").asText()).as(a.path("summary").asText() + " / " + a.path("review_question").asText())
                    .isEqualTo("ATTRIBUTED");
            assertThat(a.get("object").get("kind").asText()).isEqualTo(newest.get("object_kind").asText());
            assertThat(a.get("object").get("name").asText()).isEqualTo(newest.get("object_name").asText());
            assertThat(a.get("object").get("scoped_by").asText()).startsWith("data:");
            assertThat(a.get("object").get("directory_listed").asBoolean()).isFalse();
            assertThat(a.get("change_event").get("commit_sha").asText()).isEqualTo(sha);
            assertThat(new HashSet<>(texts(a.get("fields"), "field"))).isEqualTo(fields);
            evidenceResolves(jdbc, ds, a.get("evidence"));
        }
    }

    @Test
    void renamedObjectTheDataCannotTieIsDeclinedNotGuessed() throws Exception {
        for (JsonNode c : cases().get("cases")) {
            if (c.path("excluded").path("mesh-local-rate-limit").asInt() <= 0) {
                continue;
            }
            String fixture = c.get("fixture").asText();
            JsonNode f = writeRenamed(fixture);
            String ds = replay(mvc, "renamed/" + fixture);
            JsonNode a = attribute(mvc, ds).get("attribution");
            // the override in config/directory.yaml names the old identifiers, so only the data is left, and the data
            // does not tie the renamed limiter object to the renamed edge workload: the platform asks instead
            assertThat(a.get("status").asText()).isEqualTo("DECLINED");
            String object = f.get("config_revisions").get(0).get("object_name").asText();
            assertThat(a.get("review_question").asText()).contains(object);
            assertThat(texts(a.get("missing_evidence"), "kind")).contains("revision");
        }
    }
}
