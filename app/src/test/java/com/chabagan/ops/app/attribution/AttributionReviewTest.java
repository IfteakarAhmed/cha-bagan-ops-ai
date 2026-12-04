package com.chabagan.ops.app.attribution;

import static com.chabagan.ops.app.attribution.AttributionTestSupport.attribute;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.cases;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.json;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.replay;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.review;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * POST /incidents/{id}/attribution: confirm, correct (stored with actor and reason), decline, and the Section 12
 * errors in validation order. Bodies are built from the computed attribution and the stored revisions.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AttributionReviewTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    String datasetId;
    String incidentId;
    JsonNode generated;

    @BeforeEach
    void setUp() throws Exception {
        AttributionTestSupport.clean(jdbc);
        String fixture = null;
        for (JsonNode c : cases().get("cases")) {
            if (c.has("attribution")) {
                fixture = c.get("fixture").asText();
                break;
            }
        }
        datasetId = replay(mvc, "corrected/" + fixture);
        JsonNode view = attribute(mvc, datasetId);
        incidentId = view.get("incident_id").asText();
        generated = view.get("attribution");
    }

    @AfterEach
    void tearDown() {
        AttributionTestSupport.clean(jdbc);
    }

    /** The Section 12 request shape, filled from the generated cause: no decision given, so it is inferred. */
    private Map<String, Object> sectionTwelveBody() {
        JsonNode f = generated.get("fields").get(0);
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("object_kind", generated.get("object").get("kind").asText());
        b.put("object_name", generated.get("object").get("name").asText());
        b.put("field", f.get("field").asText());
        b.put("previous_value", f.get("previous_value").asText());
        b.put("current_value", f.get("current_value").asText());
        b.put("change_event", generated.get("change_event").get("commit_sha").asText());
        b.put("actor", "sre-demo");
        b.put("ruled_out", List.of("upstream pod failure: replicas ready, no restarts in window"));
        return b;
    }

    private JsonNode latestEvent(String type) throws Exception {
        String s = jdbc.queryForObject("""
                SELECT json_build_object('actor', actor, 'role', role, 'payload', payload)::text FROM events
                WHERE type = ? AND stream_id = ? ORDER BY id DESC LIMIT 1""", String.class, type, "incident:" + incidentId);
        return AttributionTestSupport.MAPPER.readTree(s);
    }

    /** {@code kind} is the specific R2 error name, kept in {@code detail.kind} under the catalogue code. */
    private static void expectError(MvcResult r, int status, String kind) throws Exception {
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(status);
        JsonNode body = json(r);
        String code = kind.startsWith("unknown_") ? "UNKNOWN_REFERENCE" : kind.equals("invalid_transition")
                ? "INVALID_TRANSITION" : "INVALID_INPUT";
        assertThat(body.get("error").asText()).isEqualTo(code);
        assertThat(body.get("detail").get("kind").asText()).isEqualTo(kind);
        assertThat(body.has("message")).isTrue();
        assertThat(body.has("detail")).isTrue();
    }

    @Test
    void confirmWithTheSectionTwelveBody() throws Exception {
        MvcResult r = review(mvc, incidentId, sectionTwelveBody());
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode body = json(r);
        assertThat(body.get("decision").asText()).isEqualTo("confirm");
        assertThat(body.get("decision_state").asText()).isEqualTo("confirmed");
        JsonNode e = latestEvent("cause_attributed");
        assertThat(e.get("actor").asText()).isEqualTo("sre-demo");
        assertThat(e.get("payload").get("processing").asText()).isEqualTo("reviewed");
        assertThat(e.get("payload").get("ruled_out_added")).hasSize(1);
        // the generated event is still there: processing and decision are separate entries
        assertThat(jdbc.queryForObject("SELECT count(*) FROM events WHERE type = 'cause_attributed' AND stream_id = ?",
                Integer.class, "incident:" + incidentId)).isEqualTo(2);
        JsonNode view = attribute(mvc, datasetId);
        assertThat(view.get("review").get("decision_state").asText()).isEqualTo("confirmed");
    }

    @Test
    void correctionIsStoredWithActorAndReason() throws Exception {
        // another revision of the same object, from the stored history, as the operator's choice
        String path = generated.get("change_event").get("path").asText();
        JsonNode revs = json(mvc.perform(get("/revisions").param("path", path).param("scenario", datasetId)).andReturn())
                .get("results").get(0).get("revisions");
        String sha = generated.get("change_event").get("commit_sha").asText();
        JsonNode other = null;
        for (JsonNode rv : revs) {
            if (!sha.equals(rv.get("commit_sha").asText())) {
                other = rv;
            }
        }
        assertThat(other).isNotNull();
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("decision", "correct");
        b.put("object_kind", other.get("object_kind").asText());
        b.put("object_name", other.get("object_name").asText());
        b.put("field", other.get("field").asText());
        b.put("change_event", other.get("commit_sha").asText());
        b.put("actor", "platform-eng");
        b.put("reason", "the later commit only restated the earlier limit");
        MvcResult r = review(mvc, incidentId, b, "Platform engineer");   // the display name is accepted
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(json(r).get("decision_state").asText()).isEqualTo("corrected");

        Map<String, Object> row = jdbc.queryForMap("SELECT actor, role, reason, after::text AS after, before::text AS before "
                + "FROM corrections WHERE incident_id = ?", incidentId);
        assertThat(row.get("actor")).isEqualTo("platform-eng");
        assertThat(row.get("role")).isEqualTo("platform_engineer");   // recorded as the canonical role id
        assertThat(row.get("reason")).isEqualTo("the later commit only restated the earlier limit");
        assertThat((String) row.get("after")).contains(other.get("commit_sha").asText());
        assertThat((String) row.get("before")).contains(sha);
        JsonNode e = latestEvent("cause_attributed");
        assertThat(e.get("payload").get("decision_state").asText()).isEqualTo("corrected");
        assertThat(e.get("payload").has("before")).isTrue();
        assertThat(e.get("payload").has("after")).isTrue();
    }

    @Test
    void declineRecordsCauseDeclinedAndNeedsReview() throws Exception {
        MvcResult r = review(mvc, incidentId, Map.of("decision", "decline", "actor", "sre-demo",
                "reason", "evidence is only a correlation"));
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(json(r).get("status").asText()).isEqualTo("NEEDS_REVIEW");
        JsonNode e = latestEvent("cause_declined");
        assertThat(e.get("actor").asText()).isEqualTo("sre-demo");
        assertThat(e.get("payload").get("reason").asText()).isEqualTo("evidence is only a correlation");
    }

    @Test
    void errorsComeInValidationOrder() throws Exception {
        // field presence beats identifier resolution: missing actor on an unknown incident is a 400
        Map<String, Object> noActor = new LinkedHashMap<>(sectionTwelveBody());
        noActor.remove("actor");
        expectError(review(mvc, incidentId + "-nope", noActor), 400, "missing_field");
        expectError(review(mvc, incidentId, Map.of("decision", "approve", "actor", "x")), 400, "invalid_field");
        expectError(review(mvc, incidentId, Map.of("decision", "decline", "actor", "x")), 400, "missing_field");
        expectError(review(mvc, incidentId, Map.of("decision", "confirm", "actor", 7)), 400, "invalid_field");

        // identifiers: never substituted
        expectError(review(mvc, incidentId + "-nope", sectionTwelveBody()), 404, "unknown_incident");
        Map<String, Object> badSha = new LinkedHashMap<>(sectionTwelveBody());
        badSha.put("change_event", generated.get("change_event").get("commit_sha").asText() + "x");
        expectError(review(mvc, incidentId, badSha), 404, "unknown_change_event");
        Map<String, Object> badObject = new LinkedHashMap<>(sectionTwelveBody());
        badObject.put("object_name", generated.get("object").get("name").asText() + "-cache");
        expectError(review(mvc, incidentId, badObject), 404, "unknown_object");
        Map<String, Object> badEvidence = new LinkedHashMap<>(sectionTwelveBody());
        badEvidence.put("evidence_ids", List.of("NOT-A-RECORD"));
        expectError(review(mvc, incidentId, badEvidence), 404, "unknown_evidence");
        Map<String, Object> badValue = new LinkedHashMap<>(sectionTwelveBody());
        badValue.put("current_value", "not-the-recorded-value");
        expectError(review(mvc, incidentId, badValue), 422, "value_mismatch");
    }

    @Test
    void confirmingADeclinedAttributionIsAnInvalidTransition() throws Exception {
        jdbc.update("DELETE FROM trace_spans WHERE dataset_id = ?", datasetId);
        assertThat(attribute(mvc, datasetId).get("attribution").get("status").asText()).isEqualTo("DECLINED");
        expectError(review(mvc, incidentId, Map.of("decision", "confirm", "actor", "sre-demo")), 409, "invalid_transition");
        // nothing was written for the refused confirm
        assertThat(jdbc.queryForObject("SELECT count(*) FROM events WHERE stream_id = ? AND payload->>'processing' = 'reviewed'",
                Integer.class, "incident:" + incidentId)).isZero();
    }
}
