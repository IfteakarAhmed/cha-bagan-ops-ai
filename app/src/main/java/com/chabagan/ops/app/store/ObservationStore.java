package com.chabagan.ops.app.store;

import com.chabagan.ops.app.ingest.FixtureDecoder.Decoded;
import com.chabagan.ops.core.observe.MetricSample;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Writes one decoded dataset with JDBC batch inserts. Must run inside the caller's transaction: replacing a
 * dataset deletes the old rows (they cascade) and inserts the new ones atomically. The append-only {@code events}
 * table is never touched.
 */
@Repository
public class ObservationStore {

    private static final int BATCH = 5000;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public ObservationStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public void replace(String path, String sha256, Decoded d) {
        String id = d.context().datasetId();
        jdbc.update("DELETE FROM datasets WHERE dataset_id = ?", id);
        insertDataset(path, sha256, d);

        jdbc.batchUpdate("""
                INSERT INTO request_observations (dataset_id, id, ts, route, service, outcome, attempt_number,
                    is_canary, mesh_rejected, latency_ms, flags) VALUES (?,?,?,?,?,?,?,?,?,?,?)""",
                d.requests(), BATCH, (ps, r) -> {
                    ps.setString(1, id);
                    ps.setString(2, r.id());
                    Rows.ts(ps, 3, r.timestamp());
                    Rows.text(ps, 4, r.route());
                    Rows.text(ps, 5, r.service());
                    Rows.text(ps, 6, r.outcome());
                    ps.setInt(7, r.attemptNumber());
                    ps.setBoolean(8, r.canary());
                    ps.setBoolean(9, r.meshRejected());
                    ps.setLong(10, r.latencyMs());
                    Rows.flags(ps, 11, r.flags());
                });

        Map<String, MetricSample> series = new LinkedHashMap<>();
        d.samples().forEach(m -> series.putIfAbsent(m.seriesId(), m));
        jdbc.batchUpdate("INSERT INTO metric_series (dataset_id, series_id, name, labels, kind, flags) VALUES (?,?,?,?::jsonb,?,?)",
                List.copyOf(series.values()), BATCH, (ps, m) -> {
                    ps.setString(1, id);
                    ps.setString(2, m.seriesId());
                    ps.setString(3, m.name());
                    Rows.json(mapper, ps, 4, m.labels());
                    ps.setString(5, m.kind().name());
                    Rows.flags(ps, 6, m.flags());
                });
        jdbc.batchUpdate("INSERT INTO metric_samples (dataset_id, series_id, window_start, window_end, value) VALUES (?,?,?,?,?)",
                d.samples(), BATCH, (ps, m) -> {
                    ps.setString(1, id);
                    ps.setString(2, m.seriesId());
                    Rows.ts(ps, 3, m.windowStart());
                    Rows.ts(ps, 4, m.windowEnd());
                    if (m.value() == null) {
                        ps.setNull(5, java.sql.Types.DOUBLE);
                    } else {
                        ps.setDouble(5, m.value());
                    }
                });

        jdbc.batchUpdate("""
                INSERT INTO log_lines (dataset_id, id, ts, service, level, message, trace_id, attributes, flags)
                VALUES (?,?,?,?,?,?,?,?::jsonb,?)""", d.logs(), BATCH, (ps, l) -> {
            ps.setString(1, id);
            ps.setString(2, l.id());
            Rows.ts(ps, 3, l.timestamp());
            Rows.text(ps, 4, l.service());
            Rows.text(ps, 5, l.level());
            Rows.text(ps, 6, l.message());
            Rows.text(ps, 7, l.traceId());
            Rows.json(mapper, ps, 8, l.attributes());
            Rows.flags(ps, 9, l.flags());
        });

        jdbc.batchUpdate("""
                INSERT INTO trace_spans (dataset_id, id, trace_id, span_id, parent_span_id, service, span_kind,
                    status_code, name, start_ts, end_ts, attributes, flags)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?)""", d.spans(), BATCH, (ps, s) -> {
            ps.setString(1, id);
            ps.setString(2, s.id());
            ps.setString(3, s.traceId());
            ps.setString(4, s.spanId());
            Rows.text(ps, 5, s.parentSpanId());
            Rows.text(ps, 6, s.service());
            Rows.text(ps, 7, s.spanKind());
            Rows.text(ps, 8, s.statusCode());
            Rows.text(ps, 9, s.name());
            Rows.ts(ps, 10, s.start());
            Rows.ts(ps, 11, s.end());
            Rows.json(mapper, ps, 12, s.attributes());
            Rows.flags(ps, 13, s.flags());
        });

        jdbc.batchUpdate("""
                INSERT INTO config_revisions (dataset_id, id, repository, path, object_kind, object_name, field,
                    previous_value, current_value, commit_sha, author, committed_at, merged_at, synced_at, message,
                    is_emergency, flags) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""", d.revisions(), BATCH, (ps, r) -> {
            ps.setString(1, id);
            ps.setString(2, r.id());
            Rows.text(ps, 3, r.repository());
            ps.setString(4, r.path());
            Rows.text(ps, 5, r.objectKind());
            Rows.text(ps, 6, r.objectName());
            Rows.text(ps, 7, r.field());
            Rows.text(ps, 8, r.previousValue());
            Rows.text(ps, 9, r.currentValue());
            Rows.text(ps, 10, r.commitSha());
            Rows.text(ps, 11, r.author());
            Rows.ts(ps, 12, r.committedAt());
            Rows.ts(ps, 13, r.mergedAt());
            Rows.ts(ps, 14, r.syncedAt());
            Rows.text(ps, 15, r.message());
            ps.setBoolean(16, r.emergency());
            Rows.flags(ps, 17, r.flags());
        });

        jdbc.batchUpdate("""
                INSERT INTO change_events (dataset_id, id, source, at, repository, path, detail, flags)
                VALUES (?,?,?,?,?,?,?::jsonb,?)""", d.changes(), BATCH, (ps, c) -> {
            ps.setString(1, id);
            ps.setString(2, c.id());
            ps.setString(3, c.source());
            Rows.ts(ps, 4, c.at());
            Rows.text(ps, 5, c.repository());
            Rows.text(ps, 6, c.path());
            Rows.json(mapper, ps, 7, c.detail());
            Rows.flags(ps, 8, c.flags());
        });
    }

