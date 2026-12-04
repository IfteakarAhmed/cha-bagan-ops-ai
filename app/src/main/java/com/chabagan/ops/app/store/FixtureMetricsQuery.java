package com.chabagan.ops.app.store;

import com.chabagan.ops.core.observe.MetricKind;
import com.chabagan.ops.core.observe.MetricSample;
import com.chabagan.ops.core.observe.MetricsQuery;
import com.chabagan.ops.core.observe.RequestObservation;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Fixture adapter for {@link MetricsQuery}: serves what replay stored. */
@Repository
public class FixtureMetricsQuery implements MetricsQuery {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public FixtureMetricsQuery(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public List<MetricSample> samples(String datasetId, String name, Instant from, Instant to, int limit, int offset) {
        Sql q = new Sql("""
                SELECT s.series_id, s.name, s.labels::text AS labels, s.kind, s.flags,
                       m.window_start, m.window_end, m.value
                FROM metric_samples m JOIN metric_series s ON s.dataset_id = m.dataset_id AND s.series_id = m.series_id""")
                .where("m.dataset_id = ?", datasetId)
                .whereIf(name, "s.name = ?")
                .from(from, "m.window_start").to(to, "m.window_start")
                .page("s.series_id, m.window_start", limit, offset);
        return jdbc.query(q.sql(), (rs, n) -> new MetricSample(rs.getString("series_id"), rs.getString("name"),
                Rows.stringMap(mapper, rs, "labels"), MetricKind.valueOf(rs.getString("kind")),
                Rows.instant(rs, "window_start"), Rows.instant(rs, "window_end"),
                rs.getObject("value", Double.class), Rows.flags(rs, "flags")), q.args());
    }

    @Override
    public List<RequestObservation> requests(String datasetId, Instant from, Instant to, int limit, int offset) {
        Sql q = new Sql("SELECT * FROM request_observations").where("dataset_id = ?", datasetId)
                .from(from, "ts").to(to, "ts").page("ts, id", limit, offset);
        return jdbc.query(q.sql(), (rs, n) -> new RequestObservation(rs.getString("id"), Rows.instant(rs, "ts"),
                rs.getString("route"), rs.getString("service"), rs.getString("outcome"), rs.getInt("attempt_number"),
                rs.getBoolean("is_canary"), rs.getBoolean("mesh_rejected"), rs.getLong("latency_ms"),
                Rows.flags(rs, "flags")), q.args());
    }
}
