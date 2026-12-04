package com.chabagan.ops.app.incident;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.api.ErrorCode;
import com.chabagan.ops.app.api.Fields;
import com.chabagan.ops.app.api.RoleGuard;
import com.chabagan.ops.app.incident.IncidentLifecycle.Applied;
import com.chabagan.ops.app.incident.IncidentLifecycle.Step;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.IdempotencyStore;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.app.store.IncidentRepository;
import com.chabagan.ops.app.store.OutboxRepository;
import com.chabagan.ops.app.store.StoreHealth;
import com.chabagan.ops.app.safety.PlanKinds;
import com.chabagan.ops.core.incident.EventTypes;
import com.chabagan.ops.core.incident.Incident;
import com.chabagan.ops.core.incident.IncidentStatus;
import com.chabagan.ops.core.incident.Permission;
import com.chabagan.ops.core.incident.Snapshot;
import com.chabagan.ops.core.incident.Trigger;
import com.chabagan.ops.core.observe.Clock;
import com.chabagan.ops.core.safety.Decision;
import com.chabagan.ops.core.safety.Verdict;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * POST /incidents/{id}/actions and POST /incidents/{id}/actions/{action_id}/undo. Validates in the Section 12 order
 * (fields, identifiers, idempotency, authorisation and approval, state), runs the safety gate again, and then, in ONE
 * transaction, writes the {@code action_requested} event, the status move, the outbox row and the idempotency record.
 * It never touches the cluster: the worker does, from the outbox (Transactional Outbox + Command).
 */
@Service
public class ActionService {

    private final IncidentLifecycle lifecycle;
    private final RoleGuard roles;
    private final EventLog events;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final ExecutionGate gate;
    private final IdempotencyStore idempotency;
    private final OutboxRepository outbox;
    private final ActionOutcomes outcomes;
    private final StoreHealth health;
    private final IncidentRepository incidents;
    private final TransactionTemplate tx;

    public ActionService(IncidentLifecycle lifecycle, RoleGuard roles, EventLog events, Clock clock, ObjectMapper mapper,
            ExecutionGate gate, IdempotencyStore idempotency, OutboxRepository outbox, ActionOutcomes outcomes,
            StoreHealth health, IncidentRepository incidents, PlatformTransactionManager tm) {
        this.lifecycle = lifecycle;
        this.roles = roles;
        this.events = events;
        this.clock = clock;
        this.mapper = mapper;
        this.gate = gate;
        this.idempotency = idempotency;
        this.outbox = outbox;
        this.outcomes = outcomes;
        this.health = health;
        this.incidents = incidents;
        this.tx = new TransactionTemplate(tm);
    }

    /** What the transaction decided: a fresh request, or a key somebody else recorded first. */
    private record Enqueued(Applied applied, IdempotencyStore.Record raced) {
    }

    // ------------------------------------------------------------------------------------------------ execute

