package com.chabagan.ops.app.incident;

import com.chabagan.ops.app.ingest.ActiveScenario;
import com.chabagan.ops.app.remediation.git.GitRemediationAdapter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * POST /admin/reset: clears events, the outbox and the simulated cluster, incidents, corrections and every replayed dataset with its observations, and
 * restarts the INC sequence. It also removes the managed-config sandbox repositories and the pull request records. TRUNCATE is the one operation the append-only trigger lets through. The event id
 * sequence is not restarted, so cached "newest event" ids elsewhere cannot collide with new ones.
 */
@Service
public class AdminResetService {

    private final JdbcTemplate jdbc;
    private final ActiveScenario active;
    private final GitRemediationAdapter git;

    public AdminResetService(JdbcTemplate jdbc, ActiveScenario active, GitRemediationAdapter git) {
        this.jdbc = jdbc;
        this.active = active;
        this.git = git;
    }

    @Transactional
    public Map<String, Object> reset() {
        Map<String, Object> before = new LinkedHashMap<>();
        for (String t : new String[] {"events", "incidents", "corrections", "datasets"}) {
            before.put(t, jdbc.queryForObject("SELECT count(*) FROM " + t, Long.class));
        }
        jdbc.execute("TRUNCATE corrections, incidents, events, datasets CASCADE");
        jdbc.execute("TRUNCATE outbox, idempotency_keys, sim_objects, sim_changes");   // the queue, the keys and the simulated cluster
        jdbc.execute("TRUNCATE git_prs");                      // the pull request records of the Git remediation adapter
        jdbc.execute("ALTER SEQUENCE git_pr_seq RESTART WITH 1");
        int repositories = git.resetSandbox();                 // managed-config/<dataset>/ folders this platform created
        jdbc.execute("ALTER SEQUENCE incident_seq RESTART WITH 1");
        active.clear();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reset", true);
        out.put("removed", before);
        out.put("sandbox_repositories_removed", repositories);
        out.put("next_incident_id", "INC-0001");
        out.put("note", "Replay a scenario to load data again; nothing is reseeded.");
        return out;
    }
}
