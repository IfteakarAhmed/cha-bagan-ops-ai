package com.chabagan.ops.app.incident;

import com.chabagan.ops.app.api.Fields;
import com.chabagan.ops.app.incident.IncidentLifecycle.Applied;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.EventLog;
import java.util.LinkedHashMap;
import java.util.Map;

/** Small pieces every lifecycle command shares: who is acting and the common part of a success body. */
final class CommandSupport {

    private CommandSupport() {
    }

    /** The actor from the body or X-Actor; the role comes from X-Role only. */
    static Actor stated(Fields f, Actor headers) {
        String actor = f.optString("actor");
        if (actor == null && !Actor.SYSTEM.actor().equals(headers.actor())) {
            actor = headers.actor();
        }
        if (actor == null) {
            throw Fields.invalid("'actor' is required (in the body or the X-Actor header)", "actor", "non-empty string");
        }
        return Actor.of(actor, headers.role());
    }

    static Map<String, Object> eventRef(EventLog.Stored e) {
        return Map.of("id", e.id(), "type", e.type(), "actor", e.actor(), "role", e.role(), "at", e.at());
    }

    static Map<String, Object> result(Applied a) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("incident_id", a.incident().incidentId());
        out.put("status", a.incident().status().name());
        EventLog.Stored d = a.domainEvent();
        out.put("event", d == null ? null : eventRef(d));
        out.put("transitions", a.transitions().stream()
                .map(t -> Map.of("from", t.from().name(), "to", t.to().name())).toList());
        return out;
    }
}
