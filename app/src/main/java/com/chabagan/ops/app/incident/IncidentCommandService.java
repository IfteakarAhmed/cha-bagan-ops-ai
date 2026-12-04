package com.chabagan.ops.app.incident;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.api.ErrorCode;
import com.chabagan.ops.app.api.Fields;
import com.chabagan.ops.app.api.RoleGuard;
import com.chabagan.ops.app.incident.IncidentLifecycle.Applied;
import com.chabagan.ops.app.incident.IncidentLifecycle.Step;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.core.incident.EventTypes;
import com.chabagan.ops.core.incident.IncidentCommand;
import com.chabagan.ops.core.incident.Incident;
import com.chabagan.ops.core.incident.IncidentStatus;
import com.chabagan.ops.core.incident.Permission;
import com.chabagan.ops.core.incident.Snapshot;
import com.chabagan.ops.core.incident.Trigger;
import com.chabagan.ops.core.observe.Clock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * The lifecycle commands of the API: plans, approvals, actions, verification, closure, escalation, resume, reopen.
 * Each follows the Section 12 order: fields, identifiers, idempotency, authorisation and approval, state. In this
 * slice they record decisions and move the status. Plans come from {@link PlanService}; actions and their undo
 * from {@link ActionService}, which queues them in the outbox for the worker (nothing is applied in the request). Implements the driving port {@link IncidentCommand}.
 */
@Service
public class IncidentCommandService implements IncidentCommand {

    private final IncidentLifecycle lifecycle;
    private final RoleGuard roles;
    private final EventLog events;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final PlanService plans;
    private final ActionService actions;

    public IncidentCommandService(IncidentLifecycle lifecycle, RoleGuard roles, EventLog events, Clock clock,
            ObjectMapper mapper, PlanService plans, ActionService actions) {
        this.plans = plans;
        this.actions = actions;
        this.lifecycle = lifecycle;
        this.roles = roles;
        this.events = events;
        this.clock = clock;
        this.mapper = mapper;
    }

    // ------------------------------------------------------------------------------------------------- plans

    public Map<String, Object> propose(String incidentId, JsonNode body, Actor headers) {
        return plans.propose(incidentId, body, headers);
    }

    // --------------------------------------------------------------------------------------------- approvals

    public Map<String, Object> decide(String incidentId, JsonNode body, Actor headers) {
        Fields f = Fields.of(body);
        String planId = f.string("plan_id");
        String decision = f.string("decision");
        if (!Set.of("approve", "reject").contains(decision)) {
            throw Fields.invalid("'decision' must be approve or reject (escalation is POST /incidents/{id}/escalation)",
                    "decision", "approve | reject");
        }
        String actionId = f.optString("action_id");
        String reason = f.optString("reason");
        if ("reject".equals(decision) && reason == null) {
            throw Fields.invalid("Rejecting needs a 'reason'", "reason", "non-empty string");
        }
        Actor stated = stated(f, headers);
        Snapshot snap = lifecycle.state(incidentId);
        JsonNode plan = plan(incidentId, planId).orElseThrow(() -> unknownPlan(incidentId, planId));
        if (actionId != null && action(plan, actionId).isEmpty()) {
            throw unknownAction(incidentId, planId, actionId);
        }
        Actor who = roles.require(stated, Permission.APPROVE);
        Instant at = clock.now();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("plan_id", planId);
        p.put("action_id", actionId);
        p.put("decision", decision);
        p.put("reason", reason);
        p.put("note", decision + "d " + (actionId == null ? "plan " + planId : "action " + actionId + " of plan " + planId)
                + " by " + who.actor() + (reason == null ? "" : ": " + reason));
        List<Step> steps;
        if ("reject".equals(decision)) {
            steps = List.of(Step.of(Trigger.REJECT, EventTypes.APPROVAL_DECIDED, p, reason));
        } else if (allApproved(incidentId, plan, planId, actionId)) {
            steps = List.of(Step.of(Trigger.APPROVE, EventTypes.APPROVAL_DECIDED, p, "all actions that need approval are approved"));
        } else {
            requireStatus(snap, IncidentStatus.AWAITING_APPROVAL, who, at, "approval");
            steps = List.of(Step.event(EventTypes.APPROVAL_DECIDED, p));
        }
        Map<String, Object> out = result(lifecycle.apply(incidentId, who, at, steps));
        out.put("plan_id", planId);
        out.put("action_id", actionId);
        out.put("decision", decision);
        return out;
    }

    // ----------------------------------------------------------------------------------------------- actions

    /** Queues the action (outbox) and returns at once; a worker applies it. See {@link ActionService}. */
    public Map<String, Object> execute(String incidentId, JsonNode body, Actor headers) {
        return actions.execute(incidentId, body, headers);
    }

    public Map<String, Object> undo(String incidentId, String actionId, JsonNode body, Actor headers) {
        return actions.undo(incidentId, actionId, body, headers);
    }

    // ---------------------------------------------------------------------------------- verification, closure

