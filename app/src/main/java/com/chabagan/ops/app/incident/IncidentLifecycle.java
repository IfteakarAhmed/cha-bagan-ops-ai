package com.chabagan.ops.app.incident;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.api.ErrorCode;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.app.store.IncidentRepository;
import com.chabagan.ops.core.incident.EventTypes;
import com.chabagan.ops.core.incident.IllegalTransitionException;
import com.chabagan.ops.core.incident.Incident;
import com.chabagan.ops.core.incident.Permission;
import com.chabagan.ops.core.notify.Notification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.chabagan.ops.core.incident.Snapshot;
import com.chabagan.ops.core.incident.Transition;
import com.chabagan.ops.core.incident.Trigger;
import com.chabagan.ops.core.incident.VerificationMissingException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;

/**
 * The only place an incident's status changes. It folds the incident's events, asks the core state machine whether a
 * trigger is legal, appends the domain event and a {@code status_changed} event in one transaction, and refreshes the
 * row from the events. Nothing else (attribution, severity, the API) writes status.
 */
@Service
public class IncidentLifecycle {

    private static final Logger log = LoggerFactory.getLogger(IncidentLifecycle.class);

    /** One step of a command: an optional domain event and an optional trigger. */
    public record Step(Trigger trigger, String eventType, Map<String, Object> payload, String reason, String idempotencyKey) {

        public static Step of(Trigger trigger, String eventType, Map<String, Object> payload, String reason) {
            return new Step(trigger, eventType, payload, reason, null);
        }

        public static Step transition(Trigger trigger, String reason) {
            return new Step(trigger, null, Map.of(), reason, null);
        }

        public static Step event(String eventType, Map<String, Object> payload) {
            return new Step(null, eventType, payload, null, null);
        }

        public Step withKey(String key) {
            return new Step(trigger, eventType, payload, reason, key);
        }
    }

    /** What a command wrote. */
    public record Applied(List<EventLog.Stored> events, List<Transition> transitions, Snapshot incident) {

        public EventLog.Stored domainEvent() {
            return events.stream().filter(e -> !EventTypes.STATUS_CHANGED.equals(e.type())).findFirst().orElse(null);
        }
    }

    private final EventLog events;
    private final IncidentRepository incidents;
    private final IncidentProjector projector;
    private final TransactionTemplate tx;
    private final TransactionTemplate isolated;
    private final Notification notifier;
    private final RolesConfig roles;

    public IncidentLifecycle(EventLog events, IncidentRepository incidents, IncidentProjector projector,
            PlatformTransactionManager tm, Notification notifier, RolesConfig roles) {
        this.notifier = notifier;
        this.roles = roles;
        this.events = events;
        this.incidents = incidents;
        this.projector = projector;
        this.tx = new TransactionTemplate(tm);
        this.isolated = new TransactionTemplate(tm);
        this.isolated.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Opens an incident: allocates the id, records {@code incident_detected}, projects the row. DETECTED. */
    public String open(String datasetId, String service, Actor who, Instant at, String note) {
        String id = incidents.nextId();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("incident_id", id);
        p.put("dataset_id", datasetId);
        p.put("service", service);
        p.put("note", note);
        events.append(IncidentProjector.stream(id), "incident", EventTypes.INCIDENT_DETECTED, p, who, at);
        projector.project(id);
        return id;
    }

    /** The incident as its events say it is. */
    public Snapshot state(String incidentId) {
        return projector.rebuild(incidentId).orElseThrow(() -> new ApiException(ErrorCode.UNKNOWN_REFERENCE,
                "Incident '" + incidentId + "' was not found; no other incident is substituted",
                Map.of("kind", "incident", "incident_id", incidentId)));
    }

    /**
     * Runs the steps in order, all or nothing. An illegal step throws 409 INVALID_TRANSITION (or VERIFICATION_MISSING
     * for a closure with no verification) and, when no outer transaction is open, records an {@code action_refused}
     * event so the refusal is in the history. The incident is left as it was.
     */
    public Applied apply(String incidentId, Actor who, Instant at, List<Step> steps) {
        try {
            Applied applied = tx.execute(s -> run(incidentId, who, at, steps));
            tellPeople(applied, at);
            return applied;
        } catch (Refusal r) {
            if (!TransactionSynchronizationManager.isActualTransactionActive()) {
                isolated.executeWithoutResult(s -> record(incidentId, who, at, r));
            }
            throw r.error;
        }
    }

    /**
     * Observer: an escalation or an approval request is something a person must act on, so the Notification port is told,
     * whoever caused it. Best effort by contract: a notifier that fails is logged and never undoes or stops the handling.
     */
    private void tellPeople(Applied applied, Instant at) {
        for (EventLog.Stored e : applied.events()) {
            boolean escalated = EventTypes.INCIDENT_ESCALATED.equals(e.type());
            if (!escalated && !EventTypes.APPROVAL_REQUESTED.equals(e.type())) {
                continue;
            }
            try {
                String id = e.payload().path("incident_id").asText(applied.incident().incidentId());
                var holders = roles.current().holders(escalated ? Permission.RESUME : Permission.APPROVE);
                String note = e.payload().path("note").asText(e.type());
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("event_id", e.id());
                detail.put("event_type", e.type());
                detail.put("actor", e.actor());
                if (e.payload().has("trajectory")) {
                    detail.put("trajectory_steps", e.payload().get("trajectory").size());
                }
                notifier.notify(new Notification.Notice(id, e.type(), List.copyOf(holders),
                        escalated ? id + " needs a person: automatic handling stopped" : id + " is waiting for approval",
                        note, at, detail));
            } catch (RuntimeException ex) {
                log.warn("notification for {} failed and was skipped: {}", e.type(), ex.toString());
            }
        }
    }

    /** Records a refusal the caller decided on (for example a closure the role guard let through but state refused). */
    public void recordRefusal(String incidentId, Actor who, Instant at, String attempted, ErrorCode code, String reason,
            String currentStatus) {
        recordRefusal(incidentId, who, at, attempted, code, reason, currentStatus, Map.of());
    }

    /** As above, with more facts in the event (the guard, its reason and evidence for a safety refusal). */
    public void recordRefusal(String incidentId, Actor who, Instant at, String attempted, ErrorCode code, String reason,
            String currentStatus, Map<String, Object> extra) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.putAll(extra);
        p.put("incident_id", incidentId);
        p.put("attempted", attempted);
        p.put("refused_with", code.name());
        p.put("reason", reason);
        p.put("current_status", currentStatus);
        p.put("note", "refused (" + code.name() + "): " + reason);
        events.append(IncidentProjector.stream(incidentId), "incident", EventTypes.ACTION_REFUSED, p, who, at);
    }

