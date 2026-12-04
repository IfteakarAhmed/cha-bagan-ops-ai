package com.chabagan.ops.app.store;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * One row per (incident, idempotency key): what the key was first used for. The primary key is the guard: of any
 * number of racing first submissions exactly one insert succeeds, the others see the row and replay.
 */
@Repository
public class IdempotencyStore {

    /** What a key stands for. {@code requestEventId} is the event that recorded the first, accepted request. */
    public record Record(String incidentId, String key, String kind, String requestHash, long requestEventId) {
    }

    private final JdbcTemplate jdbc;

    public IdempotencyStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Record> find(String incidentId, String key) {
        return jdbc.query("SELECT incident_id, idempotency_key, kind, request_hash, request_event_id FROM idempotency_keys "
                + "WHERE incident_id = ? AND idempotency_key = ?", (rs, n) -> new Record(rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getLong(5)), incidentId, key).stream().findFirst();
    }

    /** True when this call recorded the key, false when it was already there. Call inside the request transaction. */
    public boolean insert(String incidentId, String key, String kind, String hash, long requestEventId) {
        return jdbc.update("INSERT INTO idempotency_keys (incident_id, idempotency_key, kind, request_hash, request_event_id) "
                + "VALUES (?, ?, ?, ?, ?) ON CONFLICT (incident_id, idempotency_key) DO NOTHING", incidentId, key, kind, hash,
                requestEventId) == 1;
    }

    /** A stable digest of what a request asks for; the same key with another digest is a different request. */
    public static String hash(String... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(String.join("\u0000", parts).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