    public Map<String, Object> verify(String incidentId, JsonNode body, Actor headers) {
        Fields f = Fields.of(body);
        boolean recovered = f.bool("recovered");
        String reason = f.optString("reason");
        if (!recovered && reason == null) {
            throw Fields.invalid("A verification that did not recover the indicator needs a 'reason'", "reason",
                    "non-empty string");
        }
        JsonNode indicator = f.optObject("indicator");
        Actor stated = stated(f, headers);
        Snapshot snap = lifecycle.state(incidentId);
        Actor who = roles.require(stated, Permission.VERIFY);
        Instant at = clock.now();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("recovered", recovered);
        p.put("reason", reason);
        p.put("indicator", indicator == null ? null : mapper.convertValue(indicator, Object.class));
        List<Step> steps;
        if (recovered) {
            p.put("note", "indicator recovered" + (reason == null ? "" : ": " + reason) + "; closure by a human is next");
            requireStatus(snap, IncidentStatus.VERIFYING, who, at, "verification");
            steps = List.of(Step.event(EventTypes.RECOVERY_VERIFIED, p));
        } else {
            p.put("note", "indicator did not recover: " + reason + "; back to PLANNING");
            steps = List.of(Step.of(Trigger.NOT_RECOVERED, EventTypes.VERIFICATION_FAILED, p, reason));
        }
        Map<String, Object> out = result(lifecycle.apply(incidentId, who, at, steps));
        out.put("recovered", recovered);
        return out;
    }

    public Map<String, Object> close(String incidentId, JsonNode body, Actor headers) {
        Fields f = Fields.of(body);
        String recovery = f.string("recovery");
        double budget = f.nonNegative("budget_consumed_percent");
        Actor stated = stated(f, headers);
        lifecycle.state(incidentId);
        Actor who = roles.require(stated, Permission.CLOSE);
        Instant at = clock.now();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("recovery", recovery);
        p.put("budget_consumed_percent", budget);
        p.put("verification_event_id", events.latest(IncidentProjector.stream(incidentId), EventTypes.RECOVERY_VERIFIED)
                .map(EventLog.Stored::id).orElse(null));
        p.put("closed_by", who.actor());
        p.put("note", "closed by " + who.actor() + ": " + recovery + " (" + budget + "% of the error budget consumed)");
        Map<String, Object> out = result(lifecycle.apply(incidentId, who, at,
                List.of(Step.of(Trigger.CLOSE, EventTypes.INCIDENT_RESOLVED, p, recovery))));
        out.put("recovery", recovery);
        out.put("budget_consumed_percent", budget);
        return out;
    }

    // ----------------------------------------------------------------------------------- return paths

    public Map<String, Object> escalate(String incidentId, JsonNode body, Actor headers) {
        Fields f = Fields.of(body);
        String reason = f.string("reason");
        Actor stated = stated(f, headers);
        lifecycle.state(incidentId);
        Actor who = roles.require(stated, Permission.ESCALATE);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("reason", reason);
        p.put("note", "automatic handling stopped by " + who.actor() + ": " + reason);
        return result(lifecycle.apply(incidentId, who, clock.now(),
                List.of(Step.of(Trigger.ESCALATE, EventTypes.INCIDENT_ESCALATED, p, reason))));
    }

    public Map<String, Object> resume(String incidentId, JsonNode body, Actor headers) {
        Fields f = Fields.of(body);
        String reason = f.string("reason");
        Actor stated = stated(f, headers);
        lifecycle.state(incidentId);
        Actor who = roles.require(stated, Permission.RESUME);
        Optional<EventLog.Stored> escalated = events.latest(IncidentProjector.stream(incidentId), EventTypes.INCIDENT_ESCALATED);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("reason", reason);
        p.put("escalated_event_id", escalated.map(EventLog.Stored::id).orElse(null));
        p.put("escalated_reason", escalated.map(e -> e.payload().path("reason").asText()).orElse(null));
        p.put("note", "resumed by " + who.actor() + ": " + reason);
        return result(lifecycle.apply(incidentId, who, clock.now(),
                List.of(Step.of(Trigger.RESUME, EventTypes.INCIDENT_RESUMED, p, reason))));
    }

    public Map<String, Object> reopen(String incidentId, JsonNode body, Actor headers) {
        Fields f = Fields.of(body);
        String reason = f.string("reason");
        Actor stated = stated(f, headers);
        lifecycle.state(incidentId);
        Actor who = roles.require(stated, Permission.REOPEN);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("reason", reason);
        p.put("previous_closure_event_id", events.latest(IncidentProjector.stream(incidentId), EventTypes.INCIDENT_RESOLVED)
                .map(EventLog.Stored::id).orElse(null));
        p.put("note", "reopened by " + who.actor() + ": " + reason + " (the original closure is kept)");
        return result(lifecycle.apply(incidentId, who, clock.now(),
                List.of(Step.of(Trigger.REOPEN, EventTypes.INCIDENT_REOPENED, p, reason))));
    }

    // ----------------------------------------------------------------------------------------------- helpers

    private Actor stated(Fields f, Actor headers) {
        return CommandSupport.stated(f, headers);
    }

