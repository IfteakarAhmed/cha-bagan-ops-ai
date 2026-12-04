package com.chabagan.ops.app.store;

import com.chabagan.ops.core.observe.ChangeEvent;
import com.chabagan.ops.core.observe.ChangeEventSource;
import com.chabagan.ops.core.observe.ConfigRevision;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Fixture adapter for {@link ChangeEventSource}. Path matching is exact. */
@Repository
public class FixtureChangeEventSource implements ChangeEventSource {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public FixtureChangeEventSource(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public List<ChangeEvent> changeEvents(String datasetId, String path, Instant from, Instant to, int limit, int offset) {
        Sql q = new Sql("SELECT *, detail::text AS detail_json FROM change_events").where("dataset_id = ?", datasetId)
                .whereIf(path, "path = ?").from(from, "at").to(to, "at").page("at, id", limit, offset);
        return jdbc.query(q.sql(), (rs, n) -> new ChangeEvent(rs.getString("id"), rs.getString("source"),
                Rows.instant(rs, "at"), rs.getString("repository"), rs.getString("path"),
                Rows.map(mapper, rs, "detail_json"), Rows.flags(rs, "flags")), q.args());
    }

    @Override
    public List<ConfigRevision> configRevisions(String datasetId, String path, int limit, int offset) {
        Sql q = new Sql("SELECT * FROM config_revisions").where("dataset_id = ?", datasetId)
                .whereIf(path, "path = ?").page("committed_at, id", limit, offset);
        return jdbc.query(q.sql(), (rs, n) -> new ConfigRevision(rs.getString("id"), rs.getString("repository"),
                rs.getString("path"), rs.getString("object_kind"), rs.getString("object_name"), rs.getString("field"),
                rs.getString("previous_value"), rs.getString("current_value"), rs.getString("commit_sha"),
                rs.getString("author"), Rows.instant(rs, "committed_at"), Rows.instant(rs, "merged_at"),
                Rows.instant(rs, "synced_at"), rs.getString("message"), rs.getBoolean("is_emergency"),
                Rows.flags(rs, "flags")), q.args());
    }
}
