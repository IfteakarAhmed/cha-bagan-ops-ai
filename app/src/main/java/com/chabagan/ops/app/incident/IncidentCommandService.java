package com.chabagan.ops.app.incident;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.api.ErrorCode;
import com.chabagan.ops.app.api.Fields;
import com.chabagan.ops.app.api.RoleGuard;
import com.chabagan.ops.app.incident.IncidentLifecycle.Applied;
import com.chabagan.ops.app.incident.IncidentLifecycle.Step;
import com.chabagan.ops.app.safety.GateService;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.DatasetRepository;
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
import com.chabagan.ops.core.remediation.LadderPolicy;
import com.chabagan.ops.core.remediation.ProposedAction;
import com.chabagan.ops.core.remediation.Rung;
import com.chabagan.ops.core.safety.Decision;
import com.chabagan.ops.core.safety.Verdict;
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
 * with R4/R5, so an executed action here is a recorded decision, not a change to a cluster. Plans come from
 * {@link PlanService}; execution goes through the safety gate again, with fresh evidence, before anything is recorded
 * as done. Implements the driving port {@link IncidentCommand}.
 */
@Service
public class IncidentCommandService implements IncidentCommand {

    private final IncidentLifecycle lifecycle;
    private final RoleGuard roles;
    private final EventLog events;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final PlanService plans;
    private final GateService gate;
    private final DatasetRepository datasets;

    public IncidentCommandService(IncidentLifecycle lifecycle, RoleGuard roles, EventLog events, Clock clock,
            ObjectMapper mapper, PlanService plans, GateService gate, DatasetRepository datasets) {
        this.plans = plans;
        this.gate = gate;
        this.datasets = datasets;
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
        String approver = approver(incidentId, planId, actionId);          // ... and approval, through the safety gate
        Decision decision = gateAtExecution(incidentId, snap, planned, actionId, key, approver);
        if (decision != null && decision.refused()) {
            Verdict r = decision.refusal();
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("kind", PlanService.kind(r.guard()));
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
            throw new ApiException(code, why, d);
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
        p.put("approved_by", approver);
        p.put("gate", decision == null ? null : decision.verdicts().stream().map(Verdict::toMap).toList());
        p.put("note", "action " + actionId + " (" + action + " on " + target + ") recorded as executed by " + who.actor()
                + (approver == null ? "" : ", approved by " + approver));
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
        return CommandSupport.stated(f, headers);
    }

    /** Who approved this action (or its whole plan), or null. */
    private String approver(String incidentId, String planId, String actionId) {
        return events.stream(IncidentProjector.stream(incidentId)).stream().filter(e ->
                EventTypes.APPROVAL_DECIDED.equals(e.type()) && planId.equals(e.payload().path("plan_id").asText())
                        && "approve".equals(e.payload().path("decision").asText())
                        && (e.payload().path("action_id").isNull() || actionId.equals(e.payload().path("action_id").asText())))
                .map(EventLog.Stored::actor).findFirst().orElse(null);
    }

    /**
     * The safety chain at the moment of execution, with fresh evidence. Null when the plan cannot be rebuilt (no
     * dataset or attribution, an action no longer on the ladder): the plan's own approval flag then decides.
     */
    private Decision gateAtExecution(String incidentId, Snapshot snap, JsonNode planned, String actionId, String key,
            String approver) {
        Optional<DatasetInfo> d = datasets.find(snap.datasetId());
        if (d.isEmpty()) {
            return null;
        }
        try {
            Optional<GateService.Basis> basis = gate.basis(incidentId, d.get());
            LadderPolicy policy = gate.policy();
            Optional<Rung> rung = policy.config().find(planned.path("action").asText());
            if (basis.isEmpty() || rung.isEmpty()) {
                return null;
            }
            boolean requested = planned.has("approval_requested_by_proposer")
                    ? planned.path("approval_requested_by_proposer").asBoolean() : planned.path("requires_approval").asBoolean();
            ProposedAction a = policy.action(rung.get(), actionId, planned.path("target").asText(),
                    planned.path("reason").asText(""), basis.get().facts(), requested);
            return gate.evaluate(incidentId, d.get(), basis.get(), a, key, approver, 0);
        } catch (RuntimeException e) {
            throw new ApiException(ErrorCode.SOURCE_UNAVAILABLE, "The safety gate could not be evaluated (" + e.getMessage()
                    + "); nothing was executed.", Map.of("kind", "safety_gate", "prior_state_retained", true));
        }
    }

    private static Map<String, Object> refusalFacts(String planId, String actionId, Verdict v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("plan_id", planId);
        m.put("action_id", actionId);
        m.put("kind", PlanService.kind(v.guard()));
        m.put("guard", v.guard());
        m.put("evidence", v.evidence());
        return m;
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
