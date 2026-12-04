package com.chabagan.ops.app.store;

import com.chabagan.ops.core.observe.LogLine;
import com.chabagan.ops.core.observe.LogQuery;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Fixture adapter for {@link LogQuery}. */
@Repository
public class FixtureLogQuery implements LogQuery {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public FixtureLogQuery(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public List<LogLine> logs(String datasetId, String service, Instant from, Instant to, int limit, int offset) {
        Sql q = new Sql("SELECT *, attributes::text AS attrs FROM log_lines").where("dataset_id = ?", datasetId)
                .whereIf(service, "service = ?").from(from, "ts").to(to, "ts").page("ts, id", limit, offset);
        return jdbc.query(q.sql(), (rs, n) -> new LogLine(rs.getString("id"), Rows.instant(rs, "ts"),
                rs.getString("service"), rs.getString("level"), rs.getString("message"), rs.getString("trace_id"),
                Rows.stringMap(mapper, rs, "attrs"), Rows.flags(rs, "flags")), q.args());
    }
}
