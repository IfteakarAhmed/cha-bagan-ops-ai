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
 * slice they record decisions and move the status; the ladder, the safety chain and the cluster side effect arrive
 * with R4/R5, so an executed action here is a recorded decision, not a change to a cluster.
 */
@Service
public class IncidentCommandService {

    private final IncidentLifecycle lifecycle;
    private final RoleGuard roles;
    private final EventLog events;
    private final Clock clock;
    private final ObjectMapper mapper;

    public IncidentCommandService(IncidentLifecycle lifecycle, RoleGuard roles, EventLog events, Clock clock,
            ObjectMapper mapper) {
        this.lifecycle = lifecycle;
        this.roles = roles;
        this.events = events;
        this.clock = clock;
        this.mapper = mapper;
    }

    // ------------------------------------------------------------------------------------------------- plans

    public Map<String, Object> propose(String incidentId, JsonNode body, Actor headers) {
        Fields f = Fields.of(body);
        String planId = f.string("plan_id");
        String summary = f.string("summary");
        List<Map<String, Object>> actions = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode a : f.array("actions")) {
            Fields af = Fields.of(a);
            Map<String, Object> m = new LinkedHashMap<>();
            String actionId = af.string("action_id");
            if (!seen.add(actionId)) {
                throw Fields.invalid("action_id '" + actionId + "' appears twice in the plan", "actions.action_id",
                        "unique per plan");
            }
            m.put("action_id", actionId);
            m.put("action", af.string("action"));
            m.put("target", af.string("target"));
            m.put("requires_approval", af.bool("requires_approval"));
            m.put("ladder_level", af.optString("ladder_level"));
            m.put("reason", af.optString("reason"));
            actions.add(m);
        }
        Actor stated = stated(f, headers);
        Snapshot snap = lifecycle.state(incidentId);                       // 2. identifiers
        if (plan(incidentId, planId).isPresent()) {
            throw new ApiException(ErrorCode.INVALID_INPUT, org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                    "plan_id '" + planId + "' already exists on " + incidentId, Map.of("field", "plan_id"));
        }
        Actor who = roles.require(stated, Permission.PLAN);                // 4. authorisation
        Instant at = clock.now();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("plan_id", planId);
        p.put("summary", summary);
        p.put("actions", actions);
        p.put("note", "plan " + planId + " proposed: " + summary);
        List<Step> steps = new ArrayList<>();
        // 5. state: a first plan comes from ATTRIBUTED; a new plan after a return path is made in PLANNING.
        if (snap.status() == IncidentStatus.PLANNING) {
            steps.add(Step.event(EventTypes.PLAN_PROPOSED, p));
        } else {
            steps.add(Step.of(Trigger.BEGIN_PLANNING, EventTypes.PLAN_PROPOSED, p, "plan " + planId + " proposed"));
        }
        List<String> needing = actions.stream().filter(a -> Boolean.TRUE.equals(a.get("requires_approval")))
                .map(a -> (String) a.get("action_id")).toList();
        if (!needing.isEmpty()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("plan_id", planId);
            r.put("action_ids", needing);
            r.put("approver_roles", roles.table().holders(Permission.APPROVE));
            r.put("note", "approval requested for " + needing + " of plan " + planId);
            steps.add(Step.of(Trigger.REQUEST_APPROVAL, EventTypes.APPROVAL_REQUESTED, r, "plan has actions that need approval"));
        }
        Applied applied = lifecycle.apply(incidentId, who, at, steps);
        Map<String, Object> out = result(applied);
        out.put("plan_id", planId);
        out.put("approval_required_for", needing);
        out.put("approver_roles", needing.isEmpty() ? List.of() : roles.table().holders(Permission.APPROVE));
        return out;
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

