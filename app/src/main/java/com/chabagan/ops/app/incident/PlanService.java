package com.chabagan.ops.app.incident;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.api.ErrorCode;
import com.chabagan.ops.app.api.Fields;
import com.chabagan.ops.app.api.RoleGuard;
import com.chabagan.ops.app.incident.IncidentLifecycle.Applied;
import com.chabagan.ops.app.incident.IncidentLifecycle.Step;
import com.chabagan.ops.app.safety.GateService;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.DatasetRepository;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.core.incident.EventTypes;
import com.chabagan.ops.core.incident.IncidentStatus;
import com.chabagan.ops.core.incident.Permission;
import com.chabagan.ops.core.incident.Snapshot;
import com.chabagan.ops.core.incident.Trigger;
import com.chabagan.ops.core.observe.Clock;
import com.chabagan.ops.core.remediation.LadderDecision;
import com.chabagan.ops.core.remediation.LadderPolicy;
import com.chabagan.ops.core.remediation.ProposedAction;
import com.chabagan.ops.core.remediation.Rung;
import com.chabagan.ops.core.safety.Decision;
import com.chabagan.ops.core.safety.Verdict;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * POST /incidents/{id}/plans. A plan comes from the recovery ladder (when the body has no actions) or is supplied;
 * either way every action is classified and goes through the safety chain. The result is one of three: allowed (the
 * incident stays PLANNING), held for approval (AWAITING_APPROVAL, with the reasons), or refused and escalated
 * (ESCALATED, with the guard, the reason and the evidence). The plan and every decision are recorded as events.
 */
@Service
public class PlanService {

    private final IncidentLifecycle lifecycle;
    private final RoleGuard roles;
    private final EventLog events;
    private final Clock clock;
    private final GateService gate;
    private final DatasetRepository datasets;
    private final VerificationService verification;

    public PlanService(IncidentLifecycle lifecycle, RoleGuard roles, EventLog events, Clock clock, GateService gate,
            DatasetRepository datasets, VerificationService verification) {
        this.verification = verification;
        this.lifecycle = lifecycle;
        this.roles = roles;
        this.events = events;
        this.clock = clock;
        this.gate = gate;
        this.datasets = datasets;
    }

    /** One action as the caller supplied it. */
    private record Supplied(String actionId, String action, String target, boolean approval, String reason) {
    }

