package com.chabagan.ops.app.impact;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.api.ErrorCode;
import com.chabagan.ops.app.api.RoleGuard;
import com.chabagan.ops.app.incident.IncidentLifecycle;
import com.chabagan.ops.app.incident.IncidentLifecycle.Step;
import com.chabagan.ops.core.incident.Permission;
import com.chabagan.ops.core.incident.Trigger;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Writes the severity of an incident: the platform's computed one (when the attribution is recorded) and a person's
 * (PATCH). Every set or change is a {@code severity_changed} event in the incident's stream, with the reason and the
 * before and after; the incident row follows from the events (see IncidentProjector). PATCH can also send an
 * attributed incident back to review, which is a lifecycle transition and goes through {@link IncidentLifecycle}. A person's severity is kept: the platform's later computations are shown beside it, not over it.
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
    private final IncidentLifecycle lifecycle;
    private final RoleGuard roles;

    public IncidentSeverityService(IncidentRepository incidents, EventLog events, Clock clock, ObjectMapper mapper,
            PlatformTransactionManager tm, IncidentLifecycle lifecycle, RoleGuard roles) {
        this.lifecycle = lifecycle;
        this.roles = roles;
        this.incidents = incidents;
        this.events = events;
        this.clock = clock;
        this.mapper = mapper;
        this.tx = new TransactionTemplate(tm);
    }

    /**
     * Applies the computed impact to the incident, inside the caller's transaction. A {@code severity_changed} event
     * is written only when the level or the reason differs from what is recorded, and never over a person's severity;
     * the blast radius view is refreshed either way.
     */
    public void applyComputed(Incident inc, Impact impact, Instant at) {
        String radius = json(impact.blastRadius());
        Severity computed = impact.severity();
        if (!inc.severityPinned()) {
            boolean levelChanged = !computed.level().equals(inc.severity());
            if (levelChanged || !Objects.equals(computed.reason(), inc.severityReason())) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("dataset_id", inc.datasetId());
                p.put("basis", "computed");
                p.put("before", state(inc.severity(), inc.severityReason(), inc.severitySetBy()));
                p.put("after", state(computed.level(), computed.reason(), IncidentRepository.PLATFORM));
                p.put("reason", computed.reason());
                p.put("factors", computed.factors());
                p.put("note", (inc.severity() == null ? "set to " : inc.severity() + " -> ") + computed.level() + ": "
                        + computed.reason());
                lifecycle.apply(inc.incidentId(), Actor.SYSTEM, at, List.of(Step.event(CHANGED, p)));
            }
        }
        incidents.setBlastRadius(inc.incidentId(), radius);
    }

    /**
     * PATCH /incidents/{id}: a person sets the severity with a reason and/or sends an ATTRIBUTED incident back to
     * review ({@code status: NEEDS_REVIEW}, an addition beyond Section 9). Validation order (Section 12): fields,
     * identifiers, idempotency, authorisation, state.
     */
    public Map<String, Object> patch(String incidentId, JsonNode body, Actor headers) {
        if (body == null || !body.isObject()) {
            throw bad("invalid_body", "The body must be a JSON object", Map.of());
        }
        String severity = text(body, "severity");
        String status = text(body, "status");
        String reason = text(body, "reason");
        String actor = text(body, "actor");
        if (actor == null && !Actor.SYSTEM.actor().equals(headers.actor())) {
            actor = headers.actor();
        }
        if (severity == null && status == null) {
            throw bad("missing_field", "Give 'severity' (SEV-1, SEV-2 or SEV-3) and/or 'status' (NEEDS_REVIEW)",
                    Map.of("field", "severity"));
        }
        if (severity != null && !Severity.isHumanSettable(severity)) {
            throw bad("invalid_field", "'severity' must be SEV-1, SEV-2 or SEV-3: UNATTRIBUTED is set by the platform "
                    + "when an attribution is declined", Map.of("field", "severity", "value", severity));
        }
        if (status != null && !"NEEDS_REVIEW".equals(status)) {
            throw bad("invalid_field", "'status' can only be NEEDS_REVIEW here: other changes follow from the "
                    + "lifecycle endpoints", Map.of("field", "status", "value", status));
        }
        if (reason == null) {
            throw bad("missing_field", "Changing the severity or sending an incident back to review needs a 'reason'",
                    Map.of("field", "reason"));
        }
        if (actor == null) {
            throw bad("missing_field", "'actor' is required (in the body or the X-Actor header): a change by a "
                    + "person is attributed to them", Map.of("field", "actor"));
        }
        Actor stated = Actor.of(actor, headers.role());   // the role is taken from X-Role only
        Incident inc = incidents.find(incidentId).orElseThrow(() -> new ApiException(ErrorCode.UNKNOWN_REFERENCE,
                "Incident '" + incidentId + "' was not found; no other incident is substituted",
                Map.of("kind", "unknown_incident", "incident_id", incidentId)));
        String stream = "incident:" + incidentId;
        Instant at = clock.now();
        boolean replay = status == null && severity.equals(inc.severity()) && reason.equals(inc.severityReason())
                && stated.actor().equals(inc.severitySetBy());
        if (replay) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("incident_id", incidentId);
            Actor who = roles.require(stated, Permission.PATCH_SEVERITY);
            return tx.execute(s -> {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("incident_id", incidentId);
                p.put("action", "patch_severity");
                p.put("note", "duplicate submission suppressed: " + severity + " by " + who.actor() + " already applied");
                EventLog.Stored e = events.append(stream, "incident", REPLAYED, p, who, at);
                out.put("recorded", false);
                out.put("replayed", true);
                out.put("event", ref(e));
                out.putAll(state(inc.severity(), inc.severityReason(), inc.severitySetBy()));
                out.put("status", inc.status());
                return out;
            });
        }
        Actor who = severity != null ? roles.require(stated, Permission.PATCH_SEVERITY) : stated;
        if (status != null) {
            who = roles.require(who, Permission.REVIEW_ATTRIBUTION);
        }
        Actor finalWho = who;
        return tx.execute(s -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("incident_id", incidentId);
            List<Step> steps = new ArrayList<>();
            Map<String, Object> before = state(inc.severity(), inc.severityReason(), inc.severitySetBy());
            Map<String, Object> after = severity == null ? before : state(severity, reason, finalWho.actor());
            if (severity != null) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("dataset_id", inc.datasetId());
                p.put("basis", "set by a person");
                p.put("before", before);
                p.put("after", after);
                p.put("reason", reason);
                p.put("note", (inc.severity() == null ? "set to " : inc.severity() + " -> ") + severity + " by "
                        + finalWho.actor() + ": " + reason);
                steps.add(Step.event(CHANGED, p));
            }
            if (status != null) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("processing", "reviewed");
                p.put("decision_state", "declined");
                p.put("reason", reason);
                p.put("note", "sent back to review by " + finalWho.actor() + ": " + reason);
                steps.add(Step.of(Trigger.RETURN_TO_REVIEW, "cause_declined", p, reason));
            }
            IncidentLifecycle.Applied applied = lifecycle.apply(incidentId, finalWho, at, steps);
            EventLog.Stored first = applied.events().get(0);
            out.put("recorded", true);
            out.put("replayed", false);
            out.put("event", ref(first));
            out.put("before", before);
            out.putAll(after);
            out.put("status", applied.incident().status().name());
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
