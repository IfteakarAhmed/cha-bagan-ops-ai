package com.chabagan.ops.app.impact;

import static com.chabagan.ops.app.attribution.AttributionTestSupport.MAPPER;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.attribute;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.cases;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.correctedFixture;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.correctedFixtures;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.json;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.replay;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.texts;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * R3 on the corrected fixtures. Expectations come from data: the case file, the fixture's own context and series, the
 * configured ladder. No sha, record id or scenario letter appears here. Needs the compose database.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ImpactGoldenTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void clean() {
        AttributionTestSupport.clean(jdbc);
    }

    // ------------------------------------------------------------------------------------------------- helpers

    private JsonNode view(String fixture) throws Exception {
        return attribute(mvc, replay(mvc, "corrected/" + fixture));
    }

    private JsonNode indicator(String datasetId) throws Exception {
        MvcResult r = mvc.perform(get("/scenarios/" + datasetId + "/indicator").param("service", "payments-api")).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        return json(r).get("services").get(0).get("indicator");
    }

    private JsonNode slo() throws Exception {
        return json(mvc.perform(get("/slo")).andReturn());
    }

    private MvcResult patchIncident(String id, Object body, String actor) throws Exception {
        var b = patch("/incidents/" + id).contentType(MediaType.APPLICATION_JSON).content(MAPPER.writeValueAsString(body));
        if (actor != null) {
            b.header("X-Actor", actor).header("X-Role", "sre_oncall");
        }
        return mvc.perform(b).andReturn();
    }

    private static JsonNode caseFor(String fixture) throws Exception {
        for (JsonNode c : cases().get("cases")) {
            if (c.get("fixture").asText().equals(fixture)) {
                return c;
            }
        }
        throw new AssertionError(fixture);
    }

    /** Services that precede the nested branch holding {@code origin}, or the origin's own predecessors, in the edge path. */
    private static Set<String> callersFromEdgePath(JsonNode edgePath, String origin) {
        List<String> before = new ArrayList<>();
        for (JsonNode step : edgePath) {
            if (step.isArray()) {
                boolean in = false;
                for (JsonNode b : step) {
                    in |= b.asText().equals(origin);
                }
                if (in) {
                    return new HashSet<>(before);
                }
            } else if (step.asText().equals(origin)) {
                return new HashSet<>(before);
            } else {
                before.add(step.asText());
            }
        }
        return Set.of();
    }

    // ------------------------------------------------------------------------------ retry amplification (R3, errata 4)

    @Test
    void retryAmplificationIsComputedFromTheCountersAndChargedOnTheUserVisibleRateOnly() throws Exception {
        int seen = 0;
        for (JsonNode c : cases().get("cases")) {
            if (!c.path("corrected").has("attempts_per_failed_request")) {
                continue;
            }
            seen++;
            String fixture = c.get("fixture").asText();
            JsonNode v = view(fixture);
            JsonNode impact = v.get("impact");
            JsonNode r = impact.get("retry");
            JsonNode corrected = c.get("corrected");
            assertThat(r.get("available").asBoolean()).as(r.path("note").asText()).isTrue();
            assertThat(r.get("attempts_per_failed_request").asDouble()).isEqualTo(corrected.get("attempts_per_failed_request").asDouble(),
                    org.assertj.core.data.Offset.offset(0.0005));
            assertThat(r.get("failed_attempt_rate").asDouble()).isEqualTo(corrected.get("failed_attempt_rate").asDouble(),
                    org.assertj.core.data.Offset.offset(0.0005));
            assertThat(r.get("load_amplification").asDouble()).isEqualTo(corrected.get("load_amplification").asDouble(),
                    org.assertj.core.data.Offset.offset(0.005));

            // the counters it used are shown, with the series ids and the values the case file states
            JsonNode counters = r.get("counters");
            c.get("metrics").fieldNames().forEachRemaining(metric -> assertThat(counters).anySatisfy(k -> {
                assertThat(k.get("name").asText()).endsWith(metric);
                assertThat(k.get("value").asDouble()).isEqualTo(c.get("metrics").get(metric).asDouble());
                assertThat(k.get("series_ids")).isNotEmpty();
            }));
            for (JsonNode k : counters) {
                for (JsonNode id : k.get("series_ids")) {
                    boolean stored = false;
                    for (JsonNode m : correctedFixture(fixture).get("metric_series")) {
                        stored |= m.get("id").asText().equals(id.asText());
                    }
                    assertThat(stored).as("series " + id).isTrue();
                }
            }
            assertThat(r.get("rows_check").get("match").asBoolean()).as(r.get("rows_check").get("note").asText()).isTrue();
            assertThat(r.get("formulas")).hasSize(4);

            // internal and user-visible side by side; the budget is charged on the user-visible failures only
            JsonNode rates = impact.get("error_rates");
            JsonNode visible = c.get("user_visible");
            assertThat(rates.get("user_visible").get("errors").asLong()).isEqualTo(visible.get("errors").asLong());
            assertThat(rates.get("user_visible").get("total").asLong()).isEqualTo(visible.get("total").asLong());
            assertThat(rates.get("user_visible").get("error_rate").asDouble()).isEqualTo(visible.get("error_rate").asDouble(),
                    org.assertj.core.data.Offset.offset(0.0005));
            assertThat(rates.get("internal").get("error_rate").asDouble()).isEqualTo(corrected.get("failed_attempt_rate").asDouble(),
                    org.assertj.core.data.Offset.offset(0.0005));
            assertThat(rates.get("internal").get("errors").asLong()).isGreaterThan(visible.get("errors").asLong());
            JsonNode budget = indicator(v.get("dataset_id").asText()).get("budget");
            assertThat(budget.get("consumed_failures").asLong()).isEqualTo(visible.get("errors").asLong());
            assertThat(r.get("budget_charge").asText()).contains(String.format(Locale.US, "%,d of %,d", visible.get("errors").asLong(),
                    visible.get("total").asLong())).contains("not charged");
        }
        assertThat(seen).isPositive();
    }

    // ------------------------------------------------------------------------------------------- severity by scenario

    @Test
    void severityFollowsMeasuredBurnAndBlastRadiusNotCounts() throws Exception {
        JsonNode slo = slo();
        double pageFactor = slo.get("services").get(0).get("page_threshold").asDouble();
        JsonNode ladder = slo.get("burn_rate_ladder");
        double lowestFactor = 1e9;
        for (JsonNode t : ladder) {
            lowestFactor = Math.min(lowestFactor, t.get("factor").asDouble());
        }
        int sev1 = 0, sev2 = 0, sev3 = 0, unattributed = 0;
        for (String fixture : correctedFixtures()) {
            JsonNode c = caseFor(fixture);
            JsonNode f = correctedFixture(fixture);
            JsonNode v = view(fixture);
            JsonNode a = v.get("attribution");
            JsonNode sev = v.get("impact").get("severity");
            JsonNode ind = indicator(v.get("dataset_id").asText());
            double burn = ind.get("user_visible").get("burn_rate").asDouble();
            String why = fixture + ": " + sev.get("reason").asText();
            assertThat(v.get("severity").get("severity").asText()).as("stored severity").isEqualTo(sev.get("level").asText());
            assertThat(v.get("severity").get("severity_set_by").asText()).isEqualTo("platform");
            assertThat(sev.get("factors")).hasSize(4);

            if (a.get("status").asText().equals("DECLINED")) {
                unattributed++;
                assertThat(sev.get("level").asText()).as(why).isEqualTo("UNATTRIBUTED");
                if (ind.get("ladder").get("decision").get("fires").asBoolean()) {
                    assertThat(sev.get("reason").asText()).contains("the burn is real").contains("not downgraded");
                }
                continue;
            }
            switch (a.get("cause_kind").asText()) {
                case "CANARY_ROUTE", "WORKLOAD_INSTANCE" -> {
                    sev2++;
                    assertThat(sev.get("level").asText()).as(why).isEqualTo("SEV-2");
                    assertThat(burn).isLessThan(lowestFactor);
                }
                default -> {
                    if (burn >= pageFactor) {
                        sev1++;
                        assertThat(sev.get("level").asText()).as(why).isEqualTo("SEV-1");
                        assertThat(sev.get("reason").asText()).contains("extrapolate").contains("clean_prior");
                    } else if (burn >= lowestFactor) {
                        sev3++;
                        assertThat(sev.get("level").asText()).as(why).isEqualTo("SEV-3");
                        assertThat(sev.get("reason").asText()).startsWith("burning above ticket threshold, below page threshold");
                    }
                }
            }
            if (c.has("severity")) {
                assertThat(sev.get("level").asText()).as(why).isEqualTo(c.get("severity").asText());
            }
            // every fired tier, page or ticket, is a visible decision in the reason and in indicator_computed
            for (JsonNode fired : ind.get("ladder").get("decision").get("fired")) {
                assertThat(sev.get("reason").asText()).contains(fired.get("action").asText() + " tier " + fired.get("tier").asInt());
            }
            assertThat(f).isNotNull();
        }
        assertThat(sev1).as("page-burn scenarios").isPositive();
        assertThat(sev2).as("confined scenarios").isGreaterThanOrEqualTo(2);
        assertThat(sev3).as("ticket-only scenarios").isPositive();
        assertThat(unattributed).as("declined scenarios (the retry scenario names no cause; the failed-remediation one is now attributed)")
                .isPositive();
    }

    @Test
    void theAttributedScenarioWithAPageBurnStatesBothLongWindowAssumptions() throws Exception {
        JsonNode base = null;
        for (JsonNode c : cases().get("cases")) {
            if (c.has("attribution")) {
                base = c;
            }
        }
        JsonNode v = view(base.get("fixture").asText());
        JsonNode sev = v.get("impact").get("severity");
        assertThat(sev.get("level").asText()).isEqualTo("SEV-1");
        JsonNode ind = indicator(v.get("dataset_id").asText());
        double cleanPriorLong = ind.get("ladder").get("clean_prior").get("tiers").get(0).get("long_burn").asDouble();
        assertThat(sev.get("reason").asText()).contains("long_window_assumption extrapolate")
                .contains(String.format(Locale.US, "long window %.1fx", cleanPriorLong))
                .contains("under clean_prior");
        // the threshold is shown
        assertThat(sev.get("reason").asText()).contains(String.format(Locale.US, "needs %.1fx",
                ind.get("ladder").get("extrapolate").get("tiers").get(0).get("factor").asDouble()));
    }

    @Test
    void everyFiredTierIsInTheIndicatorEventWithItsAction() throws Exception {
        String ds = replay(mvc, "corrected/" + correctedFixtures().get(0));
        attribute(mvc, ds);
        JsonNode payload = MAPPER.readTree(jdbc.queryForObject(
                "SELECT payload::text FROM events WHERE type = 'indicator_computed' ORDER BY id DESC LIMIT 1", String.class));
        JsonNode decision = payload.get("decision");
        assertThat(decision.get("fires").asBoolean()).isTrue();
        assertThat(decision.get("fired")).hasSize(decision.get("firing_tiers").size());
        Set<String> actions = new HashSet<>(texts(decision.get("fired"), "action"));
        assertThat(actions).containsExactlyInAnyOrder("page", "ticket");
        assertThat(payload.get("summary").asText()).contains("(ticket)").contains("(page)");
    }

    // -------------------------------------------------------------------------------------------------- blast radius

    @Test
    void theCrashedPodIsTheRadiusAndTheServiceIsNot() throws Exception {
        int seen = 0;
        for (String fixture : correctedFixtures()) {
            JsonNode f = correctedFixture(fixture);
            JsonNode pods = f.path("context").path("pods");
            if (!pods.isObject() || pods.isEmpty()) {
                continue;
            }
            seen++;
            String crashed = null;
            for (JsonNode m : f.get("metric_series")) {
                if (m.path("labels").has("pod") && m.get("value").asDouble() == 0) {
                    crashed = m.get("labels").get("pod").asText();
                }
            }
            String owner = pods.fieldNames().next();
            int replicas = pods.get(owner).size();
            JsonNode v = view(fixture);
            JsonNode radius = v.get("impact").get("blast_radius");
            assertThat(v.get("severity").get("severity").asText()).isEqualTo("SEV-2");
            assertThat(v.get("severity").get("severity_reason").asText()).contains(crashed);
            assertThat(radius.get("scope").asText()).isEqualTo("SINGLE_INSTANCE");
            assertThat(radius.get("instances").get(0).asText()).isEqualTo(crashed);
            assertThat(radius.get("services")).hasSize(1);
            assertThat(radius.get("services").get(0).get("service").asText()).isEqualTo(owner);
            assertThat(radius.get("services").get(0).get("limit").asText()).contains("1 of " + replicas);
            // no budget burn: user-visible burn below every tier
            assertThat(indicator(v.get("dataset_id").asText()).get("ladder").get("decision").get("fires").asBoolean()).isFalse();
            // stored on the incident
            String stored = jdbc.queryForObject("SELECT blast_radius::text FROM incidents WHERE incident_id = ?", String.class,
                    v.get("incident_id").asText());
            assertThat(stored).contains(crashed);
        }
        assertThat(seen).isPositive();
    }

    @Test
    void theRadiusFollowsTheCallDirectionAndNeverWidens() throws Exception {
        for (String fixture : correctedFixtures()) {
            JsonNode f = correctedFixture(fixture);
            JsonNode v = view(fixture);
            JsonNode radius = v.get("impact").get("blast_radius");
            List<String> services = texts(radius.get("services"), "service");
            Set<String> directoryOffEdge = new HashSet<>();
            for (JsonNode s : f.get("context").get("services")) {
                if (!s.get("edge_path").asBoolean()) {
                    directoryOffEdge.add(s.get("id").asText());
                }
            }
            // a service off the edge path (the near-duplicate cache, settlement, notification) is never in a radius
            // that does not call it: no radius here starts from an off-edge object
            assertThat(services).as(fixture).doesNotContainAnyElementsOf(directoryOffEdge);
            JsonNode origin = null;
            for (JsonNode s : radius.get("services")) {
                if (s.get("role").asText().equals("origin")) {
                    origin = s;
                }
            }
            assertThat(origin).as(fixture + " has an origin").isNotNull();
            String scope = radius.get("scope").asText();
            if (scope.equals("SERVICE_WIDE") || scope.equals("UNATTRIBUTED_OBSERVED")) {
                // origin plus exactly the services before it on the edge path: no siblings, no dependencies
                Set<String> expected = callersFromEdgePath(f.get("context").get("edge_path"), origin.get("service").asText());
                expected.add(origin.get("service").asText());
                if (services.size() > 1 || scope.equals("SERVICE_WIDE")) {
                    assertThat(new HashSet<>(services)).as(fixture).isEqualTo(expected);
                }
            }
            for (JsonNode na : radius.get("not_affected")) {
                assertThat(services).doesNotContain(na.get("service").asText());
                assertThat(na.get("reason").asText()).isNotBlank();
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------- history

    @Test
    void severityIsRecordedOnceAndNotRecordedAgainWhenUnchanged() throws Exception {
        String fixture = correctedFixtures().get(0);
        String ds = replay(mvc, "corrected/" + fixture);
        JsonNode first = attribute(mvc, ds);
        attribute(mvc, ds);
        String stream = "incident:" + first.get("incident_id").asText();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM events WHERE stream_id = ? AND type = 'severity_changed'",
                Integer.class, stream)).isEqualTo(1);
        JsonNode e = MAPPER.readTree(jdbc.queryForObject("SELECT payload::text FROM events WHERE stream_id = ? AND type = 'severity_changed'",
                String.class, stream));
        assertThat(e.get("before").get("severity").isNull()).isTrue();
        assertThat(e.get("after").get("severity").asText()).isEqualTo(first.get("severity").get("severity").asText());
        assertThat(e.get("reason").asText()).isEqualTo(first.get("severity").get("severity_reason").asText());
        assertThat(jdbc.queryForObject("SELECT actor FROM events WHERE stream_id = ? AND type = 'severity_changed'", String.class,
                stream)).isEqualTo("system");
    }

    // ---------------------------------------------------------------------------------------- report count is no input

    @Test
    void aFloodOfErrorLogsDoesNotRaiseTheSeverity() throws Exception {
        String fixture = null;
        for (String f : correctedFixtures()) {
            if (correctedFixture(f).path("context").path("pods").isObject() && !correctedFixture(f).path("context").path("pods").isEmpty()) {
                fixture = f;
            }
        }
        JsonNode f = correctedFixture(fixture);
        String pod = null;
        for (JsonNode m : f.get("metric_series")) {
            if (m.path("labels").has("pod") && m.get("value").asDouble() == 0) {
                pod = m.get("labels").get("pod").asText();
            }
        }
        String owner = f.get("context").get("pods").fieldNames().next();
        String ds = replay(mvc, "corrected/" + fixture);
        jdbc.update("""
                INSERT INTO log_lines (dataset_id, id, ts, service, level, message)
                SELECT ?, 'FLOOD-' || g, now(), ?, 'error', '{"msg":"boom","pod":"' || ? || '","code":500}'
                FROM generate_series(1, 5000) g""", ds, owner, pod);
        JsonNode v = attribute(mvc, ds);
        assertThat(v.get("severity").get("severity").asText()).isEqualTo("SEV-2");
        assertThat(v.get("impact").get("blast_radius").get("instances").get(0).asText()).isEqualTo(pod);
    }

    // ------------------------------------------------------------------------------------------------ stand-in label

    @Test
    void standInEvidenceIsLabelledWhereverItAppears() throws Exception {
        int standIns = 0;
        for (String fixture : correctedFixtures()) {
            JsonNode v = view(fixture);
            JsonNode a = v.get("attribution");
            boolean any = false;
            for (String kind : List.of("metrics", "logs", "spans")) {
                for (JsonNode e : a.get("evidence").get(kind)) {
                    boolean flag = e.get("stand_in").asBoolean();
                    any |= flag;
                    assertThat(e.get("what").asText().startsWith("STAND-IN")).as(fixture + " " + e).isEqualTo(flag);
                }
            }
            String note = jdbc.queryForObject("SELECT payload->>'note' FROM events WHERE stream_id = ? AND type IN "
                    + "('cause_attributed', 'cause_declined')", String.class, "incident:" + v.get("incident_id").asText());
            if (any) {
                standIns++;
                assertThat(a.get("summary").asText()).contains("stand-in evidence (weaker");
                assertThat(note).contains("stand-in evidence (weaker");
                assertThat(a.get("notes").toString()).contains("stand-in evidence");
                assertThat(a.get("missing_evidence")).anySatisfy(m -> assertThat(m.get("kind").asText()).isEqualTo("stats"));
            } else {
                assertThat(a.get("summary").asText()).doesNotContain("stand-in");
            }
        }
        assertThat(standIns).as("scenarios attributed on stand-in evidence").isPositive();
    }

    // ----------------------------------------------------------------------------------------------------- PATCH

    @Test
    void aPersonChangesTheSeverityWithAReasonAndItIsKept() throws Exception {
        JsonNode v = view(correctedFixtures().get(0));
        String id = v.get("incident_id").asText();
        String ds = v.get("dataset_id").asText();
        String computed = v.get("severity").get("severity").asText();
        String target = computed.equals("SEV-3") ? "SEV-2" : "SEV-3";

        MvcResult ok = patchIncident(id, java.util.Map.of("severity", target, "reason", "scoped to one customer segment"), "dana");
        assertThat(ok.getResponse().getStatus()).as(ok.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode body = json(ok);
        assertThat(body.get("recorded").asBoolean()).isTrue();
        assertThat(body.get("before").get("severity").asText()).isEqualTo(computed);
        assertThat(body.get("severity").asText()).isEqualTo(target);
        assertThat(body.get("severity_set_by").asText()).isEqualTo("dana");
        JsonNode event = MAPPER.readTree(jdbc.queryForObject(
                "SELECT payload::text FROM events WHERE stream_id = ? AND type = 'severity_changed' ORDER BY id DESC LIMIT 1",
                String.class, "incident:" + id));
        assertThat(event.get("before").get("severity").asText()).isEqualTo(computed);
        assertThat(event.get("after").get("severity").asText()).isEqualTo(target);
        assertThat(event.get("reason").asText()).isEqualTo("scoped to one customer segment");
        assertThat(jdbc.queryForObject("SELECT actor FROM events WHERE stream_id = ? AND type = 'severity_changed' ORDER BY id DESC LIMIT 1",
                String.class, "incident:" + id)).isEqualTo("dana");

        // a later computation does not overwrite a person's severity; it is shown beside it
        JsonNode again = attribute(mvc, ds);
        assertThat(again.get("severity").get("severity").asText()).isEqualTo(target);
        assertThat(again.get("severity").get("severity_set_by").asText()).isEqualTo("dana");
        assertThat(again.get("severity").get("computed_severity").asText()).isEqualTo(computed);

        // the same submission again: 200, nothing changes, the replay is recorded
        JsonNode replay = json(patchIncident(id, java.util.Map.of("severity", target, "reason", "scoped to one customer segment"), "dana"));
        assertThat(replay.get("replayed").asBoolean()).isTrue();
        assertThat(replay.get("recorded").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM events WHERE stream_id = ? AND type = 'severity_changed'", Integer.class,
                "incident:" + id)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM events WHERE stream_id = ? AND type = 'action_replayed'", Integer.class,
                "incident:" + id)).isEqualTo(1);
    }

    @Test
    void severityPatchValidatesInTheStatedOrder() throws Exception {
        JsonNode v = view(correctedFixtures().get(0));
        String id = v.get("incident_id").asText();
        // fields first: even an unknown incident answers 400 for a missing reason
        MvcResult noReason = patchIncident("INC-9999", java.util.Map.of("severity", "SEV-2"), "dana");
        assertThat(noReason.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(noReason).get("error").asText()).isEqualTo("INVALID_INPUT");
        assertThat(json(noReason).get("detail").get("field").asText()).isEqualTo("reason");
        assertThat(patchIncident(id, java.util.Map.of("reason", "x"), "dana").getResponse().getStatus()).isEqualTo(400);
        MvcResult unattributed = patchIncident(id, java.util.Map.of("severity", "UNATTRIBUTED", "reason", "x"), "dana");
        assertThat(unattributed.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(unattributed).get("error").asText()).isEqualTo("INVALID_INPUT");
        assertThat(patchIncident(id, java.util.Map.of("severity", "SEV-9", "reason", "x"), "dana").getResponse().getStatus()).isEqualTo(400);
        assertThat(json(patchIncident(id, java.util.Map.of("severity", "SEV-2", "reason", "x"), null)).get("detail").get("field").asText())
                .isEqualTo("actor");
        // then identifiers
        MvcResult unknown = patchIncident("INC-9999", java.util.Map.of("severity", "SEV-2", "reason", "x"), "dana");
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(unknown).get("error").asText()).isEqualTo("UNKNOWN_REFERENCE");
        // nothing was recorded by the refused calls
        assertThat(jdbc.queryForObject("SELECT count(*) FROM events WHERE stream_id = ? AND type = 'severity_changed'", Integer.class,
                "incident:" + id)).isEqualTo(1);
    }
}
