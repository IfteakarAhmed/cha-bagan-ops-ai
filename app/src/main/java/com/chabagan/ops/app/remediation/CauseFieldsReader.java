package com.chabagan.ops.app.remediation;

import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.core.remediation.ChangePlanner.CauseField;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * The cause an incident stands on, as the executor needs it: the object, the changed fields with their previous and
 * current values, and the evidence ids that justified the attribution. Read from the incident's own events: the newest
 * generated attribution, replaced by the newest human correction if there is one; a declined one has no cause.
 */
@Component
public class CauseFieldsReader {

    /** {@code evidence} is the attribution's evidence block (ids of stored records), kept as recorded. */
    public record Cause(String objectRef, List<CauseField> fields, JsonNode evidence, String changeEvent, long eventId) {
    }

    private final EventLog events;

    public CauseFieldsReader(EventLog events) {
        this.events = events;
    }

    public Optional<Cause> read(String incidentId) {
        EventLog.Stored generated = null;
        EventLog.Stored reviewed = null;
        for (EventLog.Stored e : events.stream(IncidentProjector.stream(incidentId))) {
            if ("cause_attributed".equals(e.type()) || "cause_declined".equals(e.type())) {
                String processing = e.payload().path("processing").asText();
                if ("generated".equals(processing)) {
                    generated = e;
                } else if ("reviewed".equals(processing)) {
                    reviewed = e;
                }
            }
        }
        if (generated == null) {
            return Optional.empty();
        }
        JsonNode a = generated.payload().path("attribution");
        if (reviewed != null && reviewed.id() > generated.id()) {
            String state = reviewed.payload().path("decision_state").asText();
            if ("declined".equals(state)) {
                return Optional.empty();
            }
            if ("corrected".equals(state)) {
                JsonNode c = reviewed.payload().path("cause");
                return Optional.of(new Cause(c.path("object").asText(null), fields(c.path("fields")), a.path("evidence"),
                        c.path("change_event").asText(null), reviewed.id()));
            }
        }
        if (!"ATTRIBUTED".equals(a.path("status").asText())) {
            return Optional.empty();
        }
        JsonNode o = a.path("object");
        String ref = o.isMissingNode() || o.isNull() ? null : o.path("kind").asText() + "/" + o.path("name").asText();
        return Optional.of(new Cause(ref, fields(a.path("fields")), a.path("evidence"),
                a.path("change_event").path("commit_sha").asText(null), generated.id()));
    }

    private static List<CauseField> fields(JsonNode n) {
        List<CauseField> out = new ArrayList<>();
        for (JsonNode f : n) {
            out.add(new CauseField(f.path("field").asText(null), text(f.path("previous_value")), text(f.path("current_value"))));
        }
        return out;
    }

    private static String text(JsonNode n) {
        return n.isMissingNode() || n.isNull() ? null : n.asText();
    }
}
