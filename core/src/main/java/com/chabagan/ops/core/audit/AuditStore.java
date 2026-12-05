package com.chabagan.ops.core.audit;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Driven port: the append-only audit trail. Every decision, refusal and action is one entry (type, time, actor, role,
 * stream, payload). Entries are never changed or removed; the incident views are rebuilt from them.
 *
 * <p>{@code streamId} names the thing the entry is about (an incident, or the platform for the kill switch).
 */
public interface AuditStore {

    /** One stored entry; {@code seq} counts within its stream from 1. */
    record Entry(long id, String streamId, String streamType, long seq, String type, Map<String, Object> payload,
            String actor, String role, Instant at) {
    }

    Entry append(String streamId, String streamType, String type, Map<String, Object> payload, String actor, String role,
            Instant at);

    /** Every entry of one stream, oldest first. */
    List<Entry> history(String streamId);

    /** The newest entry of a type in one stream. */
    Optional<Entry> latest(String streamId, String type);
}
