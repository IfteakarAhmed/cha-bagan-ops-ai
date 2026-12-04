package com.chabagan.ops.app.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Replays every fixture file listed in the three index files and checks the stored record counts against
 * fixtures/index.json, fixtures/advanced/index.json and the files themselves. Needs the compose database.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ReplayCountsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path ROOT = PathResolver.resolve("fixtures");

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM datasets");
    }

    record Case(String path, String kind) {
        @Override
        public String toString() {
            return path;
        }
    }

    static Stream<Case> partOne() throws Exception {
        return files(ROOT.resolve("index.json"), "scenarios").stream().map(f -> new Case(f, "part1"));
    }

    static Stream<Case> corrected() throws Exception {
        return files(ROOT.resolve("corrected/index.json"), "scenarios").stream().map(f -> new Case("corrected/" + f, "corrected"));
    }

    static Stream<Case> advanced() throws Exception {
        List<Case> out = new ArrayList<>();
        files(ROOT.resolve("advanced/index.json"), "scenarios").forEach(f -> out.add(new Case("advanced/" + f, "advanced")));
        files(ROOT.resolve("advanced/index.json"), "variants").forEach(f -> out.add(new Case("advanced/" + f, "advanced")));
        return out.stream();
    }

    private static List<String> files(Path index, String section) throws Exception {
        List<String> out = new ArrayList<>();
        MAPPER.readTree(index.toFile()).path(section).forEach(e -> out.add(e.get("file").asText()));
        return out;
    }

    private JsonNode replay(String path) throws Exception {
        String body = mvc.perform(post("/scenarios/replay").param("file", path)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return MAPPER.readTree(body);
    }

    @ParameterizedTest(name = "part I {0}")
    @MethodSource("partOne")
    void partOneCountsMatchFixturesIndex(Case c) throws Exception {
        JsonNode expected = indexEntry(ROOT.resolve("index.json"), "scenarios", c.path()).get("counts");
        JsonNode actual = replay(c.path()).get("counts");
        for (String k : List.of("request_observations", "metric_series", "log_lines", "trace_spans", "config_revisions")) {
            assertThat(actual.get(k).asInt()).as(k).isEqualTo(expected.get(k).asInt());
        }
        assertThat(actual.get("metric_samples").asInt()).isEqualTo(expected.get("metric_series").asInt());
        assertThat(actual.get("change_events").asInt()).isZero();
    }

    @ParameterizedTest(name = "corrected {0}")
    @MethodSource("corrected")
    void correctedCountsMatchTheFileAndNeverFallBelowPartOne(Case c) throws Exception {
        // fixtures/corrected/index.json carries no counts: compare with the file itself and with Part I.
        JsonNode file = MAPPER.readTree(ROOT.resolve(c.path()).toFile());
        JsonNode actual = replay(c.path()).get("counts");
        assertThat(actual.get("request_observations").asInt()).isEqualTo(file.at("/request_observations/rows").size());
        assertThat(actual.get("metric_series").asInt()).isEqualTo(file.get("metric_series").size());
        assertThat(actual.get("log_lines").asInt()).isEqualTo(file.get("log_lines").size());
        assertThat(actual.get("trace_spans").asInt()).isEqualTo(file.get("trace_spans").size());
        assertThat(actual.get("config_revisions").asInt()).isEqualTo(file.get("config_revisions").size());

        JsonNode part1 = indexEntry(ROOT.resolve("index.json"), "scenarios", c.path().substring("corrected/".length())).get("counts");
        for (String k : List.of("request_observations", "metric_series", "log_lines", "trace_spans", "config_revisions")) {
            assertThat(actual.get(k).asInt()).as(k).isGreaterThanOrEqualTo(part1.get(k).asInt());
        }
    }

    @ParameterizedTest(name = "advanced {0}")
    @MethodSource("advanced")
    void advancedCountsMatchTheAdvancedIndex(Case c) throws Exception {
        JsonNode expected = indexEntryAny(ROOT.resolve("advanced/index.json"), c.path().substring("advanced/".length()))
                .get("counts");
        JsonNode r = replay(c.path());
        JsonNode actual = r.get("counts");
        int series = expected.get("counter_series").asInt();
        assertThat(actual.get("metric_series").asInt()).isEqualTo(series);
        assertThat(actual.get("metric_samples").asInt()).isEqualTo(series * expected.get("points_per_series").asInt());
        assertThat(actual.get("trace_spans").asInt()).isEqualTo(expected.get("otlp_spans").asInt());
        assertThat(actual.get("log_lines").asInt()).isEqualTo(expected.get("otlp_logs").asInt());
        assertThat(actual.get("change_events").asInt()).isEqualTo(expected.get("change_events").asInt());
        assertThat(actual.get("request_observations").asInt()).isZero();

        // the four change sources named by the index are the ones stored
        String body = mvc.perform(get("/observations").param("scenario", r.get("dataset_id").asText())
                .param("kind", "change").param("limit", "1000")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        Set<String> sources = new HashSet<>();
        MAPPER.readTree(body).get("items").forEach(i -> sources.add(i.get("source").asText()));
        Set<String> expectedSources = new HashSet<>();
        expected.get("change_sources").forEach(s -> expectedSources.add(s.asText()));
        assertThat(sources).isEqualTo(expectedSources);
        // no duplicates exist in the shipped fixtures
        r.get("duplicates_dropped").fields().forEachRemaining(e -> assertThat(e.getValue().asInt()).as(e.getKey()).isZero());
    }

    private static JsonNode indexEntry(Path index, String section, String file) throws Exception {
        for (JsonNode e : MAPPER.readTree(index.toFile()).path(section)) {
            if (e.get("file").asText().equals(file)) {
                return e;
            }
        }
        throw new AssertionError("no index entry for " + file + " in " + index);
    }

    private static JsonNode indexEntryAny(Path index, String file) throws Exception {
        JsonNode doc = MAPPER.readTree(index.toFile());
        for (String section : List.of("scenarios", "variants")) {
            for (JsonNode e : doc.path(section)) {
                if (e.get("file").asText().equals(file)) {
                    return e;
                }
            }
        }
        throw new AssertionError("no index entry for " + file);
    }

    @org.junit.jupiter.api.Test
    void everyIndexListsFilesToReplay() throws Exception {
        assertThat(partOne().count()).isPositive();
        assertThat(corrected().count()).isPositive();
        assertThat(advanced().count()).isGreaterThan(9); // scenarios I-Q plus the variants
    }
}