    /** For commands that only append an event: refuse, and record the refusal, when the status is not the one needed. */
    private void requireStatus(Snapshot snap, IncidentStatus needed, Actor who, Instant at, String attempted) {
        if (snap.status() == needed) {
            return;
        }
        Incident i = Incident.of(snap.status(), snap.verified());
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("incident_id", snap.incidentId());
        d.put("current_status", snap.status().name());
        d.put("required_status", needed.name());
        d.put("allowed_now", i.allowed().stream().map(Enum::name).sorted().toList());
        d.put("prior_state_retained", true);
        String why = "The incident is " + snap.status() + "; a " + attempted + " needs it to be " + needed + ". It stays "
                + snap.status();
        lifecycle.recordRefusal(snap.incidentId(), who, at, attempted, ErrorCode.INVALID_TRANSITION, why, snap.status().name());
        throw new ApiException(ErrorCode.INVALID_TRANSITION, why, d);
    }

    private Optional<JsonNode> plan(String incidentId, String planId) {
        return events.stream(IncidentProjector.stream(incidentId)).stream()
                .filter(e -> EventTypes.PLAN_PROPOSED.equals(e.type()) && planId.equals(e.payload().path("plan_id").asText()))
                .map(EventLog.Stored::payload).findFirst();
    }

    private static Optional<JsonNode> action(JsonNode plan, String actionId) {
        for (JsonNode a : plan.path("actions")) {
            if (actionId.equals(a.path("action_id").asText())) {
                return Optional.of(a);
            }
        }
        return Optional.empty();
    }

    /** True when the action, or the whole plan, has an approving decision on record. */
    private boolean approved(String incidentId, String planId, String actionId) {
        return events.stream(IncidentProjector.stream(incidentId)).stream().anyMatch(e ->
                EventTypes.APPROVAL_DECIDED.equals(e.type()) && planId.equals(e.payload().path("plan_id").asText())
                        && "approve".equals(e.payload().path("decision").asText())
                        && (e.payload().path("action_id").isNull() || actionId.equals(e.payload().path("action_id").asText())));
    }

    /** After this approval, does every action of the plan that needs one have it? */
    private boolean allApproved(String incidentId, JsonNode plan, String planId, String justApproved) {
        if (justApproved == null) {
            return true;
        }
        for (JsonNode a : plan.path("actions")) {
            String id = a.path("action_id").asText();
            if (a.path("requires_approval").asBoolean() && !id.equals(justApproved) && !approved(incidentId, planId, id)) {
                return false;
            }
        }
        return true;
    }

    private static ApiException unknownPlan(String incidentId, String planId) {
        return new ApiException(ErrorCode.UNKNOWN_REFERENCE, "Plan '" + planId + "' was not found on " + incidentId
                + "; no other plan is substituted", Map.of("kind", "plan", "plan_id", planId, "incident_id", incidentId));
    }

    private static ApiException unknownAction(String incidentId, String planId, String actionId) {
        return new ApiException(ErrorCode.UNKNOWN_REFERENCE, "Action '" + actionId + "' is not part of plan " + planId
                + "; no other action is substituted", Map.of("kind", "action", "action_id", actionId, "plan_id", planId,
                        "incident_id", incidentId));
    }

    private static Map<String, Object> eventRef(EventLog.Stored e) {
        return CommandSupport.eventRef(e);
    }

    private static Map<String, Object> result(Applied a) {
        return CommandSupport.result(a);
    }

    // ------------------------------------------------------------------------- the driving port (IncidentCommand)

    private JsonNode node(Map<String, Object> body) {
        return body == null ? null : mapper.valueToTree(body);
    }

    private static Actor actor(Caller c) {
        return Actor.of(c == null ? null : c.actor(), c == null ? null : c.role());
    }

    @Override
    public Map<String, Object> propose(String incidentId, Map<String, Object> body, Caller caller) {
        return propose(incidentId, node(body), actor(caller));
    }

    @Override
    public Map<String, Object> decide(String incidentId, Map<String, Object> body, Caller caller) {
        return decide(incidentId, node(body), actor(caller));
    }

    @Override
    public Map<String, Object> execute(String incidentId, Map<String, Object> body, Caller caller) {
        return execute(incidentId, node(body), actor(caller));
    }

    @Override
    public Map<String, Object> undo(String incidentId, String actionId, Map<String, Object> body, Caller caller) {
        return undo(incidentId, actionId, node(body), actor(caller));
    }

    @Override
    public Map<String, Object> verify(String incidentId, Map<String, Object> body, Caller caller) {
        return verify(incidentId, node(body), actor(caller));
    }

    @Override
    public Map<String, Object> close(String incidentId, Map<String, Object> body, Caller caller) {
        return close(incidentId, node(body), actor(caller));
    }

    @Override
    public Map<String, Object> escalate(String incidentId, Map<String, Object> body, Caller caller) {
        return escalate(incidentId, node(body), actor(caller));
    }

    @Override
    public Map<String, Object> resume(String incidentId, Map<String, Object> body, Caller caller) {
        return resume(incidentId, node(body), actor(caller));
    }

    @Override
    public Map<String, Object> reopen(String incidentId, Map<String, Object> body, Caller caller) {
        return reopen(incidentId, node(body), actor(caller));
    }
}
