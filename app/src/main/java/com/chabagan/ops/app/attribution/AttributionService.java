package com.chabagan.ops.app.attribution;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.api.ErrorCode;
import com.chabagan.ops.app.api.RoleGuard;
import com.chabagan.ops.app.incident.IncidentLifecycle;
import com.chabagan.ops.app.incident.IncidentLifecycle.Step;
import com.chabagan.ops.core.incident.IncidentStatus;
import com.chabagan.ops.core.incident.Permission;
import com.chabagan.ops.core.incident.Trigger;
import com.chabagan.ops.app.impact.ImpactService;
import com.chabagan.ops.app.impact.IncidentSeverityService;
import com.chabagan.ops.app.ingest.directory.DirectoryService;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.DatasetRepository;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.EvidenceLookup;
import com.chabagan.ops.app.store.IncidentRepository;
import com.chabagan.ops.app.store.IncidentRepository.Incident;
import com.chabagan.ops.core.attribution.Attribution;
import com.chabagan.ops.core.attribution.AttributionEngine;
import com.chabagan.ops.core.impact.Impact;
import com.chabagan.ops.core.observe.ChangeEventSource;
import com.chabagan.ops.core.observe.Clock;
import com.chabagan.ops.core.observe.ConfigRevision;
import com.chabagan.ops.core.observe.LogQuery;
import com.chabagan.ops.core.observe.MetricsQuery;
import com.chabagan.ops.core.observe.TraceQuery;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * R2 in the application: runs the core engine over a stored dataset, checks that every evidence id resolves to a
 * stored record, opens the incident, and records {@code cause_attributed} / {@code cause_declined} in its history.
 * A generated attribution is processing state; a human confirms, corrects or declines it ({@link #review}).
 */
@Service
public class AttributionService {

    public static final String ATTRIBUTED = "cause_attributed";
    public static final String DECLINED = "cause_declined";
    public static final String DETECTED = "incident_detected";
    static final String GENERATED = Attribution.GENERATED;
    static final String REVIEWED = "reviewed";

    /** What GET returns. {@code review} is the latest human decision on the incident, if any. */
    public record View(String incidentId, String datasetId, String scenario, String incidentStatus,
            Attribution attribution, Map<String, Object> historyEvent, Map<String, Object> review, Impact impact,
            Map<String, Object> severity) {
    }

    private final AttributionConfigService config;
    private final DirectoryService directory;
    private final MetricsQuery metrics;
    private final LogQuery logs;
    private final TraceQuery traces;
    private final ChangeEventSource changes;
    private final DatasetRepository datasets;
    private final IncidentRepository incidents;
    private final EvidenceLookup evidence;
    private final EventLog events;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ImpactService impacts;
    private final IncidentSeverityService severities;
    private final IncidentLifecycle lifecycle;
    private final RoleGuard roles;

    public AttributionService(AttributionConfigService config, DirectoryService directory, MetricsQuery metrics,
            LogQuery logs, TraceQuery traces, ChangeEventSource changes, DatasetRepository datasets,
            IncidentRepository incidents, EvidenceLookup evidence, EventLog events, Clock clock, ObjectMapper mapper,
            JdbcTemplate jdbc, PlatformTransactionManager tm, ImpactService impacts, IncidentSeverityService severities,
            IncidentLifecycle lifecycle, RoleGuard roles) {
        this.lifecycle = lifecycle;
        this.roles = roles;
        this.impacts = impacts;
        this.severities = severities;
        this.config = config;
        this.directory = directory;
        this.metrics = metrics;
        this.logs = logs;
        this.traces = traces;
        this.changes = changes;
        this.datasets = datasets;
        this.incidents = incidents;
        this.evidence = evidence;
        this.events = events;
        this.clock = clock;
        this.mapper = mapper;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(tm);
    }

    /** Pure computation over the stored dataset, with every evidence id checked against the store. */
    public Attribution compute(DatasetInfo d) {
        AttributionEngine engine = new AttributionEngine(config.current(), metrics, logs, traces, changes);
        Attribution a = engine.attribute(d.context(), directory.current().appliesTo());
        List<String> unresolved = evidence.unresolved(d.context().datasetId(), a.evidence().ids());
        if (unresolved.isEmpty()) {
            return a;
        }
        // Never present a claim resting on records the store does not hold: decline and say which.
        List<Attribution.Missing> missing = new ArrayList<>(a.missingEvidence());
        unresolved.forEach(id -> missing.add(new Attribution.Missing("record", "evidence id " + id
                + " does not resolve to a stored record")));
        return new Attribution(a.datasetId(), Attribution.DECLINED, a.processing(), null, a.symptomService(),
                a.failureMode(), a.failureModeDescription(), a.mechanism(), null, List.of(), null, a.evidence(),
                a.ruledOut(), List.of(), a.correlatedChanges(), missing,
                "Evidence ids " + unresolved + " do not resolve to stored records; which records support the claim?",
                "declined: unresolved evidence ids " + unresolved, a.classification(), a.decisionTime(), a.lookbackFrom(),
                a.notes(), a.failingServices());
    }

    /** Computes, opens the incident if needed, and records the result when it differs from the last one recorded. */
    public View attribute(DatasetInfo d, Actor who) {
        Attribution a = compute(d);
        Impact impact = impacts.assess(d, a, who);
        String service = a.symptomService() != null ? a.symptomService() : "(unknown)";
        String datasetId = d.context().datasetId();
        Instant at = clock.now();
        return tx.execute(status -> {
            incidents.lock(datasetId, service);
            Incident inc = incidents.latest(datasetId, service).orElseGet(() -> {
                String id = lifecycle.open(datasetId, service, who, at,
                        "opened for attribution of the failures seen in dataset " + datasetId);
                return incidents.find(id).orElseThrow();
            });
            String stream = stream(inc.incidentId());
            Optional<EventLog.Stored> last = latestGenerated(stream);
            JsonNode now = canonical(a);
            Map<String, Object> ref = new LinkedHashMap<>();
            if (last.isPresent() && now.equals(last.get().payload().get("attribution"))) {
                ref.put("recorded", false);
                ref.put("event_id", last.get().id());
                ref.put("reason", "unchanged since event " + last.get().id());
            } else {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("incident_id", inc.incidentId());
                p.put("dataset_id", datasetId);
                p.put("processing", GENERATED);
                p.put("decision_state", "unreviewed");
                p.put("note", a.attributed() ? a.summary() : a.reviewQuestion());
                p.put("attribution", a);
                IncidentStatus current = lifecycle.state(inc.incidentId()).status();
                IncidentStatus outcome = a.attributed() ? IncidentStatus.ATTRIBUTED : IncidentStatus.NEEDS_REVIEW;
                String type = a.attributed() ? ATTRIBUTED : DECLINED;
                // The pipeline may move an incident that is still being attributed. Once a human owns the decision
                // (NEEDS_REVIEW, ATTRIBUTED or later) a regenerated attribution is recorded but the status stays.
                boolean pipelineOwned = current == IncidentStatus.DETECTED || current == IncidentStatus.ATTRIBUTING;
                List<Step> steps = pipelineOwned
                        ? stepsTo(current, outcome, type, p, "attribution generated by the pipeline")
                        : List.of(Step.event(type, p));
                if (!pipelineOwned) {
                    p.put("note", p.get("note") + " (recorded as processing state; the incident stays " + current + ")");
                }
                EventLog.Stored e = lifecycle.apply(inc.incidentId(), who, at, steps).domainEvent();
                ref.put("recorded", true);
                ref.put("event_id", e.id());
                ref.put("type", e.type());
            }
            severities.applyComputed(incidents.find(inc.incidentId()).orElseThrow(), impact, at);
            Incident fresh = incidents.find(inc.incidentId()).orElseThrow();
            Map<String, Object> sev = new LinkedHashMap<>();
            sev.put("severity", fresh.severity());
            sev.put("severity_reason", fresh.severityReason());
            sev.put("severity_set_by", fresh.severitySetBy());
            sev.put("computed_severity", impact.severity().level());
            sev.put("computed_reason", impact.severity().reason());
            return new View(fresh.incidentId(), datasetId, d.context().scenario(), fresh.status(), a, ref,
                    latestReview(stream).orElse(null), impact, sev);
        });
    }

    // ------------------------------------------------------------------------------------------------- review

    /**
     * POST /incidents/{id}/attribution. Validation order (Section 12): fields, then identifiers, then idempotency (none
     * for a review), then authorisation (P5), then state.
     */
    public Map<String, Object> review(String incidentId, JsonNode body, Actor headers) {
        // 1. field presence and type
        if (body == null || !body.isObject()) {
            throw bad("invalid_body", "The body must be a JSON object", Map.of());
        }
        String decision = text(body, "decision");
        if (decision != null && !Set.of("confirm", "correct", "decline").contains(decision)) {
            throw bad("invalid_field", "'decision' must be confirm, correct or decline",
                    Map.of("field", "decision", "value", decision));
        }
        String actor = Optional.ofNullable(text(body, "actor")).orElse(blankToNull(headers.actor(), Actor.SYSTEM.actor()));
        if (actor == null) {
            throw bad("missing_field", "'actor' is required (in the body or the X-Actor header): a review is a human act",
                    Map.of("field", "actor"));
        }
        Actor stated = Actor.of(actor, headers.role());   // the role is taken from X-Role only, never from the body
        String reason = text(body, "reason");
        String objectKind = text(body, "object_kind");
        String objectName = text(body, "object_name");
        String changeEvent = text(body, "change_event");
        List<String> fields = new ArrayList<>(strings(body, "fields"));
        String field = text(body, "field");
        if (field != null) {
            fields.add(0, field);
        }
        String previous = text(body, "previous_value");
        String current = text(body, "current_value");
        List<String> ruledOutAdded = strings(body, "ruled_out");
        List<String> evidenceIds = strings(body, "evidence_ids");
        boolean names = objectKind != null || objectName != null || changeEvent != null || !fields.isEmpty();
        if (names) {
            List<String> absent = new ArrayList<>();
            if (objectKind == null) absent.add("object_kind");
            if (objectName == null) absent.add("object_name");
            if (changeEvent == null) absent.add("change_event");
            if (fields.isEmpty()) absent.add("field");
            if (!absent.isEmpty()) {
                throw bad("missing_field", "A named cause needs object_kind, object_name, field and change_event",
                        Map.of("missing", absent));
            }
            if ((previous != null || current != null) && fields.size() != 1) {
                throw bad("invalid_field", "previous_value / current_value need exactly one field", Map.of("fields", fields));
            }
        }
        if (decision == null && !names) {
            throw bad("missing_field", "Give 'decision' (confirm, correct, decline) or the cause being confirmed",
                    Map.of("field", "decision"));
        }
        if ("decline".equals(decision) && reason == null) {
            throw bad("missing_field", "Declining an attribution needs a 'reason'", Map.of("field", "reason"));
        }
        if ("correct".equals(decision)) {
            if (!names) {
                throw bad("missing_field", "A correction names the cause: object_kind, object_name, field, change_event",
                        Map.of("field", "object_kind"));
            }
            if (reason == null) {
                throw bad("missing_field", "A correction needs a 'reason'", Map.of("field", "reason"));
            }
        }

        // 2. identifier resolution
        Incident inc = incidents.find(incidentId).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                "unknown_incident", "Incident '" + incidentId + "' was not found; no other incident is substituted",
                Map.of("incident_id", incidentId)));
        DatasetInfo d = datasets.find(inc.datasetId()).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                "unknown_dataset", "The dataset of incident " + incidentId + " is no longer loaded; replay it first",
                Map.of("incident_id", incidentId, "dataset_id", inc.datasetId())));
        List<ConfigRevision> named = names ? resolveNamed(d, objectKind, objectName, changeEvent, fields, previous, current)
                : List.of();
        if (!evidenceIds.isEmpty()) {
            List<String> unresolved = evidence.unresolved(inc.datasetId(), evidenceIds);
            if (!unresolved.isEmpty()) {
                throw new ApiException(HttpStatus.NOT_FOUND, "unknown_evidence",
                        "Evidence ids do not name stored records of this incident's dataset", Map.of("unknown", unresolved));
            }
        }
        // 3. idempotency: a review is not an action; repeating it appends another history entry.
        // 4. authorisation
        Actor who = roles.require(stated, Permission.REVIEW_ATTRIBUTION);

        // 5. state preconditions
        String stream = stream(incidentId);
        EventLog.Stored gen = latestGenerated(stream).orElseThrow(() -> new ApiException(HttpStatus.CONFLICT,
                "invalid_transition", "No attribution has been generated for " + incidentId + " yet",
                Map.of("current_status", inc.status(), "next_step", "GET /scenarios/" + inc.datasetId() + "/attribution")));
        Attribution generated = mapper.convertValue(gen.payload().get("attribution"), Attribution.class);
        boolean same = names && sameCause(generated, objectKind, objectName, changeEvent, fields);
        String effective = decision != null ? decision : same ? "confirm" : "correct";
        if ("confirm".equals(effective)) {
            if (!generated.attributed()) {
                throw new ApiException(HttpStatus.CONFLICT, "invalid_transition", "The generated attribution of "
                        + incidentId + " was declined; there is no cause to confirm. Correct it with a named cause instead",
                        Map.of("current_status", inc.status(), "generated_status", generated.status()));
            }
            if (names && !same) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "cause_mismatch", "The named cause differs from the "
                        + "generated one; use decision 'correct' with a reason", Map.of("generated", causeOf(generated)));
            }
        }
        if ("correct".equals(effective) && reason == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "missing_reason", "The named cause differs from the "
                    + "generated one, so this is a correction, and a correction needs a 'reason'",
                    Map.of("generated", causeOf(generated)));
        }

        Instant at = clock.now();
        return tx.execute(s -> {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("incident_id", incidentId);
            p.put("dataset_id", inc.datasetId());
            p.put("processing", REVIEWED);
            p.put("generated_event_id", gen.id());
            p.put("reason", reason);
            p.put("ruled_out_added", ruledOutAdded);
            p.put("evidence_ids_added", evidenceIds);
            String type;
            IncidentStatus outcome;
            Map<String, Object> after = null;
            switch (effective) {
                case "confirm" -> {
                    type = ATTRIBUTED;
                    outcome = IncidentStatus.ATTRIBUTED;
                    p.put("decision_state", "confirmed");
                    p.put("note", "confirmed: " + generated.summary());
                    p.put("cause", causeOf(generated));
                }
                case "correct" -> {
                    type = ATTRIBUTED;
                    outcome = IncidentStatus.ATTRIBUTED;
                    after = correctedCause(named);
                    p.put("decision_state", "corrected");
                    p.put("note", "corrected by " + who.actor() + ": " + reason);
                    p.put("before", causeOf(generated));
                    p.put("after", after);
                    p.put("cause", after);
                }
                default -> {
                    type = DECLINED;
                    outcome = IncidentStatus.NEEDS_REVIEW;
                    p.put("decision_state", "declined");
                    p.put("note", "declined by " + who.actor() + ": " + reason);
                    p.put("before", causeOf(generated));
                }
            }
            IncidentStatus before = lifecycle.state(incidentId).status();
            if (com.chabagan.ops.core.incident.Incident.routeToAttributionOutcome(before, outcome).isEmpty()) {
                throw invalidReview(incidentId, before, effective);
            }
            IncidentLifecycle.Applied applied = lifecycle.apply(incidentId, who, at,
                    stepsTo(before, outcome, type, p, effective + " by " + who.actor()));
            EventLog.Stored e = applied.domainEvent();
            if (after != null) {
                jdbc.update("""
                        INSERT INTO corrections (incident_id, kind, before, after, actor, role, reason, event_id, at)
                        VALUES (?, 'attribution', ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?)""", incidentId,
                        json(causeOf(generated)), json(after), who.actor(), who.role(), reason, e.id(),
                        OffsetDateTime.ofInstant(at, ZoneOffset.UTC));
            }
            String status = applied.incident().status().name();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("incident_id", incidentId);
            out.put("decision", effective);
            out.put("decision_state", p.get("decision_state"));
            out.put("status", status);
            out.put("event", Map.of("id", e.id(), "type", e.type(), "actor", e.actor(), "role", e.role()));
            out.put("cause", p.get("cause"));
            out.put("reason", reason);
            return out;
        });
    }

    /** The revisions a named cause stands for; unknown object, commit or field is 404, never a near match. */
    private List<ConfigRevision> resolveNamed(DatasetInfo d, String kind, String name, String sha, List<String> fields,
            String previous, String current) {
        List<ConfigRevision> all = changes.configRevisions(d.context().datasetId(), null, Integer.MAX_VALUE, 0);
        if (all.stream().noneMatch(r -> sha.equals(r.commitSha()))) {
            throw new ApiException(HttpStatus.NOT_FOUND, "unknown_change_event", "No revision of this dataset has commit '"
                    + sha + "'", Map.of("change_event", sha));
        }
        if (all.stream().noneMatch(r -> kind.equals(r.objectKind()) && name.equals(r.objectName()))) {
            throw new ApiException(HttpStatus.NOT_FOUND, "unknown_object", "No revision of this dataset touches "
                    + kind + "/" + name, Map.of("object_kind", kind, "object_name", name));
        }
        List<ConfigRevision> out = new ArrayList<>();
        for (String f : new LinkedHashSet<>(fields)) {
            ConfigRevision r = all.stream().filter(x -> sha.equals(x.commitSha()) && kind.equals(x.objectKind())
                    && name.equals(x.objectName()) && f.equals(x.field())).findFirst()
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "unknown_revision", "Commit " + sha
                            + " does not change " + f + " on " + kind + "/" + name,
                            Map.of("change_event", sha, "field", f)));
            out.add(r);
        }
        if (previous != null && !previous.equals(out.get(0).previousValue())
                || current != null && !current.equals(out.get(0).currentValue())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "value_mismatch", "The stated values differ from "
                    + "the recorded revision " + out.get(0).id(), Map.of("recorded_previous", String.valueOf(out.get(0)
                            .previousValue()), "recorded_current", String.valueOf(out.get(0).currentValue())));
        }
        return out;
    }

    private static boolean sameCause(Attribution g, String kind, String name, String sha, List<String> fields) {
        if (!g.attributed() || g.object() == null || g.changeEvent() == null) {
            return false;
        }
        Set<String> gen = new LinkedHashSet<>();
        g.fields().forEach(f -> gen.add(f.field()));
        return kind.equals(g.object().kind()) && name.equals(g.object().name()) && sha.equals(g.changeEvent().commitSha())
                && gen.containsAll(fields);
    }

    private static Map<String, Object> causeOf(Attribution a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", a.status());
        m.put("cause_kind", a.causeKind());
        m.put("object", a.object() == null ? null : a.object().ref());
        m.put("fields", a.fields());
        m.put("change_event", a.changeEvent() == null ? null : a.changeEvent().commitSha());
        m.put("summary", a.summary());
        return m;
    }

    private static Map<String, Object> correctedCause(List<ConfigRevision> revs) {
        ConfigRevision h = revs.get(0);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", Attribution.ATTRIBUTED);
        m.put("cause_kind", Attribution.CONFIG_CHANGE);
        m.put("object", h.objectKind() + "/" + h.objectName());
        m.put("fields", revs.stream().map(r -> new Attribution.FieldChange(r.field(), r.previousValue(), r.currentValue(),
                r.id())).toList());
        m.put("change_event", h.commitSha());
        m.put("committed_at", h.committedAt());
        m.put("merged_at", h.mergedAt());
        m.put("synced_at", h.syncedAt());
        m.put("author", h.author());
        return m;
    }

    // ---------------------------------------------------------------------------------------------- helpers

    /** The steps from {@code from} to the attribution outcome; the domain event rides on the last trigger. */
    private static List<Step> stepsTo(IncidentStatus from, IncidentStatus outcome, String eventType,
            Map<String, Object> payload, String reason) {
        List<Trigger> route = com.chabagan.ops.core.incident.Incident.routeToAttributionOutcome(from, outcome)
                .orElseThrow();
        if (route.isEmpty()) {
            return List.of(Step.event(eventType, payload));
        }
        List<Step> steps = new ArrayList<>();
        for (int i = 0; i < route.size() - 1; i++) {
            steps.add(Step.transition(route.get(i), reason));
        }
        steps.add(Step.of(route.get(route.size() - 1), eventType, payload, reason));
        return steps;
    }

    private static ApiException invalidReview(String incidentId, IncidentStatus status, String decision) {
        return new ApiException(ErrorCode.INVALID_TRANSITION, "The incident is " + status + "; an attribution "
                + "review (" + decision + ") is not a valid transition from there. It stays " + status,
                Map.of("incident_id", incidentId, "current_status", status.name(), "attempted", "attribution " + decision,
                        "prior_state_retained", true));
    }

    static String stream(String incidentId) {
        return "incident:" + incidentId;
    }

    private Optional<EventLog.Stored> latestGenerated(String stream) {
        List<EventLog.Stored> all = events.stream(stream);
        for (int i = all.size() - 1; i >= 0; i--) {
            EventLog.Stored e = all.get(i);
            if ((ATTRIBUTED.equals(e.type()) || DECLINED.equals(e.type()))
                    && GENERATED.equals(e.payload().path("processing").asText())) {
                return Optional.of(e);
            }
        }
        return Optional.empty();
    }

    private Optional<Map<String, Object>> latestReview(String stream) {
        List<EventLog.Stored> all = events.stream(stream);
        for (int i = all.size() - 1; i >= 0; i--) {
            EventLog.Stored e = all.get(i);
            if (REVIEWED.equals(e.payload().path("processing").asText())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("event_id", e.id());
                m.put("type", e.type());
                m.put("actor", e.actor());
                m.put("role", e.role());
                m.put("at", e.at());
                m.put("decision_state", e.payload().path("decision_state").asText());
                m.put("reason", e.payload().path("reason").isNull() ? null : e.payload().path("reason").asText());
                return Optional.of(m);
            }
        }
        return Optional.empty();
    }

    private JsonNode canonical(Object value) {
        try {
            return mapper.readTree(mapper.writeValueAsString(value));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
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

    private static List<String> strings(JsonNode body, String key) {
        JsonNode n = body.get(key);
        if (n == null || n.isNull()) {
            return List.of();
        }
        if (!n.isArray()) {
            throw bad("invalid_field", "'" + key + "' must be a list of strings", Map.of("field", key));
        }
        List<String> out = new ArrayList<>();
        for (JsonNode e : n) {
            if (!e.isTextual()) {
                throw bad("invalid_field", "'" + key + "' must be a list of strings", Map.of("field", key));
            }
            out.add(e.asText());
        }
        return out;
    }

    /** A header actor of "system" means no actor was stated. */
    private static String blankToNull(String s, String systemDefault) {
        return s == null || s.isBlank() || s.equals(systemDefault) ? null : s;
    }

    private static ApiException bad(String code, String message, Object detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message, detail);
    }
}
