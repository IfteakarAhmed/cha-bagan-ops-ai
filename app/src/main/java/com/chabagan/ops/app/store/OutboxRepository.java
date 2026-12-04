package com.chabagan.ops.app.store;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The transactional outbox (V8). A row is written in the same transaction as the event that asks for the work; a
 * worker claims it with {@code FOR UPDATE SKIP LOCKED} and a lease, so two workers never take the same row and a row
 * whose worker died is claimed again when its lease runs out. Lease and back-off are infrastructure and use the
 * database clock; every time a person reads (event times) comes from the Clock port.
 */
@Repository
public class OutboxRepository {

    public static final String APPLY = "apply";
    public static final String UNDO = "undo";

    public static final String QUEUED = "QUEUED";
    public static final String CLAIMED = "CLAIMED";
    public static final String DONE = "DONE";
    public static final String FAILED = "FAILED";

    /** One outbox row. */
    public record Row(long id, String kind, String incidentId, String actionId, String idempotencyKey, long requestEventId,
            JsonNode payload, String status, int attempts, Instant availableAt, String lockedBy, Instant lockedUntil,
            String lastError, Instant createdAt, Instant finishedAt) {
    }

    private static final String COLUMNS = "id, kind, incident_id, action_id, idempotency_key, request_event_id, payload::text AS payload, "
            + "status, attempts, available_at, locked_by, locked_until, last_error, created_at, finished_at";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public OutboxRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public long insert(String kind, String incidentId, String actionId, String key, long requestEventId, Object payload) {
        String json;
        try {
            json = mapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("outbox payload is not serialisable", e);
        }
        Long id = jdbc.queryForObject("INSERT INTO outbox (kind, incident_id, action_id, idempotency_key, request_event_id, payload) "
                + "VALUES (?, ?, ?, ?, ?, ?::jsonb) RETURNING id", Long.class, kind, incidentId, actionId, key, requestEventId, json);
        return id == null ? 0 : id;
    }

    /**
     * Claims the oldest open row: QUEUED and due, or CLAIMED with an expired lease. One statement, so the claim and the
     * lease are atomic; SKIP LOCKED means a second worker moves on to the next row instead of waiting.
     */
    public Optional<Row> claim(String workerId, int leaseSeconds) {
        return jdbc.query("""
                UPDATE outbox SET status = 'CLAIMED', attempts = attempts + 1, locked_by = ?,
                       locked_until = now() + (? * interval '1 second')
                WHERE id = (SELECT id FROM outbox
                            WHERE kind IN ('apply', 'undo') AND available_at <= now()
                              AND (status = 'QUEUED' OR (status = 'CLAIMED' AND locked_until < now()))
                            ORDER BY id FOR UPDATE SKIP LOCKED LIMIT 1)
                RETURNING """ + " " + COLUMNS, this::row, workerId, leaseSeconds).stream().findFirst();
    }

    public void done(long id) {
        jdbc.update("UPDATE outbox SET status = 'DONE', finished_at = now(), locked_until = NULL, last_error = NULL WHERE id = ?", id);
    }

    /** As {@link #release} but the attempt does not count: the store, not the job, was the problem. */
    public void defer(long id, String error, int delaySeconds) {
        jdbc.update("UPDATE outbox SET status = 'QUEUED', attempts = GREATEST(attempts - 1, 0), locked_by = NULL, locked_until = NULL, "
                + "last_error = ?, available_at = now() + (? * interval '1 second') WHERE id = ?", error, delaySeconds, id);
    }

    public void fail(long id, String error) {
        jdbc.update("UPDATE outbox SET status = 'FAILED', finished_at = now(), locked_until = NULL, last_error = ? WHERE id = ?",
                error, id);
    }

    /** Puts a claimed row back in the queue, due again after {@code delaySeconds}. */
    public void release(long id, String error, int delaySeconds) {
        jdbc.update("UPDATE outbox SET status = 'QUEUED', locked_by = NULL, locked_until = NULL, last_error = ?, "
                + "available_at = now() + (? * interval '1 second') WHERE id = ?", error, delaySeconds, id);
    }

    /** Is the row still open (QUEUED or CLAIMED)? Call after locking the incident, inside the finalizing transaction. */
    public boolean isOpen(long id) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM outbox WHERE id = ? AND status IN ('QUEUED', 'CLAIMED')", Integer.class, id);
        return n != null && n > 0;
    }

    public Optional<Row> find(String incidentId, String kind, String key) {
        return jdbc.query("SELECT " + COLUMNS + " FROM outbox WHERE incident_id = ? AND kind = ? AND idempotency_key = ?",
                this::row, incidentId, kind, key).stream().findFirst();
    }

    public List<Row> forIncident(String incidentId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM outbox WHERE incident_id = ? ORDER BY id", this::row, incidentId);
    }

    /** Rows still waiting for a worker (QUEUED or CLAIMED). */
    public int open() {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM outbox WHERE status IN ('QUEUED', 'CLAIMED')", Integer.class);
        return n == null ? 0 : n;
    }

    private Row row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        try {
            return new Row(rs.getLong("id"), rs.getString("kind"), rs.getString("incident_id"), rs.getString("action_id"),
                    rs.getString("idempotency_key"), rs.getLong("request_event_id"), mapper.readTree(rs.getString("payload")),
                    rs.getString("status"), rs.getInt("attempts"), Rows.instant(rs, "available_at"), rs.getString("locked_by"),
                    Rows.instant(rs, "locked_until"), rs.getString("last_error"), Rows.instant(rs, "created_at"),
                    Rows.instant(rs, "finished_at"));
        } catch (JsonProcessingException e) {
            throw new java.sql.SQLException("outbox payload is not JSON", e);
        }
    }
}
