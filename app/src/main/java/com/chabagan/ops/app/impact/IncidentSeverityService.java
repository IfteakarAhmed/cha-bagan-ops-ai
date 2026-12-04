package com.chabagan.ops.app.impact;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.IncidentRepository;
import com.chabagan.ops.app.store.IncidentRepository.Incident;
import com.chabagan.ops.core.impact.Impact;
import com.chabagan.ops.core.impact.Severity;
import com.chabagan.ops.core.observe.Clock;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Writes the severity of an incident: the platform's computed one (when the attribution is recorded) and a person's
 * (PATCH). Every set or change is a {@code severity_changed} event in the incident's stream, with the reason and the
 * before and after. A person's severity is kept: the platform's later computations are shown beside it, not over it.
 */
@Service
public class IncidentSeverityService {

    public static final String CHANGED = "severity_changed";
    public static final String REPLAYED = "action_replayed";

    private final IncidentRepository incidents;
    private final EventLog events;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;

    public IncidentSeverityService(IncidentRepository incidents, EventLog events, Clock clock, ObjectMapper mapper,
            PlatformTransactionManager tm) {
        this.incidents = incidents;
        this.events = events;
        this.clock = clock;
        this.mapper = mapper;
        this.tx = new TransactionTemplate(tm);
    }

    /**
     * Applies the computed impact to the incident, inside the caller's transaction. Severity changes (and the event)
     * only when the level differs or none was set, and never over a person's severity; reason and blast radius are
     * refreshed either way.
     */
    public void applyComputed(Incident inc, Impact impact, Instant at) {
        String radius = json(impact.blastRadius());
        Severity computed = impact.severity();
        if (inc.severityPinned()) {
            incidents.setBlastRadius(inc.incidentId(), radius);
            return;
        }
        boolean levelChanged = !computed.level().equals(inc.severity());
        if (levelChanged) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("incident_id", inc.incidentId());
            p.put("dataset_id", inc.datasetId());
            p.put("basis", "computed");
            p.put("before", state(inc.severity(), inc.severityReason(), inc.severitySetBy()));
            p.put("after", state(computed.level(), computed.reason(), IncidentRepository.PLATFORM));
            p.put("reason", computed.reason());
            p.put("factors", computed.factors());
            p.put("note", (inc.severity() == null ? "set to " : inc.severity() + " -> ") + computed.level() + ": "
                    + computed.reason());
            events.append("incident:" + inc.incidentId(), "incident", CHANGED, p, Actor.SYSTEM, at);
        }
        if (levelChanged || !Objects.equals(computed.reason(), inc.severityReason())) {
            incidents.setSeverity(inc.incidentId(), computed.level(), computed.reason(), IncidentRepository.PLATFORM, radius, at);
        } else {
            incidents.setBlastRadius(inc.incidentId(), radius);
        }
    }

    /**
     * PATCH /incidents/{id}: a person sets the severity with a reason. Validation order (Section 12): fields,
     * identifiers, idempotency, authorisation (P5), state.
     */
    public Map<String, Object> patch(String incidentId, JsonNode body, Actor headers) {
        if (body == null || !body.isObject()) {
            throw bad("invalid_body", "The body must be a JSON object", Map.of());
        }
        String severity = text(body, "severity");
        String reason = text(body, "reason");
        String actor = text(body, "actor");
        if (actor == null && !Actor.SYSTEM.actor().equals(headers.actor())) {
            actor = headers.actor();
        }
        if (severity == null) {
            throw bad("missing_field", "'severity' is required (SEV-1, SEV-2 or SEV-3)", Map.of("field", "severity"));
        }
        if (!Severity.isHumanSettable(severity)) {
            throw bad("invalid_field", "'severity' must be SEV-1, SEV-2 or SEV-3: UNATTRIBUTED is set by the platform "
                    + "when an attribution is declined", Map.of("field", "severity", "value", severity));
        }
        if (reason == null) {
            throw bad("missing_field", "Changing the severity needs a 'reason'", Map.of("field", "reason"));
        }
        if (actor == null) {
            throw bad("missing_field", "'actor' is required (in the body or the X-Actor header): a severity change by a "
                    + "person is attributed to them", Map.of("field", "actor"));
        }
        String role = text(body, "role") != null ? text(body, "role") : headers.role();
        Actor who = Actor.of(actor, role);
        Incident inc = incidents.find(incidentId).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                "unknown_incident", "Incident '" + incidentId + "' was not found; no other incident is substituted",
                Map.of("incident_id", incidentId)));
        String stream = "incident:" + incidentId;
        String finalActor = who.actor();
        Instant at = clock.now();
        return tx.execute(s -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("incident_id", incidentId);
            if (severity.equals(inc.severity()) && reason.equals(inc.severityReason()) && finalActor.equals(inc.severitySetBy())) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("incident_id", incidentId);
                p.put("action", "patch_severity");
                p.put("note", "duplicate submission suppressed: " + severity + " by " + finalActor + " already applied");
                EventLog.Stored e = events.append(stream, "incident", REPLAYED, p, who, at);
                out.put("recorded", false);
                out.put("replayed", true);
                out.put("event", ref(e));
                out.putAll(state(inc.severity(), inc.severityReason(), inc.severitySetBy()));
                return out;
            }
            Map<String, Object> before = state(inc.severity(), inc.severityReason(), inc.severitySetBy());
            Map<String, Object> after = state(severity, reason, finalActor);
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("incident_id", incidentId);
            p.put("dataset_id", inc.datasetId());
            p.put("basis", "set by a person");
            p.put("before", before);
            p.put("after", after);
            p.put("reason", reason);
            p.put("note", (inc.severity() == null ? "set to " : inc.severity() + " -> ") + severity + " by " + finalActor
                    + ": " + reason);
            EventLog.Stored e = events.append(stream, "incident", CHANGED, p, who, at);
            incidents.setSeverity(incidentId, severity, reason, finalActor, inc.blastRadius() == null ? null : inc.blastRadius(), at);
            out.put("recorded", true);
            out.put("replayed", false);
            out.put("event", ref(e));
            out.put("before", before);
            out.putAll(after);
            return out;
        });
    }

    private static Map<String, Object> state(String severity, String reason, String setBy) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("severity", severity);
        m.put("severity_reason", reason);
        m.put("severity_set_by", setBy);
        return m;
    }

    private static Map<String, Object> ref(EventLog.Stored e) {
        return Map.of("id", e.id(), "type", e.type(), "actor", e.actor(), "role", e.role());
    }

    private String json(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String text(JsonNode body, String key) {
        JsonNode n = body.get(key);
        if (n == null || n.isNull()) {
            return null;
        }
        if (!n.isTextual()) {
            throw bad("invalid_field", "'" + key + "' must be a string", Map.of("field", key));
        }
        String s = n.asText().trim();
        return s.isEmpty() ? null : s;
    }

    private static ApiException bad(String code, String message, Object detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message, detail);
    }
}