    private void insertDataset(String path, String sha256, Decoded d) {
        var c = d.context();
        Map<String, Object> ctx = new LinkedHashMap<>();
        ctx.put("directory_source", d.directorySource());
        ctx.put("services", c.services().stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.id());
            m.put("name", s.name());
            m.put("owner", s.owner());
            m.put("edge_path", s.edgePath());
            return m;
        }).toList());
        ctx.put("edge_path", c.edgePath());
        ctx.put("declared_emergency_pattern", c.declaredEmergencyPattern());
        ctx.put("facts", c.facts());
        jdbc.update(con -> {
            var ps = con.prepareStatement("""
                    INSERT INTO datasets (dataset_id, path, scenario, title, reading, format, content_sha256,
                        directory_fingerprint, window_start, window_end, step_seconds, decision_time, context, counts,
                        duplicates_dropped, flag_counts, unknown_services, loaded_at, last_replayed_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?::jsonb,?::jsonb,?::jsonb,?,clock_timestamp(),clock_timestamp())""");
            ps.setString(1, c.datasetId());
            ps.setString(2, path);
            Rows.text(ps, 3, c.scenario());
            Rows.text(ps, 4, c.title());
            Rows.text(ps, 5, c.reading());
            ps.setString(6, d.format());
            ps.setString(7, sha256);
            ps.setString(8, d.directoryFingerprint());
            Rows.ts(ps, 9, c.windowStart());
            Rows.ts(ps, 10, c.windowEnd());
            if (c.stepSeconds() == null) {
                ps.setNull(11, java.sql.Types.INTEGER);
            } else {
                ps.setInt(11, c.stepSeconds());
            }
            Rows.ts(ps, 12, c.decisionTime());
            Rows.json(mapper, ps, 13, ctx);
            Rows.json(mapper, ps, 14, d.counts());
            Rows.json(mapper, ps, 15, d.duplicatesDropped());
            Rows.json(mapper, ps, 16, d.flagCounts());
            ps.setArray(17, con.createArrayOf("text", d.unknownServices().toArray()));
            return ps;
        });
    }
}
