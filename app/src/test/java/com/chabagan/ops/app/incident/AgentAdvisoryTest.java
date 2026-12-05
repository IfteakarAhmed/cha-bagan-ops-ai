package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.incident.LifecycleSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.chabagan.ops.app.agent.LlmCircuitBreaker;
import com.chabagan.ops.app.agent.StubLlm;
import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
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
 * Real language-model path against a STUB HTTP server (no provider, no key): the three advisory tasks are stored as
 * ai_assessment events beside the rules' reading, the guardrails reject bad replies by name, a disagreement flags
 * NEEDS_REVIEW with both readings, and failures fall back to rules with the input kept and the breaker open.
 * The key variable is HOME only because it is always set; the stub ignores its value.
 */
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=3")
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@AutoConfigureMockMvc
class AgentAdvisoryTest {

    static StubLlm stub;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws Exception {
        stub = new StubLlm();
        String yaml = Files.readString(Path.of("../config/agent.yaml").toAbsolutePath().normalize());
        yaml = yaml.replace("adapter: rules ", "adapter: llm   ")
                // whatever endpoint, key variable and timeout the committed config names, the test talks to its stub only
                .replaceFirst("base_url: \\S+", "base_url: " + stub.baseUrl())
                .replaceFirst("api_key_env: \\S+", "api_key_env: HOME")
                .replaceFirst("timeout_seconds: \\d+", "timeout_seconds: 1");
        Path f = Files.createTempFile("agent-advisory", ".yaml");
        Files.writeString(f, yaml);
        r.add("ops.agent.path", f::toString);
    }