    public Map<String, Object> execute(String incidentId, JsonNode body, Actor headers) {
        // 1. field presence and type
        Fields f = Fields.of(body);
        String planId = f.string("plan_id");
        String actionId = f.string("action_id");
        String action = f.string("action");
        String target = f.string("target");
        String key = f.string("idempotency_key");
        Actor stated = CommandSupport.stated(f, headers);
        // 2. identifier resolution
        Snapshot snap = lifecycle.state(incidentId);
        JsonNode plan = gate.plan(incidentId, planId).orElseThrow(() -> unknownPlan(incidentId, planId));
        JsonNode planned = ExecutionGate.action(plan, actionId).orElseThrow(() -> unknownAction(incidentId, planId, actionId));
        if (!planned.path("action").asText().equals(action) || !planned.path("target").asText().equals(target)) {
            throw new ApiException(ErrorCode.INVALID_INPUT, HttpStatus.UNPROCESSABLE_ENTITY,
                    "'action' and 'target' differ from what plan " + planId + " says for " + actionId,
                    Map.of("planned", Map.of("action", planned.path("action").asText(), "target", planned.path("target").asText())));
        }
        Instant at = clock.now();
        // 3. idempotency: the same key again is answered with the original outcome, whatever the status is now.
        String hash = IdempotencyStore.hash(OutboxRepository.APPLY, planId, actionId, action, target);
        Optional<IdempotencyStore.Record> prior = idempotency.find(incidentId, key);
        if (prior.isPresent()) {
            return replay(incidentId, prior.get(), hash, stated, at);
        }
        // 4. authorisation, then approval through the safety gate
        Actor who = roles.require(stated, Permission.EXECUTE);
        failClosed();
        String approver = gate.approver(incidentId, planId, actionId);
        Decision decision = gate.atRequest(incidentId, snap.datasetId(), planned, actionId, key, approver);
        if (decision != null && decision.refused()) {
            Verdict r = decision.refusal();
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("kind", PlanKinds.kind(r.guard()));
            d.put("guard", r.guard());
            d.put("reason", r.reason());
            d.put("evidence", r.evidence());
            d.put("plan_id", planId);
            d.put("action_id", actionId);
            d.put("current_status", snap.status().name());
            d.put("prior_state_retained", true);
            String why = r.reason() + " The incident stays " + snap.status();
            lifecycle.recordRefusal(incidentId, who, at, "execute " + actionId, ErrorCode.INVALID_TRANSITION, why,
                    snap.status().name(), refusalFacts(planId, actionId, r));
            throw new ApiException(ErrorCode.INVALID_TRANSITION, why, d);
        }
        boolean needsApproval = planned.path("requires_approval").asBoolean() || (decision != null && decision.held());
        if (needsApproval && approver == null) {
            throw missingApproval(incidentId, snap, planId, actionId, decision, who, at);
        }
        // 5. state, and the write: one transaction, nothing applied.
        Enqueued result;
        try {
            result = tx.execute(s -> enqueueApply(incidentId, who, at, planId, actionId, action, target, key, hash, approver, decision));
        } catch (ApiException e) {
            recordStateRefusal(incidentId, who, at, "execute " + actionId, e);
            throw e;
        } catch (DataAccessException | TransactionException e) {
            throw storeDown(e);
        }
        if (result.raced() != null) {
            return replay(incidentId, result.raced(), hash, stated, at);
        }
        Map<String, Object> out = CommandSupport.result(result.applied());
        out.put("plan_id", planId);
        out.put("action_id", actionId);
        out.put("replayed", false);
        out.put("action_status", ActionOutcomes.QUEUED);
        out.put("outcome", Map.of("result", "queued", "note",
                "accepted and stored; the worker applies it once. Poll GET /incidents/" + incidentId + "/actions/" + actionId));
        return out;
    }

    private Enqueued enqueueApply(String incidentId, Actor who, Instant at, String planId, String actionId, String action,
            String target, String key, String hash, String approver, Decision decision) {
        incidents.lockRow(incidentId);
        Optional<IdempotencyStore.Record> raced = idempotency.find(incidentId, key);
        if (raced.isPresent()) {
            return new Enqueued(null, raced.get());               // lost a race for the same key: it is a replay
        }
        Snapshot cur = lifecycle.state(incidentId);
        for (OutboxRepository.Row r : outbox.forIncident(incidentId)) {
            if (OutboxRepository.APPLY.equals(r.kind()) && actionId.equals(r.actionId()) && !OutboxRepository.FAILED.equals(r.status())) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("kind", "action_already_requested");
                d.put("incident_id", incidentId);
                d.put("plan_id", planId);
                d.put("action_id", actionId);
                d.put("idempotency_key_used", r.idempotencyKey());
                d.put("current_status", cur.status().name());
                d.put("prior_state_retained", true);
                throw new ApiException(ErrorCode.INVALID_TRANSITION, "Action " + actionId + " was already requested with key '"
                        + r.idempotencyKey() + "' (" + r.status() + "). A second key would apply it twice; use the same key to see its outcome. "
                        + "The incident stays " + cur.status(), d);
            }
        }
        List<Step> steps = new ArrayList<>();
        if (cur.status() != IncidentStatus.EXECUTING) {
            steps.add(Step.transition(Trigger.BEGIN_EXECUTION, "executing " + actionId));
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("kind", OutboxRepository.APPLY);
        p.put("plan_id", planId);
        p.put("action_id", actionId);
        p.put("action", action);
        p.put("target", target);
        p.put("approved_by", approver);
        p.put("gate", decision == null ? null : decision.verdicts().stream().map(Verdict::toMap).toList());
        p.put("note", "action " + actionId + " (" + action + " on " + target + ") queued by " + who.actor()
                + (approver == null ? "" : ", approved by " + approver) + "; the worker applies it");
        steps.add(Step.event(EventTypes.ACTION_REQUESTED, p).withKey(key));
        Applied applied = lifecycle.apply(incidentId, who, at, steps);
        EventLog.Stored requested = applied.events().stream().filter(e -> EventTypes.ACTION_REQUESTED.equals(e.type())).findFirst().orElseThrow();
        idempotency.insert(incidentId, key, OutboxRepository.APPLY, hash, requested.id());
        outbox.insert(OutboxRepository.APPLY, incidentId, actionId, key, requested.id(), Map.of("plan_id", planId, "action", action,
                "target", target));
        return new Enqueued(applied, null);
    }

