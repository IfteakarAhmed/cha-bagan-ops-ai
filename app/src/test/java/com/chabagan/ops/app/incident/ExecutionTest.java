package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.incident.LifecycleSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.chabagan.ops.app.store.StoreHealth;
import com.chabagan.ops.app.worker.ActionExecutor;
import com.chabagan.ops.app.worker.WorkerFaults;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * R5 end to end on the real configuration: the request only queues, the worker is the only thing that executes, and
 * the effect is applied once whatever is replayed, raced, killed or refused. Scenario-agnostic: the plan comes from the
 * ladder and the expected values from the stored configuration revisions, never from a fixed id.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ExecutionTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ActionExecutor worker;
    @Autowired
    WorkerFaults faults;
    @MockitoSpyBean
    StoreHealth health;

    @BeforeEach
    @AfterEach
    void clean() {
        Mockito.reset(health);
        AttributionTestSupport.clean(jdbc);
    }

    /** An incident with a ladder plan that is ready to execute (approved when it needs approval). */
    private record Ready(String incident, String plan, String action, String actionId, String target) {
    }

    private Ready ready() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        JsonNode planned = ok(post(mvc, "/incidents/" + id + "/plans", Map.of(), PLATFORM));
        assertThat(planned.get("refusals")).isEmpty();
        String plan = planned.get("plan_id").asText();
        JsonNode a = planned.get("plan").get("actions").get(0);
        if (planned.get("approval_required_for").size() > 0) {
            ok(post(mvc, "/incidents/" + id + "/approvals", Map.of("plan_id", plan, "decision", "approve"), SRE));
        }
        return new Ready(id, plan, a.get("action").asText(), a.get("action_id").asText(), a.get("target").asText());
    }

    private static Map<String, Object> body(Ready r, String key) {
        Map<String, Object> m = run(r.plan(), r.actionId(), key);
        m.put("action", r.action());
        m.put("target", r.target());
        return m;
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private long events(String incident, String type) {
        return types(mvc, incident).stream().filter(type::equals).count();
    }

    private static List<String> types(MockMvc mvc, String id) {
        try {
            return LifecycleSupport.types(mvc, id);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    // ------------------------------------------------------------------------------------------------ replay

    @Test
    void aReplayHasOneEffectAndTwoRecordsAndTheBeforeAndAfterAreKept() throws Exception {
        Ready r = ready();
        String base = "/incidents/" + r.incident();
        JsonNode queued = accepted(post(mvc, base + "/actions", body(r, "key-1"), SRE));
        assertThat(queued.get("action_status").asText()).isEqualTo("QUEUED");
        assertThat(count("SELECT count(*) FROM sim_changes")).as("nothing is applied in the request").isZero();
        assertThat(count("SELECT count(*) FROM outbox WHERE status = 'QUEUED'")).isEqualTo(1);

        assertThat(worker.drain()).isEqualTo(1);
        long effect = count("SELECT count(*) FROM sim_changes WHERE kind = 'apply'");
        assertThat(effect).isGreaterThanOrEqualTo(1);

        JsonNode replay = ok(post(mvc, base + "/actions", body(r, "key-1"), SRE));
        assertThat(replay.get("replayed").asBoolean()).isTrue();
        assertThat(replay.get("outcome").get("result").asText()).isEqualTo("applied");
        assertThat(worker.drain()).isZero();
        assertThat(count("SELECT count(*) FROM sim_changes WHERE kind = 'apply'")).as("one effect").isEqualTo(effect);
        assertThat(events(r.incident(), "action_requested")).isEqualTo(1);
        assertThat(events(r.incident(), "action_executed")).isEqualTo(1);
        assertThat(events(r.incident(), "action_replayed")).as("the replay is recorded").isEqualTo(1);

        // the audit record: actor, approver, the evidence that justified it, the outcome with before and after
        JsonNode executed = null;
        for (JsonNode e : getJson(mvc, base + "/timeline").get("events")) {
            if (e.get("type").asText().equals("action_executed")) {
                executed = e;
            }
        }
        JsonNode p = executed.get("payload");
        assertThat(executed.get("actor").asText()).isEqualTo("tester");
        assertThat(p.get("executed_by").asText()).startsWith("worker-");
        assertThat(p.get("evidence").get("reason").asText()).isNotBlank();
        assertThat(p.get("evidence").get("attribution_evidence").isMissingNode()).isFalse();
        assertThat(p.get("gate")).isNotNull();
        for (JsonNode c : p.get("outcome").get("changes")) {
            String field = c.get("field").asText();
            if (!p.get("marker").asBoolean()) {
                Map<String, Object> rev = jdbc.queryForMap("SELECT previous_value, current_value FROM config_revisions WHERE field = ? "
                        + "ORDER BY committed_at DESC LIMIT 1", field);
                assertThat(c.get("before").asText()).isEqualTo(rev.get("current_value"));      // what the action replaced is kept
                assertThat(c.get("after").asText()).isEqualTo(rev.get("previous_value"));
                assertThat(jdbc.queryForObject("SELECT fields ->> ? FROM sim_objects", String.class, field)).isEqualTo(rev.get("previous_value"));
            }
            assertThat(count("SELECT count(*) FROM sim_changes WHERE field = ? AND before IS NOT DISTINCT FROM ?", field,
                    c.get("before").isNull() ? null : c.get("before").asText())).isGreaterThanOrEqualTo(1);
        }
        JsonNode status = getJson(mvc, base + "/actions/" + r.actionId());
        assertThat(status.get("status").asText()).isEqualTo("EXECUTED");
        assertThat(status.get("outcome").get("changes")).isNotEmpty();
        assertThat(walk(mvc, r.incident())).endsWith("EXECUTING>VERIFYING");
    }

    // ------------------------------------------------------------------------------------------------ parallel

    @Test
    void parallelSubmissionsWithOneKeyProduceExactlyOneEffect() throws Exception {
        Ready r = ready();
        String base = "/incidents/" + r.incident();
        int n = 16;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            results.add(pool.submit(() -> {
                go.await();
                return post(mvc, base + "/actions", body(r, "same-key"), SRE).getResponse().getStatus();
            }));
        }
        go.countDown();
        List<Integer> codes = new ArrayList<>();
        for (Future<Integer> f : results) {
            codes.add(f.get());
        }
        assertThat(codes.stream().filter(c -> c == 202).count()).as("one submission wins: %s", codes).isEqualTo(1);
        assertThat(codes.stream().filter(c -> c == 200).count()).as("the rest are replays: %s", codes).isEqualTo(n - 1);
        assertThat(count("SELECT count(*) FROM outbox")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM idempotency_keys")).isEqualTo(1);
        assertThat(events(r.incident(), "action_requested")).isEqualTo(1);
        assertThat(events(r.incident(), "action_replayed")).isEqualTo(n - 1);

        // two workers at once still apply it once (SKIP LOCKED)
        Future<Integer> w1 = pool.submit(worker::drain);
        Future<Integer> w2 = pool.submit(worker::drain);
        assertThat(w1.get() + w2.get()).isEqualTo(1);
        pool.shutdown();
        assertThat(events(r.incident(), "action_executed")).isEqualTo(1);
        long fields = count("SELECT count(DISTINCT field) FROM sim_changes WHERE kind = 'apply'");
        assertThat(count("SELECT count(*) FROM sim_changes WHERE kind = 'apply'")).isEqualTo(fields);   // each field changed once
    }

    // ------------------------------------------------------------------------------------- worker stopped / killed

    @Test
    void whileTheWorkerIsStoppedTheApiStaysUpAndQueuedWorkResumesWhenItReturns() throws Exception {
        Ready r = ready();
        String base = "/incidents/" + r.incident();
        // no worker is running: the request is accepted at once and answers 202 QUEUED, nothing executed inline
        JsonNode queued = accepted(post(mvc, base + "/actions", body(r, "k-stopped"), SRE));
        assertThat(queued.get("action_status").asText()).isEqualTo("QUEUED");
        assertThat(queued.get("outcome").get("result").asText()).isEqualTo("queued");
        assertThat(count("SELECT count(*) FROM sim_objects")).isZero();
        // the API and the incident list stay readable, and the action says it is waiting
        JsonNode list = ok(mvc.perform(get("/incidents")).andReturn());
        assertThat(list).anyMatch(i -> i.get("incident_id").asText().equals(r.incident()));
        assertThat(getJson(mvc, base).get("status").asText()).isEqualTo("EXECUTING");
        assertThat(getJson(mvc, base + "/actions/" + r.actionId()).get("status").asText()).isEqualTo("QUEUED");
        assertThat(ok(post(mvc, base + "/actions", body(r, "k-stopped"), SRE)).get("action_status").asText()).isEqualTo("QUEUED");  // a replay says so
        // the worker returns: the queued work runs
        worker.drain();
        assertThat(getJson(mvc, base + "/actions/" + r.actionId()).get("status").asText()).isEqualTo("EXECUTED");
        assertThat(getJson(mvc, base).get("status").asText()).isEqualTo("VERIFYING");
    }

    @Test
    void aWorkerKilledMidJobLosesNothingAndAppliesNothingTwice() throws Exception {
        Ready r = ready();
        String base = "/incidents/" + r.incident();
        accepted(post(mvc, base + "/actions", body(r, "k-kill"), SRE));
        faults.crashAfterApplyOnce();
        assertThatThrownBy(worker::drain).isInstanceOf(WorkerFaults.WorkerCrash.class);
        // the effect happened, the audit record did not, the row is still claimed
        long effect = count("SELECT count(*) FROM sim_changes WHERE kind = 'apply'");
        assertThat(effect).isGreaterThanOrEqualTo(1);
        assertThat(events(r.incident(), "action_executed")).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM outbox", String.class)).isEqualTo("CLAIMED");
        assertThat(worker.drain()).as("the lease has not run out yet").isZero();
        // the lease runs out; the next worker finds the key already applied and only writes the record
        jdbc.update("UPDATE outbox SET locked_until = now() - interval '1 second'");
        assertThat(worker.drain()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM sim_changes WHERE kind = 'apply'")).as("no second effect").isEqualTo(effect);
        assertThat(events(r.incident(), "action_executed")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM outbox", String.class)).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT attempts FROM outbox", Integer.class)).isEqualTo(2);
        assertThat(getJson(mvc, base + "/actions/" + r.actionId()).get("outcome").get("already_applied").asBoolean()).isTrue();
        assertThat(getJson(mvc, base).get("status").asText()).isEqualTo("VERIFYING");
    }

    // ------------------------------------------------------------------------------------------- fail closed

    @Test
    void whenTheStoreCannotTakeTheAuditRecordNothingIsExecutedAndReadsAreLabelled() throws Exception {
        Ready r = ready();
        String base = "/incidents/" + r.incident();
        accepted(post(mvc, base + "/actions", body(r, "k-queued"), SRE));
        StoreHealth.Status down = new StoreHealth.Status(true, false, "the database is read-only");
        doReturn(down).when(health).check();
        doReturn(down).when(health).cached();

        // a new request is refused with the labelled 503 and queues nothing
        JsonNode e = error(post(mvc, base + "/actions", body(r, "k-new"), SRE), 503, "SOURCE_UNAVAILABLE");
        assertThat(e.get("detail").get("mode").asText()).isEqualTo("read_only_analysis");
        assertThat(e.get("detail").get("execution").asText()).isEqualTo("refused");
        assertThat(count("SELECT count(*) FROM outbox")).isEqualTo(1);
        // the worker claims nothing and applies nothing
        assertThat(worker.drain()).isZero();
        assertThat(count("SELECT count(*) FROM sim_changes")).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM outbox", String.class)).isEqualTo("QUEUED");
        // readyz says so, and reads carry the label
        var ready = mvc.perform(get("/readyz")).andReturn().getResponse();
        assertThat(ready.getStatus()).isEqualTo(503);
        assertThat(ready.getContentAsString()).contains("read_only_analysis").contains("\"execution\":\"refused\"");
        var read = mvc.perform(get(base)).andReturn().getResponse();
        assertThat(read.getStatus()).isEqualTo(200);
        assertThat(read.getHeader("X-Ops-Mode")).isEqualTo("read-only-analysis");

        // the store comes back: the queued work runs
        Mockito.reset(health);
        assertThat(worker.drain()).isEqualTo(1);
        assertThat(events(r.incident(), "action_executed")).isEqualTo(1);
        assertThat(mvc.perform(get("/readyz")).andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    // --------------------------------------------------------------------------------- preconditions and undo

    @Test
    void aValueChangedAfterPlanningIsNeverOverwrittenAndTheIncidentGoesToAPerson() throws Exception {
        Ready r = ready();
        String base = "/incidents/" + r.incident();
        accepted(post(mvc, base + "/actions", body(r, "k-pre"), SRE));
        // somebody changes the object between the request and the worker (seed it first, then edit one field)
        seed(r);
        String field = jdbc.queryForObject("SELECT field FROM config_revisions WHERE previous_value IS NOT NULL "
                + "ORDER BY committed_at DESC LIMIT 1", String.class);
        jdbc.update("UPDATE sim_objects SET fields = jsonb_set(fields, ARRAY[?], '\"changed-by-a-person\"')", field);
        worker.drain();
        assertThat(count("SELECT count(*) FROM sim_changes")).as("nothing applied over their change").isZero();
        assertThat(events(r.incident(), "action_failed")).isEqualTo(1);
        assertThat(events(r.incident(), "action_executed")).isZero();
        JsonNode status = getJson(mvc, base + "/actions/" + r.actionId());
        assertThat(status.get("status").asText()).isEqualTo("FAILED");
        assertThat(status.get("outcome").get("kind").asText()).isEqualTo("precondition_failed");
        assertThat(status.get("outcome").get("evidence").get("actual").asText()).isEqualTo("changed-by-a-person");
        assertThat(getJson(mvc, base).get("status").asText()).as("handed to a person, not retried").isEqualTo("ESCALATED");
        assertThat(jdbc.queryForObject("SELECT attempts FROM outbox", Integer.class)).isEqualTo(1);
    }

    private void seed(Ready r) {
        // reading the snapshot through the adapter seeds the object exactly as an apply would
        jdbc.update("""
                INSERT INTO sim_objects (dataset_id, object_ref, version, fields, seeded_from)
                SELECT i.dataset_id, ?, 0, COALESCE((SELECT jsonb_object_agg(field, current_value) FROM
                    (SELECT DISTINCT ON (field) field, current_value FROM config_revisions c WHERE c.dataset_id = i.dataset_id
                     AND object_kind || '/' || object_name = ? AND field IS NOT NULL ORDER BY field, committed_at DESC) q), '{}'::jsonb),
                    'test'
                FROM incidents i WHERE i.incident_id = ? ON CONFLICT DO NOTHING""", r.target(), r.target(), r.incident());
    }

    @Test
    void undoRestoresThePriorValueOnceAndIsIdempotent() throws Exception {
        Ready r = ready();
        String base = "/incidents/" + r.incident();
        // nothing to undo before it ran
        accepted(post(mvc, base + "/actions", body(r, "k-do"), SRE));
        error(post(mvc, base + "/actions/" + r.actionId() + "/undo", Map.of("idempotency_key", "u-0", "reason", "too early"), SRE),
                409, "INVALID_TRANSITION");
        worker.drain();
        Map<String, Object> before = jdbc.queryForMap("SELECT fields::text AS f, version FROM sim_objects");

        Map<String, Object> undo = Map.of("idempotency_key", "u-1", "reason", "the rollback made it worse");
        error(post(mvc, base + "/actions/" + r.actionId() + "/undo", Map.of("idempotency_key", "u-1"), SRE), 400, "INVALID_INPUT");
        error(post(mvc, base + "/actions/" + r.actionId() + "/undo", undo, "Service owner"), 403, "FORBIDDEN_ROLE");
        error(post(mvc, base + "/actions/ACT-404/undo", undo, SRE), 404, "UNKNOWN_REFERENCE");
        JsonNode queued = accepted(post(mvc, base + "/actions/" + r.actionId() + "/undo", undo, SRE));
        assertThat(queued.get("action_status").asText()).isEqualTo("UNDO_QUEUED");
        assertThat(worker.drain()).isEqualTo(1);
        // each changed field is back to the value the action replaced
        for (Map<String, Object> c : jdbc.queryForList("SELECT field, before, after FROM sim_changes WHERE kind = 'apply'")) {
            assertThat(jdbc.queryForObject("SELECT fields ->> ? FROM sim_objects", String.class, c.get("field"))).isEqualTo(c.get("before"));
        }
        long undone = count("SELECT count(*) FROM sim_changes WHERE kind = 'undo'");
        assertThat(undone).isEqualTo(count("SELECT count(*) FROM sim_changes WHERE kind = 'apply'"));
        assertThat(count("SELECT count(*) FROM sim_changes")).as("history is only ever appended").isEqualTo(2 * undone);
        assertThat(events(r.incident(), "action_undone")).isEqualTo(1);
        assertThat(getJson(mvc, base + "/actions/" + r.actionId()).get("status").asText()).isEqualTo("UNDONE");
        assertThat(getJson(mvc, base).get("status").asText()).as("an undo does not move the incident").isEqualTo("VERIFYING");

        // the same undo again is a replay; another undo of the same action is a conflict
        JsonNode replay = ok(post(mvc, base + "/actions/" + r.actionId() + "/undo", undo, SRE));
        assertThat(replay.get("replayed").asBoolean()).isTrue();
        assertThat(worker.drain()).isZero();
        assertThat(count("SELECT count(*) FROM sim_changes WHERE kind = 'undo'")).isEqualTo(undone);
        JsonNode again = error(post(mvc, base + "/actions/" + r.actionId() + "/undo", Map.of("idempotency_key", "u-2", "reason", "again"), SRE),
                409, "INVALID_TRANSITION");
        assertThat(again.get("detail").get("kind").asText()).isEqualTo("action_already_undone");
        assertThat(before.get("f")).isNotNull();
    }

    @Test
    void anUndoNeverOverwritesALaterChange() throws Exception {
        Ready r = ready();
        String base = "/incidents/" + r.incident();
        accepted(post(mvc, base + "/actions", body(r, "k-do"), SRE));
        worker.drain();
        String field = jdbc.queryForObject("SELECT field FROM sim_changes WHERE kind = 'apply' LIMIT 1", String.class);
        jdbc.update("UPDATE sim_objects SET fields = jsonb_set(fields, ARRAY[?], '\"later-change\"')", field);
        accepted(post(mvc, base + "/actions/" + r.actionId() + "/undo", Map.of("idempotency_key", "u-1", "reason", "back out"), SRE));
        worker.drain();
        assertThat(count("SELECT count(*) FROM sim_changes WHERE kind = 'undo'")).isZero();
        assertThat(jdbc.queryForObject("SELECT fields ->> ? FROM sim_objects", String.class, field)).isEqualTo("later-change");
        assertThat(getJson(mvc, base + "/actions/" + r.actionId()).get("undo").get("status").asText()).isEqualTo("FAILED");
        assertThat(getJson(mvc, base + "/actions/" + r.actionId()).get("status").asText()).isEqualTo("EXECUTED");
    }

    // ------------------------------------------------------------------------------------------------ refusals

    @Test
    void anUnapprovedNonIdempotentActionIsRefusedAndNothingIsQueued() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        String base = "/incidents/" + id;
        Map<String, Object> risky = action("A-1", false);
        risky.put("action", "quarantine");             // the ladder's non-idempotent rung
        JsonNode planned = ok(post(mvc, base + "/plans", plan("P-1", risky), PLATFORM));
        assertThat(planned.get("verdict").asText()).isEqualTo("held_for_approval");
        Map<String, Object> run = run("P-1", "A-1", "k-risky");
        run.put("action", "quarantine");
        error(post(mvc, base + "/actions", run, "auto_agent"), 409, "APPROVAL_MISSING");
        assertThat(count("SELECT count(*) FROM outbox")).isZero();
        assertThat(count("SELECT count(*) FROM idempotency_keys")).isZero();
        assertThat(events(id, "action_requested")).isZero();
        assertThat(worker.drain()).isZero();
        assertThat(count("SELECT count(*) FROM sim_changes")).isZero();
    }

    @Test
    void anActionCannotBeRequestedTwiceUnderTwoKeys() throws Exception {
        Ready r = ready();
        String base = "/incidents/" + r.incident();
        accepted(post(mvc, base + "/actions", body(r, "k-1"), SRE));
        JsonNode e = error(post(mvc, base + "/actions", body(r, "k-2"), SRE), 409, "INVALID_TRANSITION");
        assertThat(e.get("detail").get("kind").asText()).isEqualTo("action_already_requested");
        assertThat(count("SELECT count(*) FROM outbox")).isEqualTo(1);
    }
}
