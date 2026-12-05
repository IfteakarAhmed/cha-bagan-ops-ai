package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.incident.LifecycleSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.chabagan.ops.app.ingest.PathResolver;
import com.chabagan.ops.app.remediation.git.GitRemediationAdapter;
import com.chabagan.ops.app.worker.ActionExecutor;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
 * B5 end to end on the real configuration with {@code ops.remediation.adapter=git}: the request only queues, the worker
 * runs the Git saga (branch, revert, pull request, CI, merge, sync) against a real temp repository, and the API shows
 * the pull request. The scenario is found by behaviour (an attributed incident whose first planned action is a roll
 * back); no scenario letter or record id is written here.
 */
@SpringBootTest
@AutoConfigureMockMvc
class GitRemediationEndToEndTest {

    private static Path root;
    private static Path gitopsYaml;
    private static String originalYaml;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws IOException {
        root = Files.createTempDirectory("managed-config-e2e");
        gitopsYaml = root.resolve("gitops.yaml");
        originalYaml = Files.readString(PathResolver.resolve("config/gitops.yaml"));
        Files.writeString(gitopsYaml, originalYaml);
        r.add("ops.remediation.adapter", () -> "git");
        r.add("ops.remediation.git.root", () -> root.resolve("repos").toString());
        r.add("ops.gitops.path", () -> gitopsYaml.toString());
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ActionExecutor worker;
    @Autowired
    GitRemediationAdapter git;

    @BeforeEach
    void clean() throws IOException {
        Files.writeString(gitopsYaml, originalYaml);
        AttributionTestSupport.clean(jdbc);
        git.resetSandbox();
    }

    private record Ready(String incident, String plan, String actionId, String action, String target) {
    }

    /** An attributed incident whose ladder plan starts with a roll back (the rung that changes the blamed object through Git). */
    private Ready rollBackReady() throws Exception {
        for (String fixture : AttributionTestSupport.correctedFixtures()) {
            String ds = AttributionTestSupport.replay(mvc, "corrected/" + fixture);
            JsonNode view = AttributionTestSupport.attribute(mvc, ds);
            if (!"ATTRIBUTED".equals(view.get("attribution").get("status").asText())) {
                AttributionTestSupport.clean(jdbc);
                continue;
            }
            String id = view.get("incident_id").asText();
            JsonNode planned = AttributionTestSupport.json(post(mvc, "/incidents/" + id + "/plans", Map.of(), PLATFORM));
            if (planned.has("plan") && planned.get("refusals").isEmpty() && "roll_back".equals(planned.get("plan").get("actions").get(0).get("action").asText())) {
                String plan = planned.get("plan_id").asText();
                if (planned.get("approval_required_for").size() > 0) {
                    ok(post(mvc, "/incidents/" + id + "/approvals", Map.of("plan_id", plan, "decision", "approve"), SRE));
                }
                JsonNode a = planned.get("plan").get("actions").get(0);
                return new Ready(id, plan, a.get("action_id").asText(), "roll_back", a.get("target").asText());
            }
            AttributionTestSupport.clean(jdbc);
        }
        throw new AssertionError("no scenario produced an executable roll back plan");
    }

    private static Map<String, Object> body(Ready r, String key) {
        Map<String, Object> m = run(r.plan(), r.actionId(), key);
        m.put("action", r.action());
        m.put("target", r.target());
        return m;
    }

    private List<String> types(String incident) throws Exception {
        List<String> out = new ArrayList<>();
        getJson(mvc, "/incidents/" + incident + "/timeline").get("events").forEach(e -> out.add(e.get("type").asText()));
        return out;
    }

    @Test
    void anApprovedRollBackIsAPullRequestThatIsReviewedMergedAndSynced() throws Exception {
        Ready r = rollBackReady();
        accepted(post(mvc, "/incidents/" + r.incident() + "/actions", body(r, "git-key-1"), SRE));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM git_prs", Long.class)).as("nothing is done in the request").isZero();
        assertThat(worker.drain()).isEqualTo(1);

        List<String> types = types(r.incident());
        assertThat(types).containsSubsequence("action_requested", "pr_opened", "ci_passed", "pr_merged", "sync_applied", "action_executed");
        assertThat(types).doesNotContain("remediation_compensated", "action_failed");

        JsonNode rem = getJson(mvc, "/incidents/" + r.incident() + "/remediation");
        assertThat(rem.get("pull_requests")).hasSize(1);
        JsonNode pr = rem.get("pull_requests").get(0);
        assertThat(pr.get("id").asText()).matches("PR-\\d{4}");
        assertThat(pr.get("branch").asText()).startsWith("revert/" + r.incident() + "-");
        assertThat(pr.get("status").asText()).isEqualTo("SYNCED");
        assertThat(pr.get("merge_status").asText()).isEqualTo("merged");
        assertThat(pr.get("ci").get("passed").asBoolean()).isTrue();
        assertThat(pr.get("diff").asText()).contains("diff --git").contains("@@");
        assertThat(pr.get("commit").get("revert").asText()).hasSize(40);
        assertThat(pr.get("commit").get("target_change_event").asText()).isNotBlank();
        assertThat(pr.get("sync").get("applied").asBoolean()).isTrue();
        assertThat(pr.get("sync").get("deployed_after").asText()).isEqualTo(pr.get("commit").get("merge").asText());
        assertThat(pr.get("body").asText()).contains(r.incident());

        // both labels, side by side: the remediation is implemented (git); the verification says how it was measured
        JsonNode labels = rem.get("labels");
        assertThat(labels.get("remediation").asText()).isEqualTo("implemented (git)");
        assertThat(labels.get("controller").asText()).isEqualTo("simulated");
        assertThat(labels.get("verification").asText()).matches("(measured|simulated) \\(.*\\)");
        JsonNode executed = null;
        for (JsonNode e : getJson(mvc, "/incidents/" + r.incident() + "/timeline").get("events")) {
            if (e.get("type").asText().equals("action_executed")) {
                executed = e.get("payload").get("outcome");
            }
        }
        assertThat(executed.get("label").asText()).isEqualTo("implemented");
        assertThat(executed.get("simulated").asBoolean()).isFalse();
        assertThat(executed.get("adapter").asText()).isEqualTo("git");

        // the incident view carries the pull request too
        JsonNode view = getJson(mvc, "/incidents/" + r.incident());
        assertThat(view.get("remediation").get("pull_requests").get(0).get("id").asText()).isEqualTo(pr.get("id").asText());

        // a replay of the applied action: 200 with the original outcome, one pull request, nothing new
        JsonNode replay = ok(post(mvc, "/incidents/" + r.incident() + "/actions", body(r, "git-key-1"), SRE));
        assertThat(replay.get("replayed").asBoolean()).isTrue();
        assertThat(worker.drain()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM git_prs", Long.class)).isEqualTo(1);
    }

    @Test
    void whenCiFailsTheSagaCompensatesAndThePersonIsHandedTheIncident() throws Exception {
        // rules under which every field name looks like a credential: the CI check fails for any revert
        Files.writeString(gitopsYaml, originalYaml.replaceAll("key_patterns:[^\\n]*\\n\\s*- [^\\n]*\\n", "key_patterns:\n        - \".\"\n"));
        Ready r = rollBackReady();
        accepted(post(mvc, "/incidents/" + r.incident() + "/actions", body(r, "git-key-ci"), SRE));
        assertThat(worker.drain()).isEqualTo(1);

        assertThat(types(r.incident())).containsSubsequence("action_requested", "pr_opened", "ci_failed", "remediation_compensated", "action_failed",
                "incident_escalated").doesNotContain("pr_merged", "sync_applied", "action_executed");
        assertThat(status(mvc, r.incident())).isEqualTo("ESCALATED");

        JsonNode pr = getJson(mvc, "/incidents/" + r.incident() + "/remediation").get("pull_requests").get(0);
        assertThat(pr.get("status").asText()).isEqualTo("CLOSED");
        assertThat(pr.get("merge_status").asText()).isEqualTo("not_merged");
        assertThat(pr.get("ci").get("passed").asBoolean()).isFalse();
        assertThat(pr.get("failure").get("kind").asText()).isEqualTo("ci_failed");
        assertThat(pr.get("failure").get("state_restored").asBoolean()).isTrue();
        assertThat(pr.get("failure").get("compensation")).extracting(n -> n.get("step").asText())
                .containsExactly("close_pull_request", "delete_branch", "restore_state");

        JsonNode failed = null;
        for (JsonNode e : getJson(mvc, "/incidents/" + r.incident() + "/timeline").get("events")) {
            if (e.get("type").asText().equals("incident_escalated")) {
                failed = e.get("payload");
            }
        }
        assertThat(failed.get("failure_kind").asText()).isEqualTo("ci_failed");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM git_prs", Long.class)).as("no second pull request").isEqualTo(1);
    }

    @Test
    void anUnknownIncidentHasNoRemediationAndIsNeverMappedToANeighbour() throws Exception {
        var res = mvc.perform(get("/incidents/INC-9999/remediation")).andReturn();
        assertThat(res.getResponse().getStatus()).isEqualTo(404);
    }
}
