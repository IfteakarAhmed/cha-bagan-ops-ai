package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.incident.LifecycleSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.chabagan.ops.app.worker.ActionExecutor;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** Max actions per hour stays enforced with a queue: requests count, not executions, so a burst cannot slip past. */
@SpringBootTest(properties = {"ops.agent.path=src/test/resources/gate/agent-cap1.yaml",
        "ops.safety.path=src/test/resources/gate/safety-open.yaml"})
@AutoConfigureMockMvc
class ActionBudgetTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ActionExecutor worker;

    @BeforeEach
    @AfterEach
    void clean() {
        AttributionTestSupport.clean(jdbc);
    }

    @Test
    void theSecondQueuedRequestIsHeldWhenTheHourlyBudgetIsOne() throws Exception {
        String id = open(mvc, jdbc, "ATTRIBUTED").incidentId();
        String base = "/incidents/" + id;
        Map<String, Object> a1 = action("A-1", false);
        a1.put("action", "retry_with_backoff");        // idempotent, L3: needs no approval while the budget lasts
        Map<String, Object> a2 = action("A-2", false);
        a2.put("action", "retry_with_backoff");
        ok(post(mvc, base + "/plans", plan("P-1", a1, a2), PLATFORM));
        Map<String, Object> r1 = run("P-1", "A-1", "k-1");
        r1.put("action", "retry_with_backoff");
        Map<String, Object> r2 = run("P-1", "A-2", "k-2");
        r2.put("action", "retry_with_backoff");

        accepted(post(mvc, base + "/actions", r1, "auto_agent"));
        // the first is queued, not yet executed: it already counts against the budget
        JsonNode held = error(post(mvc, base + "/actions", r2, "auto_agent"), 409, "APPROVAL_MISSING");
        assertThat(held.get("detail").get("holds").toString()).contains("autonomy_level");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox", Long.class)).isEqualTo(1);

        // the worker still executes the first (its own request does not count against itself)
        assertThat(worker.drain()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sim_changes", Long.class)).isEqualTo(1);
        // still held after the first ran: the hour's budget is spent, and the held one was never queued
        error(post(mvc, base + "/actions", r2, "auto_agent"), 409, "APPROVAL_MISSING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox", Long.class)).isEqualTo(1);
    }
}
