package com.chabagan.ops.app.store;

import com.chabagan.ops.core.incident.Snapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The {@code incidents} view. Ids come from {@code incident_seq} as {@code INC-0001}. The row is a projection of the
 * incident's events: only {@link IncidentProjector} writes it (status, severity, verification, closure); the blast
 * radius is a recomputable view refreshed from telemetry and is not event state.
 */
@Repository
public class IncidentRepository {

    /** One incident row. */
    public record Incident(String incidentId, String datasetId, String service, String status, Instant openedAt,
            String openedBy, Instant updatedAt, String severity, String severityReason, String severitySetBy,
            String blastRadius, String verification, String closure, Instant closedAt, Long lastEventId) {

        /** True when a person set the severity: the platform's computation no longer overwrites it. */
        public boolean severityPinned() {
            return severitySetBy != null && !PLATFORM.equals(severitySetBy);
        }
    }

    /** {@code severity_set_by} while the platform computes the severity. */
    public static final String PLATFORM = "platform";

        private static final String COLUMNS = "incident_id, dataset_id, service, status, opened_at, opened_by, updated_at, "
            + "severity, severity_reason, severity_set_by, blast_radius::text AS blast_radius, "
            + "verification::text AS verification, closure::text AS closure, closed_at, last_event_id";

    private final JdbcTemplate jdbc;

    public IncidentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Incident> find(String incidentId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM incidents WHERE incident_id = ?", this::row, incidentId).stream()
                .findFirst();
    }

    /** The newest incident of a dataset and service. Call inside a transaction holding {@link #lock}. */
    public Optional<Incident> latest(String datasetId, String service) {
        return jdbc.query("SELECT " + COLUMNS + " FROM incidents WHERE dataset_id = ? AND service = ? "
                + "ORDER BY opened_at DESC, incident_id DESC LIMIT 1", this::row, datasetId, service).stream().findFirst();
    }

    /** Serialises opening an incident for one dataset and service. */
    public void lock(String datasetId, String service) {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtext(?))", "incident:" + datasetId + ":" + service);
    }

    /** Row lock for the length of the caller's transaction: one command at a time per incident. */
    public void lockRow(String incidentId) {
        jdbc.queryForList("SELECT 1 FROM incidents WHERE incident_id = ? FOR UPDATE", incidentId);
    }

    /** The next incident id, {@code INC-0001} and on, from the existing sequence. */
    public String nextId() {
        Long n = jdbc.queryForObject("SELECT nextval('incident_seq')", Long.class);
        return String.format("INC-%04d", n);
    }

    /** Incidents, newest first, optionally filtered. Blank filters are ignored. */
    public List<Incident> list(String severity, String status, String service) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM incidents WHERE true");
        List<Object> args = new ArrayList<>();
        if (severity != null && !severity.isBlank()) {
            sql.append(" AND severity = ?");
            args.add(severity);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        if (service != null && !service.isBlank()) {
            sql.append(" AND service = ?");
            args.add(service);
        }
        sql.append(" ORDER BY opened_at DESC, incident_id DESC");
        return jdbc.query(sql.toString(), this::row, args.toArray());
    }

    /** Package-private on purpose: only {@link IncidentProjector} writes the row, from the events. */
    void write(Snapshot s, ObjectMapper mapper) {
        jdbc.update("""
                INSERT INTO incidents (incident_id, dataset_id, service, status, opened_at, opened_by, updated_at,
                                       severity, severity_reason, severity_set_by, verification, closure, closed_at, last_event_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?)
                ON CONFLICT (incident_id) DO UPDATE SET status = EXCLUDED.status, updated_at = EXCLUDED.updated_at,
                    severity = EXCLUDED.severity, severity_reason = EXCLUDED.severity_reason,
                    severity_set_by = EXCLUDED.severity_set_by, verification = EXCLUDED.verification,
                    closure = EXCLUDED.closure, closed_at = EXCLUDED.closed_at, last_event_id = EXCLUDED.last_event_id""",
                s.incidentId(), s.datasetId(), s.service(), s.status().name(), odt(s.openedAt()), s.openedBy(),
                odt(s.updatedAt()), s.severity(), s.severityReason(), s.severitySetBy(), json(mapper, s.verification()),
                json(mapper, s.closure()), odt(s.closedAt()), s.lastEventId());
    }

    private static OffsetDateTime odt(Instant i) {
        return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static String json(ObjectMapper mapper, Object o) {
        try {
            return o == null ? null : mapper.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Refreshes the blast radius only (a person's severity stays). */
    public void setBlastRadius(String incidentId, String blastRadiusJson) {
        jdbc.update("UPDATE incidents SET blast_radius = ?::jsonb WHERE incident_id = ?", blastRadiusJson, incidentId);
    }

    private Incident row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Incident(rs.getString("incident_id"), rs.getString("dataset_id"), rs.getString("service"),
                rs.getString("status"), Rows.instant(rs, "opened_at"), rs.getString("opened_by"),
                Rows.instant(rs, "updated_at"), rs.getString("severity"), rs.getString("severity_reason"),
                rs.getString("severity_set_by"), rs.getString("blast_radius"), rs.getString("verification"),
                rs.getString("closure"), Rows.instant(rs, "closed_at"), (Long) rs.getObject("last_event_id"));
    }
}
