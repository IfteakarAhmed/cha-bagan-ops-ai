package com.chabagan.ops.app.attribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.chabagan.ops.app.ingest.PathResolver;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Shared helpers for the R2 tests: replay, compute, read fixtures and the case file. No ids or letters are fixed. */
public final class AttributionTestSupport {

    public static final ObjectMapper MAPPER = new ObjectMapper();

    private AttributionTestSupport() {
    }

    public static void clean(JdbcTemplate jdbc) {
        jdbc.update("DELETE FROM datasets");
        jdbc.execute("TRUNCATE corrections, incidents, events");
        jdbc.execute("TRUNCATE outbox, idempotency_keys, sim_objects, sim_changes, git_prs");
    }

    public static JsonNode json(MvcResult r) throws Exception {
        return MAPPER.readTree(r.getResponse().getContentAsString());
    }

    public static String replay(MockMvc mvc, String file) throws Exception {
        MvcResult r = mvc.perform(post("/scenarios/replay").param("file", file)).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        return json(r).get("dataset_id").asText();
    }

    public static JsonNode attribute(MockMvc mvc, String datasetId) throws Exception {
        MvcResult r = mvc.perform(get("/scenarios/" + datasetId + "/attribution").header("X-Actor", "test-runner")
                .header("X-Role", "platform")).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        return json(r);
    }

    public static MvcResult review(MockMvc mvc, String incidentId, Object body) throws Exception {
        return review(mvc, incidentId, body, "sre_oncall");
    }

    public static MvcResult review(MockMvc mvc, String incidentId, Object body, String role) throws Exception {
        var req = post("/incidents/" + incidentId + "/attribution").contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(body));
        if (role != null) {
            req = req.header("X-Role", role);
        }
        return mvc.perform(req).andReturn();
    }

    public static JsonNode cases() throws Exception {
        return MAPPER.readTree(Files.readString(PathResolver.resolve("tests/acceptance/cases-part1.json")));
    }

    public static JsonNode correctedFixture(String fixture) throws Exception {
        return MAPPER.readTree(Files.readString(PathResolver.resolve("fixtures").resolve("corrected").resolve(fixture)));
    }

    /** Fixture files of fixtures/corrected listed by the case file. */
    public static List<String> correctedFixtures() throws Exception {
        List<String> out = new ArrayList<>();
        for (JsonNode c : cases().get("cases")) {
            Path p = PathResolver.resolve("fixtures").resolve("corrected").resolve(c.get("fixture").asText());
            if (Files.isRegularFile(p)) {
                out.add(c.get("fixture").asText());
            }
        }
        return out;
    }

    public static Instant instant(JsonNode n) {
        return n == null || n.isNull() ? null : OffsetDateTime.parse(n.asText()).toInstant();
    }

    public static List<String> texts(JsonNode array, String field) {
        List<String> out = new ArrayList<>();
        if (array != null) {
            array.forEach(e -> out.add(e.path(field).asText()));
        }
        return out;
    }

    /** Asserts every evidence id names a stored record of the dataset. */
    public static void evidenceResolves(JdbcTemplate jdbc, String datasetId, JsonNode evidence) {
        for (String kind : List.of("metrics", "logs", "spans")) {
            assertThat(evidence.get(kind)).as("evidence." + kind).isNotEmpty();
        }
        for (String id : texts(evidence.get("metrics"), "id")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM metric_series WHERE dataset_id = ? AND series_id = ?",
                    Integer.class, datasetId, id)).as("metric " + id).isEqualTo(1);
        }
        for (String id : texts(evidence.get("logs"), "id")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM log_lines WHERE dataset_id = ? AND id = ?",
                    Integer.class, datasetId, id)).as("log " + id).isEqualTo(1);
        }
        for (String id : texts(evidence.get("spans"), "id")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM trace_spans WHERE dataset_id = ? AND id = ?",
                    Integer.class, datasetId, id)).as("span " + id).isEqualTo(1);
        }
    }
}