    // -------------------------------------------------------------------------------------------------- undo

    public Map<String, Object> undo(String incidentId, String actionId, JsonNode body, Actor headers) {
        Fields f = Fields.of(body);
        String key = f.string("idempotency_key");
        String reason = f.string("reason");
        Actor stated = CommandSupport.stated(f, headers);
        lifecycle.state(incidentId);
        if (executed(incidentId, actionId) == null && !inAnyPlan(incidentId, actionId)) {
            throw unknownAction(incidentId, null, actionId);
        }
        Instant at = clock.now();
        String hash = IdempotencyStore.hash(OutboxRepository.UNDO, actionId);
        Optional<IdempotencyStore.Record> prior = idempotency.find(incidentId, key);
        if (prior.isPresent()) {
            return replay(incidentId, prior.get(), hash, stated, at);
        }
        Actor who = roles.require(stated, Permission.EXECUTE);
        failClosed();
        Enqueued result;
        try {
            result = tx.execute(s -> enqueueUndo(incidentId, who, at, actionId, key, hash, reason));
        } catch (ApiException e) {
            recordStateRefusal(incidentId, who, at, "undo " + actionId, e);
            throw e;
        } catch (DataAccessException | TransactionException e) {
            throw storeDown(e);
        }
        if (result.raced() != null) {
            return replay(incidentId, result.raced(), hash, stated, at);
        }
        Map<String, Object> out = CommandSupport.result(result.applied());
        out.put("action_id", actionId);
        out.put("replayed", false);
        out.put("action_status", "UNDO_" + ActionOutcomes.QUEUED);
        out.put("outcome", Map.of("result", "queued", "note", "the undo is stored; the worker restores the recorded values once"));
        return out;
    }

    private Enqueued enqueueUndo(String incidentId, Actor who, Instant at, String actionId, String key, String hash, String reason) {
        incidents.lockRow(incidentId);
        Optional<IdempotencyStore.Record> raced = idempotency.find(incidentId, key);
        if (raced.isPresent()) {
            return new Enqueued(null, raced.get());
        }
        Snapshot cur = lifecycle.state(incidentId);
        EventLog.Stored executed = executed(incidentId, actionId);
        List<IncidentStatus> allowed = List.of(IncidentStatus.EXECUTING, IncidentStatus.VERIFYING, IncidentStatus.ESCALATED);
        if (executed == null || !allowed.contains(cur.status())) {
            Incident i = Incident.of(cur.status(), cur.verified());
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("kind", executed == null ? "action_not_executed" : "undo_not_allowed");
            d.put("incident_id", incidentId);
            d.put("action_id", actionId);
            d.put("current_status", cur.status().name());
            d.put("undo_allowed_in", allowed.stream().map(Enum::name).toList());
            d.put("allowed_now", i.allowed().stream().map(Enum::name).sorted().toList());
            d.put("prior_state_retained", true);
            throw new ApiException(ErrorCode.INVALID_TRANSITION, executed == null
                    ? "Action " + actionId + " has not been executed, so there is nothing to undo. The incident stays " + cur.status()
                    : "An undo is possible while the incident is " + allowed + "; it is " + cur.status() + ". It stays " + cur.status(), d);
        }
        for (OutboxRepository.Row r : outbox.forIncident(incidentId)) {
            if (OutboxRepository.UNDO.equals(r.kind()) && actionId.equals(r.actionId()) && !OutboxRepository.FAILED.equals(r.status())) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("kind", "action_already_undone");
                d.put("incident_id", incidentId);
                d.put("action_id", actionId);
                d.put("idempotency_key_used", r.idempotencyKey());
                d.put("current_status", cur.status().name());
                d.put("prior_state_retained", true);
                throw new ApiException(ErrorCode.INVALID_TRANSITION, "Action " + actionId + " already has an undo (key '"
                        + r.idempotencyKey() + "', " + r.status() + "). The incident stays " + cur.status(), d);
            }
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("kind", OutboxRepository.UNDO);
        p.put("plan_id", executed.payload().path("plan_id").asText(null));
        p.put("action_id", actionId);
        p.put("action", executed.payload().path("action").asText(null));
        p.put("target", executed.payload().path("target").asText(null));
        p.put("reason", reason);
        p.put("executed_event_id", executed.id());
        p.put("note", "undo of action " + actionId + " queued by " + who.actor() + ": " + reason);
        Applied applied = lifecycle.apply(incidentId, who, at, List.of(Step.event(EventTypes.ACTION_UNDO_REQUESTED, p).withKey(key)));
        EventLog.Stored requested = applied.events().get(0);
        idempotency.insert(incidentId, key, OutboxRepository.UNDO, hash, requested.id());
        outbox.insert(OutboxRepository.UNDO, incidentId, actionId, key, requested.id(), Map.of("reason", reason));
        return new Enqueued(applied, null);
    }

