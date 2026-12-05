package com.chabagan.ops.app.remediation.git;

import com.chabagan.ops.core.remediation.RemediationEvent;
import com.chabagan.ops.core.remediation.RemediationOutcome.AppliedEdit;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** {@link PullRequestStore} in Postgres (V10, table git_prs): shared by the API instances and the worker. */
@Repository
public class JdbcPullRequestStore implements PullRequestStore {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public JdbcPullRequestStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public Optional<PullRequest> findByKey(String datasetId, String idempotencyKey, String kind) {
        return one("SELECT * FROM git_prs WHERE dataset_id = ? AND idempotency_key = ? AND kind = ?", datasetId, idempotencyKey, kind);
    }

    @Override
    public Optional<PullRequest> findSynced(String datasetId, String actionId, String kind) {
        return one("SELECT * FROM git_prs WHERE dataset_id = ? AND action_id = ? AND kind = ? AND status = 'SYNCED' "
                + "ORDER BY id DESC LIMIT 1", datasetId, actionId, kind);
    }

    @Override
    public List<PullRequest> byIncident(String incidentId) {
        return jdbc.query("SELECT * FROM git_prs WHERE incident_id = ? ORDER BY id", (rs, n) -> map(rs), incidentId);
    }

    @Override
    public PullRequest create(PullRequest d) {
        String id = String.format("PR-%04d", jdbc.queryForObject("SELECT nextval('git_pr_seq')", Long.class));
        int n = jdbc.update("INSERT INTO git_prs (id, dataset_id, incident_id, idempotency_key, kind, action_id, object_ref, status) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (dataset_id, idempotency_key, kind) DO NOTHING", id, d.datasetId,
                d.incidentId, d.idempotencyKey, d.kind, d.actionId, d.objectRef, d.status);
        if (n == 0) {
            return findByKey(d.datasetId, d.idempotencyKey, d.kind).orElseThrow();
        }
        d.id = id;
        save(d);
        return d;
    }

    @Override
    public void save(PullRequest p) {
        jdbc.update("UPDATE git_prs SET title = ?, body = ?, branch = ?, base_branch = ?, base_commit = ?, target_commit = ?, fixture_ref = ?, "
                + "revert_commit = ?, merge_commit = ?, deployed_before = ?, deployed_after = ?, status = ?, diff = ?, ci = ?::jsonb, "
                + "failure = ?::jsonb, events = ?::jsonb, changes = ?::jsonb, version_before = ?, version_after = ?, opened_at = ?, "
                + "merged_at = ?, synced_at = ?, closed_at = ? WHERE id = ?", p.title, p.body, p.branch, p.baseBranch, p.baseCommit,
                p.targetCommit, p.fixtureRef, p.revertCommit, p.mergeCommit, p.deployedBefore, p.deployedAfter, p.status, p.diff,
                json(p.ci), json(p.failure), json(eventsOf(p)), json(changesOf(p)), p.versionBefore, p.versionAfter, ts(p.openedAt),
                ts(p.mergedAt), ts(p.syncedAt), ts(p.closedAt), p.id);
    }

    private Optional<PullRequest> one(String sql, Object... args) {
        List<PullRequest> l = jdbc.query(sql, (rs, n) -> map(rs), args);
        return l.isEmpty() ? Optional.empty() : Optional.of(l.get(0));
    }

    private PullRequest map(ResultSet rs) throws SQLException {
        PullRequest p = new PullRequest();
        p.id = rs.getString("id");
        p.datasetId = rs.getString("dataset_id");
        p.incidentId = rs.getString("incident_id");
        p.idempotencyKey = rs.getString("idempotency_key");
        p.kind = rs.getString("kind");
        p.actionId = rs.getString("action_id");
        p.objectRef = rs.getString("object_ref");
        p.title = rs.getString("title");
        p.body = rs.getString("body");
        p.branch = rs.getString("branch");
        p.baseBranch = rs.getString("base_branch");
        p.baseCommit = rs.getString("base_commit");
        p.targetCommit = rs.getString("target_commit");
        p.fixtureRef = rs.getString("fixture_ref");
        p.revertCommit = rs.getString("revert_commit");
        p.mergeCommit = rs.getString("merge_commit");
        p.deployedBefore = rs.getString("deployed_before");
        p.deployedAfter = rs.getString("deployed_after");
        p.status = rs.getString("status");
        p.diff = rs.getString("diff");
        p.ci = parse(rs.getString("ci"));
        p.failure = parse(rs.getString("failure"));
        p.versionBefore = rs.getLong("version_before");
        p.versionAfter = rs.getLong("version_after");
        p.openedAt = inst(rs.getTimestamp("opened_at"));
        p.mergedAt = inst(rs.getTimestamp("merged_at"));
        p.syncedAt = inst(rs.getTimestamp("synced_at"));
        p.closedAt = inst(rs.getTimestamp("closed_at"));
        try {
            for (Map<String, Object> e : mapper.readValue(rs.getString("events"), new TypeReference<List<LinkedHashMap<String, Object>>>() {
            })) {
                @SuppressWarnings("unchecked")
                Map<String, Object> payload = (Map<String, Object>) e.get("payload");
                p.events.add(new RemediationEvent((String) e.get("type"), Instant.parse((String) e.get("at")), payload));
            }
            for (Map<String, Object> c : mapper.readValue(rs.getString("changes"), new TypeReference<List<LinkedHashMap<String, Object>>>() {
            })) {
                p.changes.add(new AppliedEdit((String) c.get("field"), (String) c.get("before"), (String) c.get("after")));
            }
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("stored pull request " + p.id + " is not readable", e);
        }
        return p;
    }

    private static List<Map<String, Object>> eventsOf(PullRequest p) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (RemediationEvent e : p.events) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", e.type());
            m.put("at", e.at().toString());
            m.put("payload", e.payload());
            out.add(m);
        }
        return out;
    }

    private static List<Map<String, Object>> changesOf(PullRequest p) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (AppliedEdit c : p.changes) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("field", c.field());
            m.put("before", c.before());
            m.put("after", c.after());
            out.add(m);
        }
        return out;
    }

    private String json(Object o) {
        try {
            return o == null ? null : mapper.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> parse(String s) {
        try {
            return s == null ? null : mapper.readValue(s, MAP);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static OffsetDateTime ts(Instant i) {
        return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static Instant inst(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
