package com.chabagan.ops.app.store;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Append-only writer and reader of the {@code events} table, the source of truth. The sequence number inside a
 * stream is taken in the same statement as the insert; two writers racing for the same number are separated by the
 * unique key, and the loser retries with the next one.
 */
@Repository
public class EventLog {

    /** One stored event. */
    public record Stored(long id, String streamId, String streamType, long seq, String type, JsonNode payload,
            String actor, String role, Instant at, String idempotencyKey) {
    }

    private static final int ATTEMPTS = 5;
    private static final String COLUMNS = "id, stream_id, stream_type, seq, type, payload::text AS payload, actor, role, at, idempotency_key";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public EventLog(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public Stored append(String streamId, String streamType, String type, Object payload, Actor who, Instant at) {
        return append(streamId, streamType, type, payload, who, at, null);
    }

    /** As above, carrying an idempotency key: one effect event per key and stream (unique index, V6). */
    public Stored append(String streamId, String streamType, String type, Object payload, Actor who, Instant at,
            String idempotencyKey) {
        String json;
        try {
            json = mapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("event payload is not serialisable: " + e.getMessage(), e);
        }
        for (int attempt = 1; ; attempt++) {
            try {
                return jdbc.queryForObject("""
                        INSERT INTO events (stream_id, stream_type, seq, type, payload, actor, role, at, idempotency_key)
                        SELECT ?, ?, COALESCE(MAX(seq), 0) + 1, ?, ?::jsonb, ?, ?, ?, ? FROM events WHERE stream_id = ?
                        RETURNING """ + " " + COLUMNS, this::row, streamId, streamType, type, json, who.actor(), who.role(),
                        OffsetDateTime.ofInstant(at, ZoneOffset.UTC), idempotencyKey, streamId);
            } catch (DuplicateKeyException e) {
                if (attempt >= ATTEMPTS) {
                    throw e;
                }
            }
        }
    }

    /** The effect event that carries this idempotency key in the stream, if the action was applied before. */
    public Optional<Stored> byIdempotencyKey(String streamId, String key) {
        return jdbc.query("SELECT " + COLUMNS + " FROM events WHERE stream_id = ? AND idempotency_key = ? "
                + "AND type NOT IN ('action_replayed', 'action_refused') ORDER BY seq LIMIT 1", this::row, streamId, key)
                .stream().findFirst();
    }

    /** Events of every incident stream whose payload has {@code key} equal to {@code value} (plan_id, action_id). */
    public List<Stored> byPayloadRef(String key, String value) {
        return jdbc.query("SELECT " + COLUMNS + " FROM events WHERE stream_type = 'incident' AND payload ->> ? = ? "
                + "ORDER BY id", this::row, key, value);
    }

    /** The newest event of a type in one stream. */
    public Optional<Stored> latest(String streamId, String type) {
        return jdbc.query("SELECT " + COLUMNS + " FROM events WHERE stream_id = ? AND type = ? ORDER BY id DESC LIMIT 1",
                this::row, streamId, type).stream().findFirst();
    }

    /** One event by id. */
    public Optional<Stored> byId(long id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM events WHERE id = ?", this::row, id).stream().findFirst();
    }

    /** Every event of one stream, oldest first. */
    public List<Stored> stream(String streamId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM events WHERE stream_id = ? ORDER BY seq", this::row, streamId);
    }

    /** How many events of a type were written at or after {@code since}, across all incident streams. */
    public int countSince(String type, Instant since) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM events WHERE stream_type = 'incident' AND type = ? AND at >= ?",
                Integer.class, type, OffsetDateTime.ofInstant(since, ZoneOffset.UTC));
        return n == null ? 0 : n;
    }

    /** As {@link #countSince}, counting only events recorded before {@code beforeEventId} (the event being executed). */
    public int countRequestsSince(String type, Instant since, long beforeEventId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM events WHERE stream_type = 'incident' AND type = ? AND at >= ? AND id < ?",
                Integer.class, type, OffsetDateTime.ofInstant(since, ZoneOffset.UTC), beforeEventId);
        return n == null ? 0 : n;
    }

    /** The newest event of a type across all streams. */
    public Optional<Stored> latestOfType(String type) {
        return jdbc.query("SELECT " + COLUMNS + " FROM events WHERE type = ? ORDER BY id DESC LIMIT 1",
                this::row, type).stream().findFirst();
    }

    private Stored row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        try {
            return new Stored(rs.getLong("id"), rs.getString("stream_id"), rs.getString("stream_type"), rs.getLong("seq"),
                    rs.getString("type"), mapper.readTree(rs.getString("payload")), rs.getString("actor"),
                    rs.getString("role"), Rows.instant(rs, "at"), rs.getString("idempotency_key"));
        } catch (JsonProcessingException e) {
            throw new java.sql.SQLException("stored event payload is not JSON: " + e.getMessage(), e);
        }
    }
}
