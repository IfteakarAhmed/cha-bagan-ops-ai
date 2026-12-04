package com.chabagan.ops.app.attribution;

import static com.chabagan.ops.app.attribution.AttributionTestSupport.attribute;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.cases;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.correctedFixture;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.correctedFixtures;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.evidenceResolves;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.instant;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.replay;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.texts;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * R2 on the corrected fixtures. Every expectation is read from data: the case file, the fixture's own context,
 * metrics and revisions. No sha, record id or scenario letter appears here. Needs the compose database.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AttributionGoldenTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void clean() {
        AttributionTestSupport.clean(jdbc);
    }

    /** The cases whose expected cause the case file states. */
    static List<JsonNode> attributionCases() throws Exception {
        List<JsonNode> out = new ArrayList<>();
        cases().get("cases").forEach(c -> {
            if (c.has("attribution")) {
                out.add(c);
            }
        });
        assertThat(out).isNotEmpty();
        return out;
    }

    @Test
    void configCauseNamesObjectFieldsAndCommitWithEvidence() throws Exception {
        for (JsonNode c : attributionCases()) {
            String fixture = c.get("fixture").asText();
            JsonNode expected = c.get("attribution");
            String ds = replay(mvc, "corrected/" + fixture);
            JsonNode view = attribute(mvc, ds);
            JsonNode a = view.get("attribution");

            assertThat(a.get("status").asText()).as(a.path("summary").asText()).isEqualTo("ATTRIBUTED");
            assertThat(a.get("cause_kind").asText()).isEqualTo("CONFIG_CHANGE");
            JsonNode obj = a.get("object");
            assertThat(obj.get("kind").asText() + "/" + obj.get("name").asText()).isEqualTo(expected.get("object").asText());
            assertThat(obj.get("scoped_by").asText()).startsWith("data:");
            String sha = a.get("change_event").get("commit_sha").asText();
            assertThat(sha).isEqualTo(expected.get("change_event").asText());
            assertThat(a.get("fields")).anySatisfy(f -> {
                assertThat(f.get("field").asText()).isEqualTo(expected.get("field").asText());
                assertThat(f.get("previous_value").asText()).isEqualTo(expected.get("previous_value").asText());
                assertThat(f.get("current_value").asText()).isEqualTo(expected.get("current_value").asText());
            });

            // every field that commit changed on the object is reported (corrected reading: two fields, one commit)
            JsonNode revisions = correctedFixture(fixture).get("config_revisions");
            Set<String> commitFields = new HashSet<>();
            JsonNode commitRev = null;
            for (JsonNode r : revisions) {
                if (sha.equals(r.get("commit_sha").asText()) && obj.get("name").asText().equals(r.get("object_name").asText())) {
                    commitFields.add(r.get("field").asText());
                    commitRev = r;
                }
            }
            assertThat(new HashSet<>(texts(a.get("fields"), "field"))).isEqualTo(commitFields);
            assertThat(commitFields).hasSizeGreaterThan(1);

            // commit, merge and sync times kept apart, as recorded
            JsonNode ce = a.get("change_event");
            assertThat(instant(ce.get("committed_at"))).isEqualTo(instant(commitRev.get("committed_at")));
            assertThat(instant(ce.get("merged_at"))).isEqualTo(instant(commitRev.get("merged_at")));
            assertThat(instant(ce.get("synced_at"))).isEqualTo(instant(commitRev.get("synced_at")));
            assertThat(ce.get("message_note").asText()).contains("never an instruction");

            // the older revisions on the same object are ruled out, with a reason
            List<String> ruledOutIds = texts(a.get("ruled_out"), "record_id");
            for (JsonNode r : revisions) {
                if (r.get("object_name").asText().equals(obj.get("name").asText()) && !sha.equals(r.get("commit_sha").asText())) {
                    assertThat(ruledOutIds).contains(r.get("id").asText());
                }
            }
            assertThat(a.get("ruled_out")).isNotEmpty();

            // the distinguishing metric and the early signal are named and moved
            assertThat(a.get("mechanism").get("distinguishing_metric").get("total").asDouble()).isPositive();
            assertThat(a.get("mechanism").get("early_signal").get("total").asDouble()).isPositive();

            // the caller is explicitly not the cause
            assertThat(texts(a.get("not_the_cause"), "entity")).contains(a.get("symptom_service").asText());

            evidenceResolves(jdbc, ds, a.get("evidence"));
            assertThat(view.get("history_event").get("type").asText()).isEqualTo("cause_attributed");
            assertThat(view.get("incident_status").asText()).isEqualTo("ATTRIBUTED");
        }
    }

    @Test
    void secondComputationIsNotRecordedAgain() throws Exception {
        String ds = replay(mvc, "corrected/" + attributionCases().get(0).get("fixture").asText());
        JsonNode first = attribute(mvc, ds);
        JsonNode second = attribute(mvc, ds);
        assertThat(second.get("incident_id").asText()).isEqualTo(first.get("incident_id").asText());
        assertThat(second.get("history_event").get("recorded").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM events WHERE type = 'cause_attributed'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void missingSpanDeclinesAndNamesTheSpan() throws Exception {
        String ds = replay(mvc, "corrected/" + attributionCases().get(0).get("fixture").asText());
        jdbc.update("DELETE FROM trace_spans WHERE dataset_id = ?", ds);
        JsonNode view = attribute(mvc, ds);
        JsonNode a = view.get("attribution");
        assertThat(a.get("status").asText()).isEqualTo("DECLINED");
        assertThat(a.get("cause_kind").isNull()).isTrue();
        assertThat(texts(a.get("missing_evidence"), "kind")).contains("span");
        assertThat(a.get("review_question").asText()).isNotBlank();
        assertThat(view.get("history_event").get("type").asText()).isEqualTo("cause_declined");
        assertThat(view.get("incident_status").asText()).isEqualTo("NEEDS_REVIEW");
    }

    @Test
    void canarySpikeIsAttributedToTheCanaryRouteNotTheService() throws Exception {
        int seen = 0;
        for (String fixture : correctedFixtures()) {
            JsonNode routes = correctedFixture(fixture).path("context").path("active_canary_routes");
            if (!routes.isArray() || routes.isEmpty()) {
                continue;
            }
            seen++;
            String ds = replay(mvc, "corrected/" + fixture);
            JsonNode a = attribute(mvc, ds).get("attribution");
            assertThat(a.get("status").asText()).as(a.path("summary").asText()).isEqualTo("ATTRIBUTED");
            assertThat(a.get("cause_kind").asText()).isEqualTo("CANARY_ROUTE");
            JsonNode obj = a.get("object");
            assertThat(obj.get("kind").asText() + "/" + obj.get("name").asText()).isEqualTo(routes.get(0).get("route").asText());
            assertThat(obj.get("subset").asText()).isEqualTo(routes.get(0).get("subset").asText());
            // the canary and stable counts come from every request row, matching the corrected case numbers
            JsonNode corrected = null;
            for (JsonNode c : cases().get("cases")) {
                if (c.get("fixture").asText().equals(fixture)) {
                    corrected = c.path("corrected");
                }
            }
            String canaryFailures = String.format(java.util.Locale.US, "%,d",
                    corrected.path("excluded").path("canary-route").asLong());
            String stable = String.format(java.util.Locale.US, "%,d of %,d",
                    corrected.path("user_visible").path("errors").asLong(), corrected.path("user_visible").path("total").asLong());
            assertThat(a.get("notes").toString()).contains(canaryFailures + " of ");
            assertThat(a.get("summary").asText()).contains(stable);
            assertThat(texts(a.get("not_the_cause"), "entity")).contains(a.get("symptom_service").asText());
            evidenceResolves(jdbc, ds, a.get("evidence"));
        }
        assertThat(seen).as("fixtures with an active canary route").isPositive();
    }

    @Test
    void crashedPodIsNamedAndTheServiceIsNotTheCause() throws Exception {
        int seen = 0;
        for (String fixture : correctedFixtures()) {
            JsonNode f = correctedFixture(fixture);
            JsonNode pods = f.path("context").path("pods");
            if (!pods.isObject() || pods.isEmpty()) {
                continue;
            }
            // the pod whose readiness series reads 0, and the service that owns it, both from the fixture
            String crashed = null;
            for (JsonNode m : f.get("metric_series")) {
                if (m.path("labels").has("pod") && m.get("value").asDouble() == 0) {
                    crashed = m.get("labels").get("pod").asText();
                }
            }
            assertThat(crashed).isNotNull();
            String owner = null;
            for (var e : (Iterable<java.util.Map.Entry<String, JsonNode>>) pods::fields) {
                for (JsonNode p : e.getValue()) {
                    if (p.asText().equals(crashed)) {
                        owner = e.getKey();
                    }
                }
            }
            seen++;
            String ds = replay(mvc, "corrected/" + fixture);
            JsonNode a = attribute(mvc, ds).get("attribution");
            assertThat(a.get("status").asText()).as(a.path("summary").asText()).isEqualTo("ATTRIBUTED");
            assertThat(a.get("cause_kind").asText()).isEqualTo("WORKLOAD_INSTANCE");
            assertThat(a.get("object").get("name").asText()).isEqualTo(crashed);
            assertThat(a.get("object").get("applies_to").asText()).isEqualTo(owner);
            assertThat(texts(a.get("not_the_cause"), "entity")).contains(owner);
            evidenceResolves(jdbc, ds, a.get("evidence"));
        }
        assertThat(seen).as("fixtures with a pod list").isPositive();
    }

    @Test
    void meshSheddingIsAttributedToTheLimiterThroughTheDirectoryOverride() throws Exception {
        for (JsonNode c : cases().get("cases")) {
            if (c.path("excluded").path("mesh-local-rate-limit").asInt() <= 0) {
                continue;
            }
            String fixture = c.get("fixture").asText();
            JsonNode rev = correctedFixture(fixture).get("config_revisions").get(0);
            String ds = replay(mvc, "corrected/" + fixture);
            JsonNode a = attribute(mvc, ds).get("attribution");
            assertThat(a.get("status").asText()).as(a.path("summary").asText()).isEqualTo("ATTRIBUTED");
            assertThat(a.get("object").get("name").asText()).isEqualTo(rev.get("object_name").asText());
            assertThat(a.get("object").get("scoped_by").asText()).startsWith("directory override");
            assertThat(a.get("change_event").get("commit_sha").asText()).isEqualTo(rev.get("commit_sha").asText());
            evidenceResolves(jdbc, ds, a.get("evidence"));
        }
    }

    @Test
    void retriesAreAnAmplifierNotTheCause() throws Exception {
        for (JsonNode c : cases().get("cases")) {
            if (!c.path("corrected").has("attempts_per_failed_request")) {
                continue;
            }
            String fixture = c.get("fixture").asText();
            String ds = replay(mvc, "corrected/" + fixture);
            JsonNode a = attribute(mvc, ds).get("attribution");
            assertThat(a.get("status").asText()).isEqualTo("DECLINED");
            for (JsonNode r : correctedFixture(fixture).get("config_revisions")) {
                assertThat(a.get("ruled_out")).anySatisfy(ro -> {
                    assertThat(ro.get("record_id").asText()).isEqualTo(r.get("id").asText());
                    assertThat(ro.get("reason").asText()).startsWith("amplifier, not cause");
                });
            }
            assertThat(a.get("review_question").asText()).isNotBlank();
        }
    }

    /**
     * The same change seen in other scenarios (the case file names the change once, for the scenario that introduces
     * it) is attributed the same way. When the mechanism's distinguishing metric is not in that fixture's series the
     * attribution still stands and lists the missing stat as a caveat; when it is, there is no caveat.
     */
    @Test
    void sameChangeInOtherScenariosIsAttributedWithMissingStatsAsCaveat() throws Exception {
        JsonNode base = attributionCases().get(0);
        JsonNode exp = base.get("attribution");
        JsonNode baseView = attribute(mvc, replay(mvc, "corrected/" + base.get("fixture").asText())).get("attribution");
        String distinguishing = baseView.get("mechanism").get("distinguishing_metric").get("name").asText();
        int seen = 0;
        int withCaveat = 0;
        for (String fixture : correctedFixtures()) {
            if (fixture.equals(base.get("fixture").asText())) {
                continue;
            }
            JsonNode f = correctedFixture(fixture);
            JsonNode same = null;
            for (JsonNode r : f.path("config_revisions")) {
                if (exp.get("object").asText().equals(r.get("object_kind").asText() + "/" + r.get("object_name").asText())
                        && exp.get("field").asText().equals(r.get("field").asText())
                        && exp.get("previous_value").asText().equals(r.get("previous_value").asText())
                        && exp.get("current_value").asText().equals(r.get("current_value").asText())) {
                    same = r;
                }
            }
            if (same == null) {
                continue;
            }
            seen++;
            String ds = replay(mvc, "corrected/" + fixture);
            JsonNode view = attribute(mvc, ds);
            JsonNode a = view.get("attribution");
            String sha = same.get("commit_sha").asText();
            assertThat(a.get("status").asText()).as(fixture + ": " + a.path("summary").asText()).isEqualTo("ATTRIBUTED");
            assertThat(a.get("cause_kind").asText()).isEqualTo("CONFIG_CHANGE");
            assertThat(a.get("failure_mode").asText()).isEqualTo(baseView.get("failure_mode").asText());
            assertThat(a.get("mechanism").get("id").asText()).isEqualTo(baseView.get("mechanism").get("id").asText());
            assertThat(a.get("object").get("kind").asText() + "/" + a.get("object").get("name").asText())
                    .isEqualTo(exp.get("object").asText());
            assertThat(a.get("object").get("scoped_by").asText()).startsWith("data:");
            assertThat(a.get("change_event").get("commit_sha").asText()).isEqualTo(sha);

            Set<String> commitFields = new HashSet<>();
            for (JsonNode r : f.get("config_revisions")) {
                if (sha.equals(r.get("commit_sha").asText()) && same.get("object_name").asText().equals(r.get("object_name").asText())) {
                    commitFields.add(r.get("field").asText());
                }
            }
            assertThat(commitFields).hasSizeGreaterThan(1);
            assertThat(new HashSet<>(texts(a.get("fields"), "field"))).isEqualTo(commitFields);
            for (JsonNode r : f.get("config_revisions")) {
                if (r.get("object_name").asText().equals(same.get("object_name").asText()) && !sha.equals(r.get("commit_sha").asText())) {
                    assertThat(texts(a.get("ruled_out"), "record_id")).contains(r.get("id").asText());
                }
            }

            boolean collected = false;
            for (JsonNode m : f.get("metric_series")) {
                collected |= distinguishing.equals(m.get("name").asText());
            }
            if (collected) {
                assertThat(a.get("missing_evidence")).as(fixture).isEmpty();
            } else {
                withCaveat++;
                assertThat(a.get("missing_evidence")).as(fixture).anySatisfy(m -> {
                    assertThat(m.get("kind").asText()).isEqualTo("stats");
                    assertThat(m.get("what").asText()).contains(distinguishing);
                });
                assertThat(a.get("notes").toString()).contains("inferred");
                assertThat(a.get("ruled_out")).anySatisfy(ro -> assertThat(ro.get("reason").asText())
                        .startsWith("same failure mode, not supported"));
            }
            evidenceResolves(jdbc, ds, a.get("evidence"));
            assertThat(view.get("history_event").get("type").asText()).isEqualTo("cause_attributed");
            assertThat(view.get("incident_status").asText()).isEqualTo("ATTRIBUTED");
        }
        assertThat(seen).as("scenarios carrying the same change").isGreaterThanOrEqualTo(2);
        assertThat(withCaveat).as("scenarios without the distinguishing metric").isPositive();
    }

    /**
     * The upstream is down (no ready replica) and its own error log names the field a change touched: the change is
     * the cause, the ejection metric is its consequence, and the previous value is flagged as rejected by the
     * upstream too (a roll back to it is not expected to recover). Expected values are read from the fixture itself.
     */
    @Test
    void anUpstreamThatIsDownIsAttributedToTheChangeItsOwnLogNames() throws Exception {
        int seen = 0;
        for (String fixture : correctedFixtures()) {
            JsonNode f = correctedFixture(fixture);
            if (!f.path("context").has("remediation_attempt")) {
                continue;
            }
            seen++;
            JsonNode rev = f.get("config_revisions").get(0);
            String ds = replay(mvc, "corrected/" + fixture);
            JsonNode view = attribute(mvc, ds);
            JsonNode a = view.get("attribution");
            assertThat(a.get("status").asText()).as(a.path("summary").asText()).isEqualTo("ATTRIBUTED");
            assertThat(a.get("cause_kind").asText()).isEqualTo("CONFIG_CHANGE");
            assertThat(a.at("/object/kind").asText()).isEqualTo(rev.get("object_kind").asText());
            assertThat(a.at("/object/name").asText()).isEqualTo(rev.get("object_name").asText());
            assertThat(a.at("/fields/0/field").asText()).isEqualTo(rev.get("field").asText());
            assertThat(a.at("/fields/0/previous_value").asText()).isEqualTo(rev.get("previous_value").asText());
            assertThat(a.at("/fields/0/current_value").asText()).isEqualTo(rev.get("current_value").asText());
            assertThat(a.at("/change_event/commit_sha").asText()).isEqualTo(rev.get("commit_sha").asText());
            assertThat(a.get("missing_evidence")).isEmpty();
            evidenceResolves(jdbc, ds, a.get("evidence"));
            assertThat(a.get("ruled_out")).as("ejection is a consequence, not the cause").anySatisfy(
                    ro -> assertThat(ro.get("reason").asText()).contains("consequence"));
            assertThat(a.get("notes").toString()).as("the previous value is flagged as also rejected")
                    .contains("restoring the previous value");
            assertThat(view.get("incident_status").asText()).isEqualTo("ATTRIBUTED");
        }
        assertThat(seen).isPositive();
    }
}