    // -------------------------------------------------------------------------------------------------- replay

    /**
     * The key was used before. The same request is answered 200 with the original outcome as it stands now (queued,
     * final or failed) and recorded as {@code action_replayed}; the effect exists once. Another request is 422.
     */
    private Map<String, Object> replay(String incidentId, IdempotencyStore.Record original, String hash, Actor stated, Instant at) {
        EventLog.Stored originalEvent = events.byId(original.requestEventId()).orElseThrow();
        if (!original.requestHash().equals(hash)) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("field", "idempotency_key");
            d.put("kind", "idempotency_key_conflict");
            d.put("used_for", Map.of("kind", original.kind(), "plan_id", originalEvent.payload().path("plan_id").asText(""),
                    "action_id", originalEvent.payload().path("action_id").asText("")));
            throw new ApiException(ErrorCode.INVALID_INPUT, HttpStatus.UNPROCESSABLE_ENTITY, "idempotency_key '" + original.key()
                    + "' was already used for a different request; send a new key for a new action", d);
        }
        ActionOutcomes.Described d = outcomes.describe(incidentId, original.kind(), original.key());
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("incident_id", incidentId);
        p.put("plan_id", originalEvent.payload().path("plan_id").asText(null));
        p.put("action_id", originalEvent.payload().path("action_id").asText(null));
        p.put("original_event_id", original.requestEventId());
        p.put("note", "duplicate submission of key '" + original.key() + "' suppressed; the side effect was not applied again");
        Actor replayer = new Actor(stated.actor(), roles.table().find(stated.role()).map(r -> r.id()).orElse(stated.role()));
        // under the incident's row lock, so many replays at once take their sequence numbers in turn
        EventLog.Stored replay = tx.execute(s -> {
            incidents.lockRow(incidentId);
            return events.append(IncidentProjector.stream(incidentId), "incident", EventTypes.ACTION_REPLAYED, p, replayer, at,
                    original.key());
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("incident_id", incidentId);
        out.put("plan_id", originalEvent.payload().path("plan_id").asText(null));
        out.put("action_id", originalEvent.payload().path("action_id").asText(null));
        out.put("replayed", true);
        out.put("action_status", OutboxRepository.UNDO.equals(original.kind()) && !ActionOutcomes.UNDONE.equals(d.status())
                && !ActionOutcomes.FAILED.equals(d.status()) ? "UNDO_" + d.status() : d.status());
        out.put("outcome", d.outcome());
        out.put("original_event", CommandSupport.eventRef(originalEvent));
        if (d.finalEvent() != null) {
            out.put("final_event", CommandSupport.eventRef(d.finalEvent()));
        }
        out.put("replay_event", CommandSupport.eventRef(replay));
        out.put("status", lifecycle.state(incidentId).status().name());
        return out;
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** Fail closed: no store that can take the audit record, no execution. Reads stay available, labelled. */
    private void failClosed() {
        try {
            health.requireWritable();
        } catch (StoreHealth.Unavailable e) {
            throw unavailable(e.status());
        }
    }

    static ApiException unavailable(StoreHealth.Status s) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("kind", "event_store");
        d.put("mode", StoreHealth.MODE_READ_ONLY);
        d.put("cause", s.cause());
        d.put("execution", "refused");
        d.put("reads", s.reachable() ? "available, labelled X-Ops-Mode: read-only-analysis" : "unavailable");
        d.put("prior_state_retained", true);
        return new ApiException(ErrorCode.SOURCE_UNAVAILABLE, "Execution is refused: " + s.cause() + ". The platform is in "
                + "read-only analysis mode; nothing was queued or applied.", d);
    }

    private static ApiException storeDown(Exception e) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("kind", "event_store");
        d.put("mode", StoreHealth.MODE_READ_ONLY);
        d.put("cause", e.getClass().getSimpleName());
        d.put("execution", "refused");
        d.put("prior_state_retained", true);
        return new ApiException(ErrorCode.SOURCE_UNAVAILABLE, "The store failed; nothing was queued or applied.", d);
    }