    public Map<String, Object> propose(String incidentId, JsonNode body, Actor headers) {
        // 1. field presence and type
        Fields f = Fields.of(body);
        String planIdIn = f.optString("plan_id");
        String summaryIn = f.optString("summary");
        List<Supplied> supplied = new ArrayList<>();
        boolean fromLadder = body.get("actions") == null || body.get("actions").isNull();
        if (!fromLadder) {
            Set<String> seen = new LinkedHashSet<>();
            for (JsonNode a : f.array("actions")) {
                Fields af = Fields.of(a);
                String actionId = af.string("action_id");
                if (!seen.add(actionId)) {
                    throw Fields.invalid("action_id '" + actionId + "' appears twice in the plan", "actions.action_id",
                            "unique per plan");
                }
                boolean approval = a.hasNonNull("requires_approval") && af.bool("requires_approval");
                supplied.add(new Supplied(actionId, af.string("action"), af.string("target"), approval, af.optString("reason")));
            }
        }
        Actor stated = CommandSupport.stated(f, headers);
        // 2. identifier resolution
        Snapshot snap = lifecycle.state(incidentId);
        List<EventLog.Stored> stream = events.stream(IncidentProjector.stream(incidentId));
        List<EventLog.Stored> plans = stream.stream().filter(e -> EventTypes.PLAN_PROPOSED.equals(e.type())).toList();
        String planId = planIdIn != null ? planIdIn : String.format("PLAN-%03d", plans.size() + 1);
        if (plans.stream().anyMatch(e -> planId.equals(e.payload().path("plan_id").asText()))) {
            throw new ApiException(ErrorCode.INVALID_INPUT, HttpStatus.UNPROCESSABLE_ENTITY,
                    "plan_id '" + planId + "' already exists on " + incidentId, Map.of("field", "plan_id"));
        }
        // 3. idempotency: a plan is not an action; a repeated plan is counted by the idempotency guard.
        // 4. authorisation
        Actor who = roles.require(stated, Permission.PLAN);
        Instant at = clock.now();
        // 5. state: a plan is made from ATTRIBUTED, or from PLANNING after a return path.
        if (snap.status() != IncidentStatus.ATTRIBUTED && snap.status() != IncidentStatus.PLANNING) {
            lifecycle.apply(incidentId, who, at, List.of(Step.transition(Trigger.BEGIN_PLANNING, "planning")));
        }
        DatasetInfo d = datasets.find(snap.datasetId()).orElseThrow(() -> unavailable(
                "The dataset " + snap.datasetId() + " is no longer loaded, so the safety checks cannot read the evidence. "
                        + "Replay it first; nothing was planned."));
        GateService.Basis basis = gate.basis(incidentId, d).orElseThrow(() -> unavailable(
                "No attribution is recorded for " + incidentId + " yet; there is nothing to plan against."));
        LadderPolicy policy = gate.policy();

        // The actions: from the ladder, or the caller's, each classified.
        List<ProposedAction> actions = new ArrayList<>();
        Map<String, Object> ladderOut = new LinkedHashMap<>();
        String summary;
        if (fromLadder) {
            LadderDecision choice = policy.decide(basis.facts().withTried(verification.tried(incidentId, null)));
            Rung rung = choice.chosen();
            String target = basis.facts().target();
            actions.add(policy.action(rung, "ACT-001", target, choice.reason(), basis.facts(), false));
            ladderOut.put("source", "ladder");
            ladderOut.putAll(choice.toMap());
            summary = summaryIn != null ? summaryIn : capital(rung.level()) + " " + target + ": " + choice.reason();
        } else {
            for (Supplied s : supplied) {
                Rung rung = policy.config().find(s.action()).orElseThrow(() -> new ApiException(ErrorCode.INVALID_INPUT,
                        HttpStatus.UNPROCESSABLE_ENTITY, "'" + s.action() + "' is not on the recovery ladder; the ladder is "
                                + policy.config().ids() + ". A plan never starts by restarting the service that looks broken.",
                        Map.of("field", "actions.action", "value", s.action(), "ladder", policy.config().ids())));
                actions.add(policy.action(rung, s.actionId(), s.target(),
                        s.reason() != null ? s.reason() : "proposed by " + who.actor(), basis.facts(), s.approval()));
            }
            ladderOut.put("source", "supplied");
            ladderOut.put("levels", actions.stream().map(a -> a.rung().level()).toList());
            summary = summaryIn != null ? summaryIn : "plan of " + actions.size() + " action(s) proposed by " + who.actor();
        }

        // The safety gate, per action.
        List<Map<String, Object>> planned = new ArrayList<>();
        List<Map<String, Object>> gateOut = new ArrayList<>();
        List<Map<String, Object>> refusals = new ArrayList<>();
        List<Map<String, Object>> holds = new ArrayList<>();
        List<String> needing = new ArrayList<>();
        boolean terminal = false;
        for (ProposedAction a : actions) {
            int identical = identical(plans, a);
            Decision decision;
            try {
                decision = gate.evaluate(incidentId, d, basis, a, null, null, identical);
            } catch (RuntimeException e) {
                throw unavailable("The safety gate could not be evaluated (" + e.getMessage() + "); nothing was planned.");
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("action_id", a.actionId());
            m.put("action", a.action());
            m.put("target", a.target());
            m.put("ladder_level", a.rung().level());
            m.put("requires_approval", decision.held());
            m.put("approval_requested_by_proposer", a.approvalRequested());
            m.put("reason", a.reason());
            m.putAll(a.classification());
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("outcome", decision.outcome());
            g.put("held_by", decision.heldBy());
            g.put("refused_by", decision.refusal() == null ? null : decision.refusal().guard());
            g.put("verdicts", decision.verdicts().stream().map(Verdict::toMap).toList());
            m.put("gate", g);
            planned.add(m);
            Map<String, Object> go = new LinkedHashMap<>(g);
            go.put("action_id", a.actionId());
            gateOut.add(go);
            if (decision.held()) {
                needing.add(a.actionId());
                Map<String, Object> h = new LinkedHashMap<>();
                h.put("action_id", a.actionId());
                h.put("held_by", decision.holds().stream().map(Verdict::guard).toList());
                h.put("reasons", decision.holds().stream().map(Verdict::reason).toList());
                holds.add(h);
            }
            if (decision.refused()) {
                Map<String, Object> r = new LinkedHashMap<>(decision.refusal().toMap());
                r.put("action_id", a.actionId());
                r.put("kind", kind(decision.refusal().guard()));
                refusals.add(r);
            }
            terminal |= a.rung().terminal();
        }

        Map<String, Object> p = new LinkedHashMap<>();
        p.put("plan_id", planId);
        p.put("summary", summary);
        p.put("actions", planned);
        p.put("ladder", ladderOut);
        p.put("note", "plan " + planId + " proposed: " + summary);
        List<Step> steps = new ArrayList<>();
        steps.add(snap.status() == IncidentStatus.PLANNING ? Step.event(EventTypes.PLAN_PROPOSED, p)
                : Step.of(Trigger.BEGIN_PLANNING, EventTypes.PLAN_PROPOSED, p, "plan " + planId + " proposed"));
        String verdict;
        if (!refusals.isEmpty()) {
            verdict = "refused_and_escalated";
            Map<String, Object> first = refusals.get(0);
            for (Map<String, Object> r : refusals) {
                Map<String, Object> rp = new LinkedHashMap<>();
                rp.put("plan_id", planId);
                rp.put("action_id", r.get("action_id"));
                rp.put("attempted", "propose plan " + planId);
                rp.put("kind", r.get("kind"));
                rp.put("guard", r.get("guard"));
                rp.put("reason", r.get("reason"));
                rp.put("evidence", r.get("evidence"));
                rp.put("current_status", IncidentStatus.PLANNING.name());
                rp.put("note", "refused by guard " + r.get("guard") + ": " + r.get("reason"));
                steps.add(Step.event(EventTypes.ACTION_REFUSED, rp));
            }
            Map<String, Object> ep = new LinkedHashMap<>();
            ep.put("plan_id", planId);
            ep.put("reason", first.get("reason"));
            ep.put("guard", first.get("guard"));
            ep.put("note", "escalated to a person: guard " + first.get("guard") + " refused " + first.get("action_id")
                    + ". " + first.get("reason"));
            steps.add(Step.of(Trigger.ESCALATE, EventTypes.INCIDENT_ESCALATED, ep, String.valueOf(first.get("reason"))));
        } else if (terminal) {
            verdict = "escalated";
            Map<String, Object> ep = new LinkedHashMap<>();
            ep.put("plan_id", planId);
            ep.put("reason", ladderOut.get("reason"));
            ep.put("note", "escalated to a person: " + ladderOut.get("reason"));
            steps.add(Step.of(Trigger.ESCALATE, EventTypes.INCIDENT_ESCALATED, ep, String.valueOf(ladderOut.get("reason"))));
        } else if (!needing.isEmpty()) {
            verdict = "held_for_approval";
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("plan_id", planId);
            r.put("action_ids", needing);
            r.put("approver_roles", roles.table().holders(Permission.APPROVE));
            r.put("holds", holds);
            r.put("note", "approval requested for " + needing + " of plan " + planId + ": " + holds.get(0).get("reasons"));
            steps.add(Step.of(Trigger.REQUEST_APPROVAL, EventTypes.APPROVAL_REQUESTED, r, "held by " + holds.get(0).get("held_by")));
        } else {
            verdict = "allowed";
        }
        Applied applied = lifecycle.apply(incidentId, who, at, steps);

        Map<String, Object> out = CommandSupport.result(applied);
        out.put("plan_id", planId);
        out.put("verdict", verdict);
        out.put("approval_required_for", needing);
        out.put("approver_roles", needing.isEmpty() ? List.of() : roles.table().holders(Permission.APPROVE));
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("plan_id", planId);
        plan.put("summary", summary);
        plan.put("actions", planned);
        out.put("plan", plan);
        out.put("ladder", ladderOut);
        out.put("gate", gateOut);
        out.put("holds", holds);
        out.put("refusals", refusals);
        return out;
    }

    /** How many earlier plans of this incident hold the same action on the same target. */
    private static int identical(List<EventLog.Stored> plans, ProposedAction a) {
        int n = 0;
        for (EventLog.Stored e : plans) {
            for (JsonNode x : e.payload().path("actions")) {
                if (a.action().equals(x.path("action").asText()) && a.target().equals(x.path("target").asText())) {
                    n++;
                }
            }
        }
        return n;
    }

    /** The detail kind of a refusal: the self-heal conflict has its own name, the rest use the guard's. */
    public static String kind(String guard) {
        return "self_heal_owner".equals(guard) ? "self_heal_conflict" : guard;
    }

    private static String capital(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static ApiException unavailable(String message) {
        return new ApiException(ErrorCode.SOURCE_UNAVAILABLE, message, Map.of("kind", "safety_gate", "prior_state_retained", true));
    }

    /** Used by tests and the query side: the stored plan of an incident, if any. */
    Optional<JsonNode> storedPlan(String incidentId, String planId) {
        return events.stream(IncidentProjector.stream(incidentId)).stream()
                .filter(e -> EventTypes.PLAN_PROPOSED.equals(e.type()) && planId.equals(e.payload().path("plan_id").asText()))
                .map(EventLog.Stored::payload).findFirst();
    }
}
