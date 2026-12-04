package com.chabagan.ops.app.store;

import com.chabagan.ops.core.observe.TraceQuery;
import com.chabagan.ops.core.observe.TraceSpan;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Fixture adapter for {@link TraceQuery}. */
@Repository
public class FixtureTraceQuery implements TraceQuery {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public FixtureTraceQuery(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public List<TraceSpan> spans(String datasetId, String traceId, String service, int limit, int offset) {
        Sql q = new Sql("SELECT *, attributes::text AS attrs FROM trace_spans").where("dataset_id = ?", datasetId)
                .whereIf(traceId, "trace_id = ?").whereIf(service, "service = ?").page("trace_id, id", limit, offset);
        return jdbc.query(q.sql(), (rs, n) -> new TraceSpan(rs.getString("id"), rs.getString("trace_id"),
                rs.getString("span_id"), rs.getString("parent_span_id"), rs.getString("service"),
                rs.getString("span_kind"), rs.getString("status_code"), rs.getString("name"),
                Rows.instant(rs, "start_ts"), Rows.instant(rs, "end_ts"), Rows.map(mapper, rs, "attrs"),
                Rows.flags(rs, "flags")), q.args());
    }
}