    private void recordStateRefusal(String incidentId, Actor who, Instant at, String attempted, ApiException e) {
        if (ErrorCode.INVALID_TRANSITION.name().equals(e.code()) || ErrorCode.VERIFICATION_MISSING.name().equals(e.code())) {
            lifecycle.recordRefusal(incidentId, who, at, attempted, ErrorCode.valueOf(e.code()), e.getMessage(),
                    lifecycle.state(incidentId).status().name());
        }
    }

    private ApiException missingApproval(String incidentId, Snapshot snap, String planId, String actionId, Decision decision,
            Actor who, Instant at) {
        Verdict recent = decision == null ? null : decision.holds().stream()
                .filter(h -> "human_recency".equals(h.guard()) || "emergency".equals(h.guard())).findFirst().orElse(null);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("plan_id", planId);
        d.put("action_id", actionId);
        d.put("approver_roles", roles.table().holders(Permission.APPROVE));
        d.put("current_status", snap.status().name());
        d.put("prior_state_retained", true);
        ErrorCode code;
        String why;
        if (recent != null) {
            code = ErrorCode.RECENT_HUMAN_CHANGE;
            d.put("kind", "human_recency".equals(recent.guard()) ? "recent_human_change" : "emergency_change");
            d.put("guard", recent.guard());
            d.putAll(recent.evidence());
            d.put("state_left", snap.status().name());
            d.put("next_step", "Review the change with its author instead of acting automatically; a person can approve "
                    + "the action (POST /incidents/" + incidentId + "/approvals).");
            why = recent.reason() + " Nothing was executed; the incident stays " + snap.status() + ". Review it instead of acting.";
        } else {
            code = ErrorCode.APPROVAL_MISSING;
            if (decision != null) {
                d.put("holds", decision.holds().stream().map(Verdict::toMap).toList());
            }
            why = "Action " + actionId + " needs approval that has not been granted; approver roles: "
                    + d.get("approver_roles") + ". The incident stays " + snap.status();
        }
        lifecycle.recordRefusal(incidentId, who, at, "execute " + actionId, code, why, snap.status().name(),
                recent == null ? Map.of() : refusalFacts(planId, actionId, recent));
        return new ApiException(code, why, d);
    }

    private static Map<String, Object> refusalFacts(String planId, String actionId, Verdict v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("plan_id", planId);
        m.put("action_id", actionId);
        m.put("kind", PlanKinds.kind(v.guard()));
        m.put("guard", v.guard());
        m.put("evidence", v.evidence());
        return m;
    }

    private EventLog.Stored executed(String incidentId, String actionId) {
        EventLog.Stored found = null;
        for (EventLog.Stored e : events.stream(IncidentProjector.stream(incidentId))) {
            if (EventTypes.ACTION_EXECUTED.equals(e.type()) && actionId.equals(e.payload().path("action_id").asText())) {
                found = e;
            }
        }
        return found;
    }

    private boolean inAnyPlan(String incidentId, String actionId) {
        return events.stream(IncidentProjector.stream(incidentId)).stream().anyMatch(e ->
                EventTypes.PLAN_PROPOSED.equals(e.type()) && ExecutionGate.action(e.payload(), actionId).isPresent());
    }

    private static ApiException unknownPlan(String incidentId, String planId) {
        return new ApiException(ErrorCode.UNKNOWN_REFERENCE, "Plan '" + planId + "' was not found on " + incidentId
                + "; no other plan is substituted", Map.of("kind", "plan", "plan_id", planId, "incident_id", incidentId));
    }

    private static ApiException unknownAction(String incidentId, String planId, String actionId) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("kind", "action");
        d.put("action_id", actionId);
        d.put("plan_id", planId);
        d.put("incident_id", incidentId);
        return new ApiException(ErrorCode.UNKNOWN_REFERENCE, "Action '" + actionId + "' is not "
                + (planId == null ? "known on " + incidentId : "part of plan " + planId) + "; no other action is substituted", d);
    }
}
