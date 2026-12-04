package com.chabagan.ops.app.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** Endpoint behaviour against the real fixtures. Needs the compose database. */
@SpringBootTest
@AutoConfigureMockMvc
class ReplayApiTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String CORRECTED_A = "corrected/scenario-A.compact.json";
    private static final String PART1_A = "scenario-A.compact.json";

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM datasets");
    }

    private ResultActions replay(String file) throws Exception {
        return mvc.perform(post("/scenarios/replay").param("file", file));
    }

    private JsonNode json(ResultActions r) throws Exception {
        return MAPPER.readTree(r.andReturn().getResponse().getContentAsString());
    }

    @Test
    void replayReturnsAShortStableDatasetId() throws Exception {
        replay(CORRECTED_A).andExpect(status().isOk()).andExpect(jsonPath("$.dataset_id").value("corrected-scenario-A"))
                .andExpect(jsonPath("$.status").value("loaded")).andExpect(jsonPath("$.scenario").value("A"));
        replay("advanced/variants/http2.json").andExpect(jsonPath("$.dataset_id").value("advanced-variants-http2"));
    }

    @Test
    void sameFileAgainIsANoOp() throws Exception {
        replay(CORRECTED_A).andExpect(jsonPath("$.status").value("loaded"));
        replay(CORRECTED_A).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("unchanged"))
                .andExpect(jsonPath("$.counts.request_observations").value(30000));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM request_observations", Integer.class)).isEqualTo(30000);
    }

    @Test
    void scenarioParameterAcceptsDatasetIdPathOrUnambiguousLabel() throws Exception {
        replay(CORRECTED_A).andExpect(status().isOk());
        for (String s : new String[] {"corrected-scenario-A", CORRECTED_A, "fixtures/" + CORRECTED_A, "A"}) {
            mvc.perform(get("/observations").param("scenario", s).param("kind", "log"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.dataset_id").value("corrected-scenario-A"))
                    .andExpect(jsonPath("$.total").value(3));
        }
    }

    @Test
    void anAmbiguousLabelIsRefusedAndListsTheCandidates() throws Exception {
        replay(CORRECTED_A);
        replay(PART1_A);
        mvc.perform(get("/observations").param("scenario", "A").param("kind", "log")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_INPUT")).andExpect(jsonPath("$.detail.kind").value("ambiguous_scenario"))
                .andExpect(jsonPath("$.detail.candidates.length()").value(2));
        mvc.perform(get("/observations").param("scenario", "scenario-A").param("kind", "revision"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2)); // Part I: two revisions
        mvc.perform(get("/observations").param("scenario", "corrected-scenario-A").param("kind", "revision"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3)); // corrected adds the pending-requests field
    }

    @Test
    void unknownScenarioIs404AndNothingIsGuessed() throws Exception {
        replay(CORRECTED_A);
        mvc.perform(get("/observations").param("scenario", "corrected-scenario-B").param("kind", "log"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error").value("UNKNOWN_REFERENCE")).andExpect(jsonPath("$.detail.kind").value("unknown_scenario"));
        mvc.perform(get("/observations").param("scenario", "a").param("kind", "log")).andExpect(status().isNotFound());
    }

    @Test
    void validationOrderIsPresenceThenIdentifier() throws Exception {
        mvc.perform(get("/observations").param("kind", "log")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_INPUT")).andExpect(jsonPath("$.detail.kind").value("missing_parameter"));
        mvc.perform(get("/observations").param("scenario", "nope").param("kind", "bogus")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_INPUT")); // bad kind reported before the unknown scenario
        mvc.perform(get("/observations").param("scenario", "nope").param("kind", "log").param("limit", "0"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/scenarios/replay")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("INVALID_INPUT")).andExpect(jsonPath("$.detail.kind").value("missing_parameter"));
    }

    @Test
    void replayRejectsPathsOutsideFixturesAndNonFixtures() throws Exception {
        replay("../pom.xml").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("INVALID_INPUT")).andExpect(jsonPath("$.detail.kind").value("invalid_path"));
        replay("../../etc/passwd.json").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("INVALID_INPUT")).andExpect(jsonPath("$.detail.kind").value("invalid_path"));
        replay("/etc/passwd.json").andExpect(status().isBadRequest());
        replay("corrected/scenario-Z.compact.json").andExpect(status().isNotFound()).andExpect(jsonPath("$.error").value("UNKNOWN_REFERENCE")).andExpect(jsonPath("$.detail.kind").value("unknown_fixture"));
        replay("agentic/llm-faults.json").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.error").value("INVALID_INPUT")).andExpect(jsonPath("$.detail.kind").value("invalid_fixture"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM datasets", Integer.class)).isZero();
    }

    @Test
    void requestIdsAndTimestampsAreDerivedFromRowPositionAndWindow() throws Exception {
        replay(CORRECTED_A);
        JsonNode body = json(mvc.perform(get("/observations").param("scenario", "corrected-scenario-A")
                .param("kind", "request").param("limit", "2")));
        assertThat(body.get("total").asInt()).isEqualTo(30000);
        JsonNode first = body.get("items").get(0);
        assertThat(first.get("id").asText()).isEqualTo("REQ-00001");
        assertThat(first.get("timestamp").asText()).isEqualTo("2026-12-02T20:00:00Z"); // 02:00+06:00 stored as UTC
        assertThat(first.get("route").asText()).isEqualTo("/v1/payments/charge");
    }

    @Test
    void spansUseTheStableStatusCodeAttributeAndScrapeGapsAreKept() throws Exception {
        replay("advanced/scenario-I.json");
        JsonNode spans = json(mvc.perform(get("/observations").param("scenario", "advanced-scenario-I")
                .param("kind", "span").param("limit", "1000")));
        int withStable = 0;
        for (JsonNode s : spans.get("items")) {
            assertThat(s.get("attributes").has("http.status_code")).isFalse();
            if (s.get("attributes").has("http.response.status_code")) {
                withStable++;
            }
        }
        assertThat(withStable).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM metric_samples WHERE value IS NULL", Integer.class)).isPositive();
    }

    @Test
    void servicesListTheDirectoryAndReportUnknownOnesWithoutMappingThem() throws Exception {
        mvc.perform(get("/services")).andExpect(status().isOk()).andExpect(jsonPath("$.directory_source").value("config"))
                .andExpect(jsonPath("$.services[?(@.id=='fx-rates-service')].edge_path").value(true))
                .andExpect(jsonPath("$.services[?(@.id=='fx-rates-cache')].edge_path").value(false))
                .andExpect(jsonPath("$.services[?(@.id=='fx-rates-cache')].owner").value("TEAM-PLATFORM"));
        replay("advanced/variants/ambient-waypoint.json").andExpect(status().isOk())
                .andExpect(jsonPath("$.unknown_services[0]").value("ledger-service-waypoint"));
        mvc.perform(get("/services")).andExpect(jsonPath("$.services[?(@.id=='ledger-service-waypoint')].known").value(false))
                .andExpect(jsonPath("$.services[?(@.id=='ledger-service-waypoint')].owner[0]").doesNotExist())
                .andExpect(jsonPath("$.services[?(@.id=='ledger-service-waypoint')].edge_path[0]").doesNotExist());
        mvc.perform(get("/services").param("scenario", "advanced-variants-ambient-waypoint"))
                .andExpect(jsonPath("$.dataset_id").value("advanced-variants-ambient-waypoint"));
        mvc.perform(get("/services").param("scenario", "nope")).andExpect(status().isNotFound());
    }

    @Test
    void revisionsAreMatchedByExactPathOnly() throws Exception {
        replay("corrected/scenario-A.compact.json");
        mvc.perform(get("/revisions").param("path", "destinationrules/ledger-service.yaml")).andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].dataset_id").value("corrected-scenario-A"))
                .andExpect(jsonPath("$.results[0].revisions.length()").value(3))
                .andExpect(jsonPath("$.results[0].revisions[0].commit_sha").value("7c21e0b"));
        // the near-identical neighbour has no revisions in this dataset and is not substituted
        mvc.perform(get("/revisions").param("path", "destinationrules/fx-rates-service.yaml")).andExpect(status().isOk())
                .andExpect(jsonPath("$.results.length()").value(0));
        mvc.perform(get("/revisions").param("path", "destinationrules/ledger-service")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("UNKNOWN_REFERENCE")).andExpect(jsonPath("$.detail.kind").value("unknown_path"));
        mvc.perform(get("/revisions").param("path", "destinationrules/ledger-service.yaml").param("scenario", "nope"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error").value("UNKNOWN_REFERENCE")).andExpect(jsonPath("$.detail.kind").value("unknown_scenario"));
    }

    @Test
    void revisionsAlsoReturnGitChangeEventsFromTheAdvancedFiles() throws Exception {
        replay("advanced/scenario-I.json");
        mvc.perform(get("/revisions").param("path", "destinationrules/ledger-service.yaml").param("scenario", "I"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.results[0].change_events[0].source").value("git"));
    }

    @Test
    void scenariosListsEveryFixtureFileAndWhichAreLoaded() throws Exception {
        replay(CORRECTED_A);
        JsonNode body = json(mvc.perform(get("/scenarios")));
        int loaded = 0;
        boolean sawNonFixture = false;
        boolean sawA = false;
        for (JsonNode s : body.get("scenarios")) {
            if (s.get("loaded").asBoolean()) {
                loaded++;
                assertThat(s.get("path").asText()).isEqualTo(CORRECTED_A);
                assertThat(s.get("loaded_counts").get("request_observations").asInt()).isEqualTo(30000);
            }
            if (s.get("path").asText().equals("agentic/llm-faults.json")) {
                sawNonFixture = !s.get("replayable").asBoolean();
            }
            if (s.get("path").asText().equals(CORRECTED_A)) {
                sawA = s.get("dataset_id").asText().equals("corrected-scenario-A");
            }
        }
        assertThat(loaded).isEqualTo(1);
        assertThat(sawNonFixture).isTrue();
        assertThat(sawA).isTrue();
        assertThat(body.get("scenarios").size()).isGreaterThan(30);
    }
}