    public Map<String, Object> execute(String incidentId, JsonNode body, Actor headers) {
        Fields f = Fields.of(body);
        String planId = f.string("plan_id");
        String actionId = f.string("action_id");
        String action = f.string("action");
        String target = f.string("target");
        String key = f.string("idempotency_key");
        Actor stated = stated(f, headers);
        Snapshot snap = lifecycle.state(incidentId);
        JsonNode plan = plan(incidentId, planId).orElseThrow(() -> unknownPlan(incidentId, planId));
        JsonNode planned = action(plan, actionId).orElseThrow(() -> unknownAction(incidentId, planId, actionId));
        if (!planned.path("action").asText().equals(action) || !planned.path("target").asText().equals(target)) {
            throw new ApiException(ErrorCode.INVALID_INPUT, org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                    "'action' and 'target' differ from what plan " + planId + " says for " + actionId,
                    Map.of("planned", Map.of("action", planned.path("action").asText(), "target", planned.path("target").asText())));
        }
        String stream = IncidentProjector.stream(incidentId);
        Instant at = clock.now();
        // 3. idempotency: the same key again is answered with the original outcome, whatever the status is now.
        Optional<EventLog.Stored> prior = events.byIdempotencyKey(stream, key);
        if (prior.isPresent()) {
            EventLog.Stored original = prior.get();
            if (!planId.equals(original.payload().path("plan_id").asText())
                    || !actionId.equals(original.payload().path("action_id").asText())) {
                throw new ApiException(ErrorCode.INVALID_INPUT, org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                        "idempotency_key '" + key + "' was already used for a different action",
                        Map.of("field", "idempotency_key", "used_for", Map.of("plan_id", original.payload().path("plan_id").asText(),
                                "action_id", original.payload().path("action_id").asText())));
            }
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("incident_id", incidentId);
            p.put("plan_id", planId);
            p.put("action_id", actionId);
            p.put("original_event_id", original.id());
            p.put("note", "duplicate submission of key '" + key + "' suppressed; the side effect was not applied again");
            EventLog.Stored replay = events.append(stream, "incident", EventTypes.ACTION_REPLAYED, p,
                    new Actor(stated.actor(), canonicalRole(stated)), at, key);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("incident_id", incidentId);
            out.put("plan_id", planId);
            out.put("action_id", actionId);
            out.put("replayed", true);
            out.put("outcome", mapper.convertValue(original.payload().get("outcome"), Object.class));
            out.put("original_event", eventRef(original));
            out.put("replay_event", eventRef(replay));
            out.put("status", lifecycle.state(incidentId).status().name());
            return out;
        }
        Actor who = roles.require(stated, Permission.EXECUTE);             // 4. authorisation ...
        if (planned.path("requires_approval").asBoolean() && !approved(incidentId, planId, actionId)) {   // ... and approval
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("plan_id", planId);
            d.put("action_id", actionId);
            d.put("approver_roles", roles.table().holders(Permission.APPROVE));
            d.put("current_status", snap.status().name());
            d.put("prior_state_retained", true);
            String why = "Action " + actionId + " needs approval that has not been granted; approver roles: "
                    + d.get("approver_roles") + ". The incident stays " + snap.status();
            lifecycle.recordRefusal(incidentId, who, at, "execute " + actionId, ErrorCode.APPROVAL_MISSING, why,
                    snap.status().name());
            throw new ApiException(ErrorCode.APPROVAL_MISSING, why, d);
        }
        List<Step> steps = new ArrayList<>();                              // 5. state
        if (snap.status() != IncidentStatus.EXECUTING) {
            steps.add(Step.transition(Trigger.BEGIN_EXECUTION, "executing " + actionId));
        }
        Map<String, Object> outcome = new LinkedHashMap<>();
        outcome.put("result", "recorded");
        outcome.put("side_effect", "none in this build: the Remediation adapter (R5) applies cluster changes");
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("plan_id", planId);
        p.put("action_id", actionId);
        p.put("action", action);
        p.put("target", target);
        p.put("outcome", outcome);
        p.put("note", "action " + actionId + " (" + action + " on " + target + ") recorded as executed by " + who.actor());
        boolean last = remaining(incidentId, plan, actionId).isEmpty();
        if (last) {
            steps.add(Step.of(Trigger.COMPLETE_EXECUTION, EventTypes.ACTION_EXECUTED, p, "every action of plan " + planId + " has run").withKey(key));
        } else {
            steps.add(Step.event(EventTypes.ACTION_EXECUTED, p).withKey(key));
        }
        Applied applied = lifecycle.apply(incidentId, who, at, steps);
        Map<String, Object> out = result(applied);
        out.put("plan_id", planId);
        out.put("action_id", actionId);
        out.put("replayed", false);
        out.put("outcome", outcome);
        return out;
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
        String actor = f.optString("actor");
        if (actor == null && !Actor.SYSTEM.actor().equals(headers.actor())) {
            actor = headers.actor();
        }
        if (actor == null) {
            throw Fields.invalid("'actor' is required (in the body or the X-Actor header)", "actor", "non-empty string");
        }
        return Actor.of(actor, headers.role());   // the role is taken from X-Role only
    }

    private String canonicalRole(Actor a) {
        return roles.table().find(a.role()).map(r -> r.id()).orElse(a.role());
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

    /** The actions of the plan that have not been executed yet, not counting {@code justNow}. */
    private List<String> remaining(String incidentId, JsonNode plan, String justNow) {
        Set<String> done = events.stream(IncidentProjector.stream(incidentId)).stream()
                .filter(e -> EventTypes.ACTION_EXECUTED.equals(e.type())
                        && plan.path("plan_id").asText().equals(e.payload().path("plan_id").asText()))
                .map(e -> e.payload().path("action_id").asText()).collect(Collectors.toSet());
        done.add(justNow);
        List<String> left = new ArrayList<>();
        for (JsonNode a : plan.path("actions")) {
            if (!done.contains(a.path("action_id").asText())) {
                left.add(a.path("action_id").asText());
            }
        }
        return left;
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
        return Map.of("id", e.id(), "type", e.type(), "actor", e.actor(), "role", e.role(), "at", e.at());
    }

    private static Map<String, Object> result(Applied a) {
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