    private Applied run(String incidentId, Actor who, Instant at, List<Step> steps) {
        incidents.lockRow(incidentId);
        Snapshot snap = state(incidentId);
        Incident incident = Incident.of(snap.status(), snap.verified());
        List<EventLog.Stored> written = new ArrayList<>();
        List<Transition> done = new ArrayList<>();
        for (Step step : steps) {
            EventLog.Stored domain = null;
            if (step.eventType() != null) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("incident_id", incidentId);
                p.putAll(step.payload());
                domain = events.append(IncidentProjector.stream(incidentId), "incident", step.eventType(), p, who, at,
                        step.idempotencyKey());
                written.add(domain);
            }
            if (step.trigger() != null) {
                Transition t = move(incident, step.trigger(), incidentId);
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("incident_id", incidentId);
                p.put("from", t.from().name());
                p.put("to", t.to().name());
                p.put("trigger", t.trigger().name());
                p.put("reason", step.reason());
                p.put("caused_by_event", domain == null ? null : domain.id());
                p.put("note", t.from() + " -> " + t.to() + (step.reason() == null ? "" : ": " + step.reason()));
                written.add(events.append(IncidentProjector.stream(incidentId), "incident", EventTypes.STATUS_CHANGED, p, who, at));
                done.add(t);
            }
        }
        Snapshot after = projector.project(incidentId).orElseThrow();
        return new Applied(written, done, after);
    }

    private Transition move(Incident incident, Trigger trigger, String incidentId) {
        try {
            return incident.apply(trigger);
        } catch (IllegalTransitionException e) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("incident_id", incidentId);
            d.put("current_status", e.current().name());
            d.put("attempted", e.attempted().name());
            d.put("allowed_now", e.allowed().stream().map(Enum::name).sorted().toList());
            d.put("prior_state_retained", true);
            throw new Refusal(new ApiException(ErrorCode.INVALID_TRANSITION, "The incident is " + e.current()
                    + "; " + e.attempted() + " is not a valid transition from there. It stays " + e.current(), d),
                    incidentId, trigger.name(), e.current().name());
        } catch (VerificationMissingException e) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("incident_id", incidentId);
            d.put("current_status", e.current().name());
            d.put("next_step", "POST /incidents/" + incidentId + "/verification with recovered=true");
            d.put("prior_state_retained", true);
            throw new Refusal(new ApiException(ErrorCode.VERIFICATION_MISSING, e.getMessage()
                    + ". The incident stays " + e.current(), d), incidentId, trigger.name(), e.current().name());
        }
    }

    /** A refused step: rolls the transaction back, then is recorded and rethrown as the API error. */
    private static final class Refusal extends RuntimeException {
        private final transient ApiException error;
        private final transient String incidentId;
        private final transient String attempted;
        private final transient String status;

        Refusal(ApiException error, String incidentId, String attempted, String status) {
            super(error.getMessage(), null, false, false);
            this.error = error;
            this.incidentId = incidentId;
            this.attempted = attempted;
            this.status = status;
        }
    }

    private void record(String incidentId, Actor who, Instant at, Refusal r) {
        recordRefusal(incidentId, who, at, r.attempted, ErrorCode.valueOf(r.error.code()), r.error.getMessage(), r.status);
    }
}
