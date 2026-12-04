package com.chabagan.ops.app.store;

import com.chabagan.ops.core.incident.Fact;
import com.chabagan.ops.core.incident.IncidentProjection;
import com.chabagan.ops.core.incident.Snapshot;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Keeps the {@code incidents} row equal to the fold of the incident's events. Call it inside the transaction that
 * appended the events; the row is then never ahead of or behind the log.
 */
@Component
public class IncidentProjector {

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private final EventLog events;
    private final IncidentRepository incidents;
    private final ObjectMapper mapper;

    public IncidentProjector(EventLog events, IncidentRepository incidents, ObjectMapper mapper) {
        this.events = events;
        this.incidents = incidents;
        this.mapper = mapper;
    }

    public static String stream(String incidentId) {
        return "incident:" + incidentId;
    }

    /** The incident as its events say it is, without touching the row. */
    public Optional<Snapshot> rebuild(String incidentId) {
        return IncidentProjection.fold(facts(events.stream(stream(incidentId))));
    }

    /** Rebuilds from the events and writes the row. */
    public Optional<Snapshot> project(String incidentId) {
        Optional<Snapshot> s = rebuild(incidentId);
        s.ifPresent(x -> incidents.write(x, mapper));
        return s;
    }

    public List<Fact> facts(List<EventLog.Stored> stored) {
        return stored.stream().map(e -> new Fact(e.id(), e.type(), e.actor(), e.role(), e.at(),
                mapper.convertValue(e.payload(), MAP))).toList();
    }
}
