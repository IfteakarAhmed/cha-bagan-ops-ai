package com.chabagan.ops.app.slo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.chabagan.ops.app.ingest.PathResolver;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * R1 against the acceptance numbers in tests/acceptance/cases-part1.json, for both readings (Part I as written and the
 * Section 17 corrected one). No record IDs or scenario letters are hard-coded: cases, fixture files and rule ids all
 * come from the case file and from the configuration. Needs the compose database.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SliGoldenTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final double REL = 0.005;   // the case file rounds, e.g. 6.98x is written as 7

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EventLogProbe probe;
    @Value("${ops.slo.path}")
    String sloPath;

    @BeforeEach
    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM datasets");
        jdbc.execute("TRUNCATE events");
    }

    static JsonNode cases() throws Exception {
        return MAPPER.readTree(Files.readString(PathResolver.resolve("tests/acceptance/cases-part1.json")));
    }

    static List<Arguments> goldenCases() throws Exception {
        List<Arguments> out = new ArrayList<>();
        for (JsonNode c : cases().get("cases")) {
            if (!c.has("user_visible")) {
                continue;   // F-H state behaviour, not indicator numbers
            }
            out.add(Arguments.of(c.get("id").asText() + " as written", c, false));
            out.add(Arguments.of(c.get("id").asText() + " corrected", c, true));
        }
        return out;
    }

    private JsonNode json(MvcResult r) throws Exception {
        return MAPPER.readTree(r.getResponse().getContentAsString());
    }

    private String replay(String fixture, boolean corrected) throws Exception {
        String file = corrected ? "corrected/" + fixture : fixture;
        return json(mvc.perform(post("/scenarios/replay").param("file", file)).andReturn()).get("dataset_id").asText();
    }

    private JsonNode indicator(String dataset) throws Exception {
        MvcResult r = mvc.perform(get("/scenarios/" + dataset + "/indicator")).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        return json(r).get("services").get(0).get("indicator");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("goldenCases")
    void matchesTheAcceptanceNumbers(String name, JsonNode c, boolean corrected) throws Exception {
        JsonNode excluded = c.has("excluded") ? c.get("excluded") : MAPPER.createObjectNode();
        JsonNode visible = c.get("user_visible");
        JsonNode fix = corrected ? c.get("corrected") : null;
        long errors = visible.get("errors").asLong();
        long total = visible.get("total").asLong();
        double rate = visible.get("error_rate").asDouble();
        double burn = visible.get("burn_rate").asDouble();
        if (fix != null && fix.has("user_visible")) {
            JsonNode v = fix.get("user_visible");
            errors = v.get("errors").asLong();
            total = v.get("total").asLong();
            burn = v.get("burn_rate").asDouble();
            rate = (double) errors / total;
        }

        JsonNode r = indicator(replay(c.get("fixture").asText(), corrected));

        // the exclusion table: per rule, on the request rows AND on the metric series
        for (JsonNode x : r.get("requests").get("rules")) {
            String rule = x.get("rule").asText();
            long expected = fix != null && fix.has("excluded") && fix.get("excluded").has(rule)
                    ? fix.get("excluded").get(rule).asLong() : excluded.has(rule) ? excluded.get(rule).asLong() : 0;
            assertThat(removed(r.get("requests"), rule)).as("rows: " + rule).isEqualTo(expected);
            assertThat(removed(r.get("metrics"), rule)).as("metrics: " + rule).isEqualTo(expected);
            assertThat(removedText(r.get("requests"), rule)).startsWith("removed ");
        }
        for (var it = excluded.fieldNames(); it.hasNext();) {
            assertThat(removed(r.get("requests"), it.next())).isGreaterThanOrEqualTo(0);   // every named rule is in the table
        }
        // user-visible indicator and burn rate
        JsonNode uv = r.get("user_visible");
        assertThat(uv.get("errors").asLong()).isEqualTo(errors);
        assertThat(uv.get("total").asLong()).isEqualTo(total);
        assertThat(uv.get("error_rate").asDouble()).isCloseTo(rate, org.assertj.core.data.Percentage.withPercentage(REL * 100));
        assertThat(uv.get("burn_rate").asDouble()).isCloseTo(burn, org.assertj.core.data.Percentage.withPercentage(REL * 100));
        // raw population (only where the case file's raw numbers belong to the reading under test)
        if (fix == null) {
            assertThat(r.get("requests").get("raw").get("total").asLong()).isEqualTo(c.get("requests").asLong());
            assertThat(r.get("requests").get("raw").get("errors").asLong()).isEqualTo(c.get("raw_errors").asLong());
        }
        // two independent paths, cross-checked: they must agree, and nothing is hidden if they do not
        assertThat(r.get("cross_check").get("comparable").asBoolean()).isTrue();
        assertThat(r.get("cross_check").get("match").asBoolean()).as(r.get("cross_check").toString()).isTrue();
        // the decision follows the configured ladder: with the rate held (extrapolate) a tier fires when burn reaches its factor
        List<Integer> expectedTiers = new ArrayList<>();
        for (JsonNode t : json(mvc.perform(get("/slo")).andReturn()).get("burn_rate_ladder")) {
            if (burn >= t.get("factor").asDouble()) {
                expectedTiers.add(t.get("tier").asInt());
            }
        }
        List<Integer> firing = new ArrayList<>();
        r.get("ladder").get("decision").get("firing_tiers").forEach(n -> firing.add(n.asInt()));
        assertThat(firing).isEqualTo(expectedTiers);
        assertThat(r.get("ladder").get("decision").get("fires").asBoolean()).isEqualTo(!expectedTiers.isEmpty());
        assertThat(r.get("ladder").get("decision").get("assumption_used").asText()).isEqualTo("extrapolate");
        assertThat(r.get("ladder").get("extrapolate")).isNotNull();
        assertThat(r.get("ladder").get("clean_prior")).isNotNull();
    }

    private static long removed(JsonNode path, String rule) {
        for (JsonNode x : path.get("rules")) {
            if (x.get("rule").asText().equals(rule)) {
                return x.get("removed").asLong();
            }
        }
        throw new AssertionError("rule " + rule + " missing from " + path.get("path"));
    }

    private static String removedText(JsonNode path, String rule) {
        for (JsonNode x : path.get("rules")) {
            if (x.get("rule").asText().equals(rule)) {
                return x.get("explanation").asText();
            }
        }
        return "";
    }

    @Test
    void changingTheObjectiveRecomputesBurnBudgetAndTiersFromStoredData() throws Exception {
        String ds = replay("scenario-A.compact.json", true);
        int rowsBefore = jdbc.queryForObject("SELECT count(*) FROM request_observations", Integer.class);
        JsonNode strict = indicator(ds);
        assertThat(strict.get("objective").asDouble()).isEqualTo(0.999);
        assertThat(strict.get("user_visible").get("burn_rate").asDouble()).isCloseTo(142.0, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(strict.get("ladder").get("decision").get("firing_tiers")).hasSize(4);

        MvcResult put = mvc.perform(put("/slo").contentType("application/json").content("{\"objective\":0.99}")
                .header("X-Actor", "rony").header("X-Role", "sre")).andReturn();
        assertThat(put.getResponse().getStatus()).as(put.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode putBody = json(put);
        assertThat(putBody.get("services").get(0).get("objective").asDouble()).isEqualTo(0.99);
        assertThat(putBody.get("recomputed")).hasSize(1);   // the stored dataset, recomputed in the same call

        JsonNode loose = indicator(ds);
        assertThat(loose.get("objective").asDouble()).isEqualTo(0.99);
        assertThat(loose.get("user_visible").get("burn_rate").asDouble()).isCloseTo(14.2, org.assertj.core.data.Offset.offset(1e-6));
        // 14.2x < 14.4x: tier 1 stops firing, tiers 2-4 still do
        assertThat(loose.get("ladder").get("decision").get("firing_tiers").toString()).isEqualTo("[2,3,4]");
        assertThat(loose.get("budget").get("allowed_failures").asDouble())
                .isCloseTo(10 * strict.get("budget").get("allowed_failures").asDouble(), org.assertj.core.data.Offset.offset(1e-3));
        // same stored data: nothing was re-ingested
        assertThat(jdbc.queryForObject("SELECT count(*) FROM request_observations", Integer.class)).isEqualTo(rowsBefore);

        // the change is in the history with its author
        JsonNode changed = probe.latest("slo_config_changed");
        assertThat(changed.get("actor").asText()).isEqualTo("rony");
        assertThat(changed.get("role").asText()).isEqualTo("sre");
        assertThat(changed.get("payload").get("before").get("services").get("payments-api").get("objective").asDouble()).isEqualTo(0.999);
        assertThat(changed.get("payload").get("after").get("services").get("payments-api").get("objective").asDouble()).isEqualTo(0.99);
    }

    @Test
    void theChangeSurvivesARestartAndIsSharedByAnotherInstance() throws Exception {
        replay("scenario-A.compact.json", true);
        mvc.perform(put("/slo").contentType("application/json")
                .content("{\"objective\":0.995,\"long_window_assumption\":\"clean_prior\",\"exclusions\":{\"canary-route\":false}}")).andReturn();
        SloConfigService fresh = probe.freshConfigService(sloPath);
        var c = fresh.current();
        assertThat(c.services().get("payments-api").objective()).isEqualTo(0.995);
        assertThat(c.longWindowAssumption().text()).isEqualTo("clean_prior");
        assertThat(c.exclusions().stream().filter(r -> r.id().equals("canary-route")).findFirst().orElseThrow().enabled()).isFalse();
    }

    @Test
    void theAssumptionDrivesTheDecisionAndBothAreAlwaysReturned() throws Exception {
        String ds = replay("scenario-A.compact.json", true);
        JsonNode ext = indicator(ds);
        assertThat(ext.get("ladder").get("decision").get("fires").asBoolean()).isTrue();

        mvc.perform(put("/slo").contentType("application/json").content("{\"long_window_assumption\":\"clean_prior\"}")).andReturn();
        JsonNode clean = indicator(ds);
        assertThat(clean.get("ladder").get("decision").get("assumption_used").asText()).isEqualTo("clean_prior");
        assertThat(clean.get("ladder").get("decision").get("fires").asBoolean()).isFalse();
        // Section 17 erratum 5: 11.8x on the 1 h window with a clean prior 55 minutes
        assertThat(clean.get("ladder").get("clean_prior").get("tiers").get(0).get("long_burn").asDouble())
                .isCloseTo(11.83, org.assertj.core.data.Offset.offset(0.01));
        assertThat(clean.get("ladder").get("extrapolate").get("firing_tiers")).hasSize(4);
        assertThat(clean.get("ladder").get("single_window").get("burn_rate").asDouble()).isCloseTo(142.0, org.assertj.core.data.Offset.offset(1e-6));
    }

    @Test
    void indicatorComputedIsRecordedFirstAndWhenChangedAndCarriesTheWholeStory() throws Exception {
        String ds = replay("scenario-D.compact.json", true);
        indicator(ds);
        indicator(ds);                       // identical result: not recorded again
        assertThat(probe.count("indicator_computed")).isEqualTo(1);

        JsonNode e = probe.latest("indicator_computed");
        JsonNode p = e.get("payload");
        assertThat(e.get("actor").asText()).isEqualTo("system");
        assertThat(e.get("role").asText()).isEqualTo("platform");
        assertThat(p.get("trigger").asText()).isEqualTo("request");
        assertThat(p.get("summary").asText()).contains("burn 40.00x");
        // the exclusion table: rule, removed count, explanation, and the indicator without each rule
        JsonNode retried = null;
        for (JsonNode row : p.get("exclusion_table")) {
            assertThat(row.has("rule") && row.has("removed") && row.has("explanation") && row.has("indicator_without_rule")).isTrue();
            if (row.get("removed").asLong() == 2400) {
                retried = row;
            }
        }
        assertThat(retried).isNotNull();
        assertThat(retried.get("explanation").asText()).startsWith("removed 2,400 requests: ");
        assertThat(retried.get("indicator_without_rule").get("total").asLong()).isEqualTo(32400);
        // both long-window assumptions, the decision, and which assumption was used
        assertThat(p.get("long_window").get("assumption_used").asText()).isEqualTo("extrapolate");
        assertThat(p.get("long_window").get("extrapolate").get("tiers")).hasSize(4);
        assertThat(p.get("long_window").get("clean_prior").get("tiers")).hasSize(4);
        assertThat(p.get("decision").get("fires").asBoolean()).isTrue();
        assertThat(p.get("decision").get("explanation").asText()).isNotBlank();

        // any PUT /slo records again, even if the numbers do not change
        mvc.perform(put("/slo").contentType("application/json").content("{\"objective\":0.999}")).andReturn();
        assertThat(probe.count("indicator_computed")).isEqualTo(2);
        assertThat(probe.latest("indicator_computed").get("payload").get("trigger").asText()).isEqualTo("slo_config_changed");
        // and a GET after that is again a no-op
        indicator(ds);
        assertThat(probe.count("indicator_computed")).isEqualTo(2);
    }

    @Test
    void invalidAndUnknownThingsAreRefusedWithTheStandardErrorBody() throws Exception {
        String ds = replay("scenario-A.compact.json", true);
        assertThat(status(put("/slo").contentType("application/json").content("{\"objective\":1.5}"))).isEqualTo(400);
        assertThat(status(put("/slo").contentType("application/json").content("{\"objective\":\"high\"}"))).isEqualTo(400);
        assertThat(status(put("/slo").contentType("application/json").content("{\"colour\":1}"))).isEqualTo(400);
        assertThat(status(put("/slo").contentType("application/json").content("{}"))).isEqualTo(400);
        assertThat(status(put("/slo").contentType("application/json").content("not json"))).isEqualTo(400);
        assertThat(status(put("/slo").contentType("application/json").content("{\"service\":\"fx-rates-cache\",\"objective\":0.99}"))).isEqualTo(404);
        assertThat(status(put("/slo").contentType("application/json").content("{\"exclusions\":{\"canary\":false}}"))).isEqualTo(404);
        MvcResult unknown = mvc.perform(get("/scenarios/" + ds + "/indicator").param("service", "no-such-service")).andReturn();
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(unknown).get("error").asText()).isEqualTo("UNKNOWN_REFERENCE");
        assertThat(json(unknown).get("detail").get("kind").asText()).isEqualTo("unknown_service");
        assertThat(status(get("/scenarios/nope/indicator"))).isEqualTo(404);
        // refused changes leave nothing in the history
        assertThat(probe.count("slo_config_changed")).isZero();
    }

    @Test
    void aServiceOffTheEdgePathHasNoUserVisibleIndicator() throws Exception {
        String ds = replay("scenario-A.compact.json", true);
        MvcResult r = mvc.perform(get("/scenarios/" + ds + "/indicator").param("service", "settlement-service")).andReturn();
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode s = json(r).get("services").get(0);
        assertThat(s.get("indicator").isNull()).isTrue();
        assertThat(s.get("reason").asText()).contains("internal metrics");
    }

    private int status(org.springframework.test.web.servlet.RequestBuilder b) throws Exception {
        return mvc.perform(b).andReturn().getResponse().getStatus();
    }
}
