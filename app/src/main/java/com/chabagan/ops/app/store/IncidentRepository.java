package com.chabagan.ops.app.store;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The {@code incidents} projection. Ids come from {@code incident_seq} as {@code INC-0001}. P3 opens incidents and
 * records the attribution status; P5's state machine takes over the status transitions.
 */
@Repository
public class IncidentRepository {

    /** One incident row. */
    public record Incident(String incidentId, String datasetId, String service, String status, Instant openedAt,
            String openedBy, Instant updatedAt) {
    }

    public static final String DETECTED = "DETECTED";

    private static final String COLUMNS = "incident_id, dataset_id, service, status, opened_at, opened_by, updated_at";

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

    public Incident open(String datasetId, String service, String actor, Instant at) {
        Long n = jdbc.queryForObject("SELECT nextval('incident_seq')", Long.class);
        String id = String.format("INC-%04d", n);
        OffsetDateTime t = OffsetDateTime.ofInstant(at, ZoneOffset.UTC);
        jdbc.update("INSERT INTO incidents (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?)", id, datasetId, service,
                DETECTED, t, actor, t);
        return find(id).orElseThrow();
    }

    public void setStatus(String incidentId, String status, Instant at) {
        jdbc.update("UPDATE incidents SET status = ?, updated_at = ? WHERE incident_id = ?", status,
                OffsetDateTime.ofInstant(at, ZoneOffset.UTC), incidentId);
    }

    private Incident row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Incident(rs.getString("incident_id"), rs.getString("dataset_id"), rs.getString("service"),
                rs.getString("status"), Rows.instant(rs, "opened_at"), rs.getString("opened_by"),
                Rows.instant(rs, "updated_at"));
    }
}
