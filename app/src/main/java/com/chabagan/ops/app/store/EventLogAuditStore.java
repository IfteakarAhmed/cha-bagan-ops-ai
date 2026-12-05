package com.chabagan.ops.app.store;

import com.chabagan.ops.core.audit.AuditStore;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * {@link AuditStore} over the append-only {@code events} table, which is the audit trail and the source of truth. It adds
 * nothing of its own: it only presents {@link EventLog} through the port, so code that must record or read a decision
 * can depend on the port and not on the table.
 */
@Component
public class EventLogAuditStore implements AuditStore {

    private final EventLog log;
    private final ObjectMapper mapper;

    public EventLogAuditStore(EventLog log, ObjectMapper mapper) {
        this.log = log;
        this.mapper = mapper;
    }

    @Override
    public Entry append(String streamId, String streamType, String type, Map<String, Object> payload, String actor, String role,
            Instant at) {
        return entry(log.append(streamId, streamType, type, payload, Actor.of(actor, role), at));
    }

    @Override
    public List<Entry> history(String streamId) {
        return log.stream(streamId).stream().map(this::entry).toList();
    }

    @Override
    public Optional<Entry> latest(String streamId, String type) {
        return log.latest(streamId, type).map(this::entry);
    }

    private Entry entry(EventLog.Stored s) {
        JsonNode p = s.payload();
        Map<String, Object> payload = mapper.convertValue(p, new TypeReference<Map<String, Object>>() {
        });
        return new Entry(s.id(), s.streamId(), s.streamType(), s.seq(), s.type(), payload, s.actor(), s.role(), s.at());
    }
}
