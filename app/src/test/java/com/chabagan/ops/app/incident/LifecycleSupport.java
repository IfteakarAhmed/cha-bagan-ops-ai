package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.attribution.AttributionTestSupport.MAPPER;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.attribute;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.cases;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.json;
import static com.chabagan.ops.app.attribution.AttributionTestSupport.replay;
import static org.assertj.core.api.Assertions.assertThat;

import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Helpers for the lifecycle tests. No scenario letter or record id is written here: scenarios are found by behaviour. */
final class LifecycleSupport {

    static final String SRE = "SRE on call";            // display name, as the frontend sends it
    static final String PLATFORM = "platform_engineer";  // id
    static final String MANAGER = "eng_manager";
    static final String AGENT = "auto-agent";

    private LifecycleSupport() {
    }

    /** One replayed and attributed scenario: its dataset id and incident id. */
    record Opened(String datasetId, String incidentId, JsonNode view) {
    }

    private static final Map<String, String> FIXTURE_BY_STATUS = new java.util.HashMap<>();

    /**
     * A scenario of the case file whose generated attribution has the wanted status (ATTRIBUTED or DECLINED; a declined
     * one must also have a stored revision, so a reviewer can name a cause). Found by behaviour once per JVM, then
     * replayed alone, so a test sees exactly one incident.
     */
    static Opened open(MockMvc mvc, JdbcTemplate jdbc, String wantedStatus) throws Exception {
        if (!FIXTURE_BY_STATUS.containsKey(wantedStatus)) {
            for (JsonNode c : cases().get("cases")) {
                String fixture = c.get("fixture").asText();
                String ds = replay(mvc, "corrected/" + fixture);
                JsonNode view = attribute(mvc, ds);
                boolean revisions = jdbc.queryForObject("SELECT count(*) FROM config_revisions WHERE dataset_id = ?",
                        Long.class, ds) > 0;
                if (wantedStatus.equals(view.get("attribution").get("status").asText())
                        && (revisions || wantedStatus.equals("ATTRIBUTED"))) {
                    FIXTURE_BY_STATUS.put(wantedStatus, fixture);
                    break;
                }
            }
            AttributionTestSupport.clean(jdbc);
            assertThat(FIXTURE_BY_STATUS).as("a scenario with a " + wantedStatus + " attribution").containsKey(wantedStatus);
        }
        String ds = replay(mvc, "corrected/" + FIXTURE_BY_STATUS.get(wantedStatus));
        JsonNode view = attribute(mvc, ds);
        return new Opened(ds, view.get("incident_id").asText(), view);
    }

    static MvcResult send(MockMvc mvc, String method, String path, Object body, String role) throws Exception {
        var req = method.equals("PATCH")
                ? org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(path)
                : method.equals("PUT") ? org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(path)
                : org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path);
        req = req.contentType(MediaType.APPLICATION_JSON).content(MAPPER.writeValueAsString(body == null ? Map.of() : body))
                .header("X-Actor", "tester");
        if (role != null) {
            req = req.header("X-Role", role);
        }
        return mvc.perform(req).andReturn();
    }

    static MvcResult post(MockMvc mvc, String path, Object body, String role) throws Exception {
        return send(mvc, "POST", path, body, role);
    }

    static JsonNode ok(MvcResult r) throws Exception {
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(200);
        return json(r);
    }

    /** 202: the action was accepted and queued for the worker; nothing was applied yet. */
    static JsonNode accepted(MvcResult r) throws Exception {
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(202);
        return json(r);
    }

    /** Asserts the Section 12 error body and the catalogue code and status. */
    static JsonNode error(MvcResult r, int status, String code) throws Exception {
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(status);
        JsonNode b = json(r);
        assertThat(b.fieldNames()).toIterable().containsExactlyInAnyOrder("error", "message", "detail");
        assertThat(b.get("error").asText()).isEqualTo(code);
        assertThat(b.get("message").asText()).isNotBlank();
        return b;
    }

    static JsonNode getJson(MockMvc mvc, String path) throws Exception {
        return ok(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path)).andReturn());
    }

    static String status(MockMvc mvc, String incidentId) throws Exception {
        return getJson(mvc, "/incidents/" + incidentId).get("status").asText();
    }

    static List<String> types(MockMvc mvc, String incidentId) throws Exception {
        List<String> out = new java.util.ArrayList<>();
        getJson(mvc, "/incidents/" + incidentId + "/timeline").get("events").forEach(e -> out.add(e.get("type").asText()));
        return out;
    }

    /** The "from>to" of every status_changed event, in order. */
    static List<String> walk(MockMvc mvc, String incidentId) throws Exception {
        List<String> out = new java.util.ArrayList<>();
        for (JsonNode e : getJson(mvc, "/incidents/" + incidentId + "/timeline").get("events")) {
            if (e.get("type").asText().equals("status_changed")) {
                out.add(e.get("payload").get("from").asText() + ">" + e.get("payload").get("to").asText());
            }
        }
        return out;
    }

    static Map<String, Object> plan(String planId, Object... actions) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("plan_id", planId);
        p.put("summary", "restore the changed field");
        p.put("actions", List.of(actions));
        return p;
    }

    static Map<String, Object> action(String id, boolean approval) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("action_id", id);
        a.put("action", "roll_back");
        a.put("target", "some/object");
        a.put("requires_approval", approval);
        a.put("ladder_level", "roll back");
        return a;
    }

    static Map<String, Object> withAction(Map<String, Object> a, String action) {
        a.put("action", action);
        return a;
    }

    static Map<String, Object> run(String planId, String actionId, String key) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("plan_id", planId);
        a.put("action_id", actionId);
        a.put("action", "roll_back");
        a.put("target", "some/object");
        a.put("idempotency_key", key);
        return a;
    }
}