    @AfterAll
    static void stop() {
        stub.close();
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    LlmCircuitBreaker breaker;

    @BeforeEach
    void clean() {
        AttributionTestSupport.clean(jdbc);
        breaker.reset();
        stub.reset();
    }

    private static final Pattern LIST = Pattern.compile("cite only ids from this list: \\[([^\\]]*)]");

    private static String firstId(String prompt) {
        Matcher m = LIST.matcher(prompt);
        return m.find() && !m.group(1).isBlank() ? m.group(1).split(",\\s*")[0] : "NONE";
    }

    private static String intent(String prompt, String reading, String cited) {
        return "{\"reading\":\"" + reading + "\",\"cited_evidence_ids\":[\"" + (cited == null ? firstId(prompt) : cited)
                + "\"],\"uncertainty_note\":\"stub\"}";
    }

    private static String mode(String prompt) {
        return prompt.contains("reset reason: overflow") ? "UO" : prompt.contains("no healthy upstream") ? "UH" : "unclear";
    }

    /** Valid replies for every call the agent makes; a test overrides one task by wrapping this. */
    static StubLlm.Response good(String prompt, String intentReading) {
        if (prompt.startsWith("Explain this attributed cause")) {
            return StubLlm.Response.ok("{\"summary\":\"stub explanation\",\"evidence\":[]}");
        }
        if (prompt.startsWith("Propose the next step")) {
            Matcher m = Pattern.compile("action=(\\S+) level=(.+?) target=(\\S+?)\\. Reason").matcher(prompt);
            m.find();
            return StubLlm.Response.ok("{\"action\":\"" + m.group(1) + "\",\"target\":\"" + m.group(3) + "\",\"ladder_level\":\"" + m.group(2)
                    + "\",\"evidence\":[],\"rationale\":\"stub\"}");
        }
        if (prompt.startsWith("Task: was this configuration change")) {
            return StubLlm.Response.ok(intent(prompt, intentReading, null));
        }
        if (prompt.startsWith("Task: these are raw proxy access-log lines")) {
            return StubLlm.Response.ok("{\"failure_mode\":\"" + mode(prompt) + "\",\"cited_log_ids\":[\"" + firstId(prompt) + "\"],\"reason\":\"stub\"}");
        }
        if (prompt.startsWith("Task: write a short operator narrative")) {
            return StubLlm.Response.ok("{\"known\":\"A limit changed.\",\"not_known\":\"Whether load grew.\",\"do_next\":\"Follow the ladder.\","
                    + "\"cited_evidence_ids\":[]}");
        }
        throw new IllegalStateException("unexpected prompt: " + prompt);
    }

    private JsonNode run(String incidentId) throws Exception {
        return ok(post(mvc, "/incidents/" + incidentId + "/agent/run", Map.of(), SRE));
    }

    private List<JsonNode> events(String incidentId, String type) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode e : getJson(mvc, "/incidents/" + incidentId + "/timeline").get("events")) {
            if (e.get("type").asText().equals(type)) {
                out.add(e.get("payload"));
            }
        }
        return out;
    }

    private static JsonNode task(List<JsonNode> assessments, String task) {
        return assessments.stream().filter(p -> p.get("task").asText().equals(task)).findFirst().orElseThrow();
    }

    @Test
    void modelReadingsAreStoredBesideTheRulesReadingAndNeverDecide() throws Exception {
        stub.behaviour = p -> good(p, "unclear");
        var inc = open(mvc, jdbc, "ATTRIBUTED");
        JsonNode r = run(inc.incidentId());

        assertThat(r.get("adapter").get("in_use").asText()).isEqualTo("llm");
        assertThat(r.get("adapter").get("is_language_model").asBoolean()).isTrue();
        List<JsonNode> a = events(inc.incidentId(), "ai_assessment");
        assertThat(a).extracting(p -> p.get("task").asText()).containsExactly("intent_assessment", "failure_mode_reading", "operator_narrative");
        for (JsonNode p : a) {
            assertThat(p.get("status").asText()).isEqualTo("accepted");
            assertThat(p.get("advisory").asBoolean()).isTrue();
            assertThat(p.get("decision_authority").asText()).isEqualTo("rules");
            assertThat(p.get("model").asText()).isEqualTo("stub-model-1");
            assertThat(p.get("adapter").asText()).isEqualTo("llm");
            assertThat(p.get("input_digest").asText()).hasSize(12);
            assertThat(p.get("tokens").asInt()).isEqualTo(42);
            assertThat(p.get("latency_ms").asLong()).isGreaterThanOrEqualTo(0);
            assertThat(p.get("output").isObject()).isTrue();
            assertThat(p.get("rules_reading").isObject()).isTrue();
        }
        assertThat(task(a, "intent_assessment").get("comparison").asText()).isEqualTo("undecided");     // model unclear: no contradiction
        assertThat(task(a, "failure_mode_reading").get("output").get("failure_mode").asText()).isEqualTo("UO");
        assertThat(task(a, "failure_mode_reading").get("comparison").asText()).isEqualTo("agree");      // rules read the structured flag: UO
        assertThat(task(a, "operator_narrative").get("comparison").asText()).isEqualTo("not_compared");

        // the model never saw the structured response flag
        for (var req : stub.requests) {
            assertThat(req.toString()).doesNotContain("response_flags");
        }
        // the decision path is unchanged: the ladder's plan, held, nothing executed
        assertThat(r.get("status").asText()).isNotEqualTo("NEEDS_REVIEW");
        assertThat(r.get("outcome").asText()).isIn("held_for_human", "proposed", "refused_and_escalated");
        List<String> types = types(mvc, inc.incidentId());
        assertThat(events(inc.incidentId(), "adapter_fallback")).as("no fallback expected").isEmpty();
        assertThat(types).contains("plan_proposed").doesNotContain("action_requested", "action_executed", "agent_output_rejected");
    }

    @Test
    void whenModelAndRulesDisagreeTheIncidentIsFlaggedNeedsReviewWithBothReadings() throws Exception {
        stub.behaviour = p -> good(p, "probable_mistake");
        var inc = open(mvc, jdbc, "ATTRIBUTED");
        JsonNode r = run(inc.incidentId());

        JsonNode intent = task(events(inc.incidentId(), "ai_assessment"), "intent_assessment");
        assertThat(intent.get("rules_reading").get("reading").asText()).as("rules read the 'hotfix' hint as deliberate").isEqualTo("deliberate_mitigation");
        assertThat(intent.get("output").get("reading").asText()).isEqualTo("probable_mistake");
        assertThat(intent.get("comparison").asText()).isEqualTo("disagree");
        assertThat(intent.get("manual_review").asBoolean()).isTrue();

        assertThat(r.get("outcome").asText()).isEqualTo("needs_review_model_disagreement");
        assertThat(r.get("status").asText()).isEqualTo("NEEDS_REVIEW");
        assertThat(r.get("what_i_did").asText()).contains("disagree").contains("probable_mistake").contains("deliberate_mitigation");
        assertThat(status(mvc, inc.incidentId())).isEqualTo("NEEDS_REVIEW");
        assertThat(types(mvc, inc.incidentId())).doesNotContain("plan_proposed", "action_requested", "action_executed");
    }

    @Test
    void invalidRepliesAreRejectedByTheOutputGuardrailRecordedAndNotUsed() throws Exception {
        stub.behaviour = p -> {
            if (p.startsWith("Task: was this configuration change")) {
                return StubLlm.Response.ok(intent(p, "probable_mistake", "CFG-INVENTED-9999"));
            }
            if (p.startsWith("Task: these are raw proxy access-log lines")) {
                return StubLlm.Response.ok("this is not json");
            }
            if (p.startsWith("Task: write a short operator narrative")) {
                return StubLlm.Response.ok("{\"known\":\"The cause is a limit change.\",\"not_known\":\"There is a 90% chance it recurs.\","
                        + "\"do_next\":\"Roll back.\",\"cited_evidence_ids\":[]}");
            }
            return good(p, "unclear");
        };
        var inc = open(mvc, jdbc, "ATTRIBUTED");
        JsonNode r = run(inc.incidentId());

        List<JsonNode> a = events(inc.incidentId(), "ai_assessment");
        assertThat(a).allSatisfy(p -> {
            assertThat(p.get("status").asText()).isEqualTo("rejected");
            assertThat(p.get("output").isNull()).isTrue();
            assertThat(p.get("manual_review").asBoolean()).isTrue();
            assertThat(p.get("rejected_by").asText()).isEqualTo("output");
        });
        List<String> faults = new ArrayList<>();
        events(inc.incidentId(), "agent_output_rejected").forEach(p -> faults.add(p.get("detail").get("fault").asText()));
        assertThat(faults).contains("invented_evidence_id", "malformed_json", "invented_probability");
        // rules keep the final say: no disagreement is manufactured from a rejected reply; the plan comes from the ladder
        assertThat(r.get("outcome").asText()).isIn("held_for_human", "proposed", "refused_and_escalated");
        assertThat(types(mvc, inc.incidentId())).contains("plan_proposed");
    }

    @Test
    void aSchemaViolationAnUnshownLogIdAndATooLongNarrativeAreRejected() throws Exception {
        String words = "word ".repeat(130).strip();
        stub.behaviour = p -> {
            if (p.startsWith("Task: was this configuration change")) {
                return StubLlm.Response.ok("{\"reading\":\"maybe\",\"cited_evidence_ids\":[],\"uncertainty_note\":\"x\"}");
            }
            if (p.startsWith("Task: these are raw proxy access-log lines")) {
                return StubLlm.Response.ok("{\"failure_mode\":\"UO\",\"cited_log_ids\":[\"LOG-NOT-SHOWN\"],\"reason\":\"x\"}");
            }
            if (p.startsWith("Task: write a short operator narrative")) {
                return StubLlm.Response.ok("{\"known\":\"" + words + "\",\"not_known\":\"n\",\"do_next\":\"d\",\"cited_evidence_ids\":[]}");
            }
            return good(p, "unclear");
        };
        var inc = open(mvc, jdbc, "ATTRIBUTED");
        run(inc.incidentId());
        List<String> faults = new ArrayList<>();
        events(inc.incidentId(), "agent_output_rejected").forEach(p -> faults.add(p.get("detail").get("fault").asText()));
        assertThat(faults).contains("schema", "invented_evidence_id", "narrative_too_long");
        assertThat(events(inc.incidentId(), "ai_assessment")).allSatisfy(p -> assertThat(p.get("status").asText()).isEqualTo("rejected"));
    }

    @Test
    void aRateLimitFallsBackToRulesKeepsTheInputMarksManualReviewAndOpensTheBreaker() throws Exception {
        stub.behaviour = p -> StubLlm.Response.status(429);
        var inc = open(mvc, jdbc, "ATTRIBUTED");
        JsonNode r = run(inc.incidentId());

        assertThat(r.get("adapter").get("in_use").asText()).isEqualTo("rules");
        assertThat(r.get("adapter").get("is_language_model").asBoolean()).isFalse();
        assertThat(r.get("adapter").get("fallback_active").asBoolean()).isTrue();
        assertThat(types(mvc, inc.incidentId())).contains("adapter_fallback", "plan_proposed");
        List<JsonNode> a = events(inc.incidentId(), "ai_assessment");
        assertThat(a).hasSize(3).allSatisfy(p -> {
            assertThat(p.get("status").asText()).isEqualTo("unavailable");
            assertThat(p.get("manual_review").asBoolean()).isTrue();
            assertThat(p.get("model").isNull()).isTrue();
            assertThat(p.get("reason").asText()).containsIgnoringCase("llm call failed");
            assertThat(p.get("rules_reading").isObject()).isTrue();
        });
        assertThat(task(a, "intent_assessment").get("input").get(0).get("message").asText()).as("the original input is kept").isNotBlank();

        // three failures (explain, intent, failure-mode) opened the breaker: the other calls never reached the network
        assertThat(stub.hits.get()).isEqualTo(3);
        JsonNode status = getJson(mvc, "/agent/status").get("adapter");
        assertThat(status.get("circuit_breaker").get("state").asText()).isEqualTo("open");
        assertThat(status.get("circuit_breaker").get("consecutive_failures").asInt()).isEqualTo(3);
        assertThat(status.get("in_use").asText()).isEqualTo("rules");
        assertThat(status.get("fallback_reason").asText()).containsIgnoringCase("circuit breaker open");
    }

    @Test
    void aTimeoutIsAFailureToo() throws Exception {
        stub.behaviour = p -> StubLlm.Response.slow("{}", 2500);
        var inc = open(mvc, jdbc, "ATTRIBUTED");
        run(inc.incidentId());
        List<JsonNode> a = events(inc.incidentId(), "ai_assessment");
        assertThat(a).hasSize(3).allSatisfy(p -> {
            assertThat(p.get("status").asText()).isEqualTo("unavailable");
            assertThat(p.get("reason").asText()).containsIgnoringCase("timeout");
        });
        assertThat(types(mvc, inc.incidentId())).contains("adapter_fallback");
    }
}
