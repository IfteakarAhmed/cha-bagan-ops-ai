package com.chabagan.ops.app.incident;

import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.app.store.OutboxRepository;
import com.chabagan.ops.core.incident.EventTypes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * The state of requested actions, for replays and for GET /incidents/{id}/actions: the outbox row says how far the
 * worker got, the final event (action_executed, action_failed or action_undone) says what happened.
 */
@Component
public class ActionOutcomes {

    public static final String QUEUED = "QUEUED";
    public static final String EXECUTING = "EXECUTING";
    public static final String EXECUTED = "EXECUTED";
    public static final String FAILED = "FAILED";
    public static final String UNDONE = "UNDONE";

    /** {@code status} is the action status; {@code outcome} what the caller reads; {@code finalEvent} is null until the worker finished. */
    public record Described(String status, Map<String, Object> outcome, EventLog.Stored finalEvent, OutboxRepository.Row row) {
    }

    private final EventLog events;
    private final OutboxRepository outbox;
    private final ObjectMapper mapper;

    public ActionOutcomes(EventLog events, OutboxRepository outbox, ObjectMapper mapper) {
        this.events = events;
        this.outbox = outbox;
        this.mapper = mapper;
    }

    public Described describe(String incidentId, String kind, String key) {
        Optional<OutboxRepository.Row> row = outbox.find(incidentId, kind, key);
        if (row.isEmpty()) {
            return new Described(QUEUED, queued(), null, null);
        }
        return describe(incidentId, row.get());
    }

    Described describe(String incidentId, OutboxRepository.Row row) {
        boolean undo = OutboxRepository.UNDO.equals(row.kind());
        EventLog.Stored last = finalEvent(incidentId, row.requestEventId());
        switch (row.status()) {
            case OutboxRepository.DONE -> {
                Map<String, Object> out = last == null ? Map.of() : map(last.payload().get("outcome"));
                return new Described(undo ? UNDONE : EXECUTED, out, last, row);
            }
            case OutboxRepository.FAILED -> {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("result", "failed");
                if (last != null) {
                    out.put("kind", last.payload().path("kind").asText(null));
                    out.put("reason", last.payload().path("reason").asText(null));
                    out.put("evidence", map(last.payload().get("evidence")));
                } else {
                    out.put("reason", row.lastError());
                }
                return new Described(FAILED, out, last, row);
            }
            case OutboxRepository.CLAIMED -> {
                return new Described(EXECUTING, Map.of("result", "in_progress", "note", "a worker has the action and is applying it"),
                        null, row);
            }
            default -> {
                return new Described(QUEUED, queued(), null, row);
            }
        }
    }

    private static Map<String, Object> queued() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("result", "queued");
        m.put("note", "accepted and stored; a worker applies it, and it is applied once whatever happens to the worker");
        return m;
    }

    /** The action_executed / action_undone / action_failed event that answers a request event. */
    private EventLog.Stored finalEvent(String incidentId, long requestEventId) {
        EventLog.Stored found = null;
        for (EventLog.Stored e : events.stream(IncidentProjector.stream(incidentId))) {
            if ((EventTypes.ACTION_EXECUTED.equals(e.type()) || EventTypes.ACTION_UNDONE.equals(e.type())
                    || EventTypes.ACTION_FAILED.equals(e.type())) && e.payload().path("request_event_id").asLong(-1) == requestEventId) {
                found = e;
            }
        }
        return found;
    }

    /** One entry per requested action: its status, attempts, outcome (with before and after) and its undo, if any. */
    public List<Map<String, Object>> list(String incidentId) {
        Map<String, Map<String, Object>> byAction = new LinkedHashMap<>();
        for (OutboxRepository.Row row : outbox.forIncident(incidentId)) {
            Described d = describe(incidentId, row);
            EventLog.Stored req = events.byId(row.requestEventId()).orElse(null);
            Map<String, Object> entry = byAction.computeIfAbsent(row.actionId(), id -> new LinkedHashMap<>());
            entry.putIfAbsent("action_id", row.actionId());
            if (OutboxRepository.APPLY.equals(row.kind())) {
                entry.put("plan_id", req == null ? null : req.payload().path("plan_id").asText(null));
                entry.put("action", req == null ? null : req.payload().path("action").asText(null));
                entry.put("target", req == null ? null : req.payload().path("target").asText(null));
                entry.put("status", d.status());
                entry.put("idempotency_key", row.idempotencyKey());
                entry.put("attempts", row.attempts());
                entry.put("requested_by", req == null ? null : req.actor());
                entry.put("requested_at", req == null ? null : req.at());
                entry.put("outcome", d.outcome());
                entry.put("last_error", row.lastError());
                if (d.finalEvent() != null) {
                    entry.put("final_event_id", d.finalEvent().id());
                    entry.put("executed_by", d.finalEvent().payload().path("executed_by").asText(null));
                }
            } else {
                Map<String, Object> u = new LinkedHashMap<>();
                u.put("status", d.status());
                u.put("idempotency_key", row.idempotencyKey());
                u.put("attempts", row.attempts());
                u.put("requested_by", req == null ? null : req.actor());
                u.put("reason", req == null ? null : req.payload().path("reason").asText(null));
                u.put("outcome", d.outcome());
                u.put("last_error", row.lastError());
                entry.put("undo", u);
                if (UNDONE.equals(d.status())) {
                    entry.put("status", UNDONE);
                }
            }
        }
        return new ArrayList<>(byAction.values());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(JsonNode n) {
        return n == null || n.isNull() ? Map.of() : mapper.convertValue(n, Map.class);
    }
}
