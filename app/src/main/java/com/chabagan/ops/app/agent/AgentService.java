package com.chabagan.ops.app.agent;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.api.ErrorCode;
import com.chabagan.ops.app.api.Fields;
import com.chabagan.ops.app.api.RoleGuard;
import com.chabagan.ops.app.incident.ActionService;
import com.chabagan.ops.app.incident.IncidentLifecycle;
import com.chabagan.ops.app.incident.IncidentLifecycle.Step;
import com.chabagan.ops.app.incident.PlanService;
import com.chabagan.ops.app.incident.VerificationService;
import com.chabagan.ops.app.safety.GateService;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.DatasetRepository;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.EvidenceLookup;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.core.agent.AiReasoner;
import com.chabagan.ops.core.agent.AiReasoner.Reply;
import com.chabagan.ops.core.agent.Guardrails;
import com.chabagan.ops.core.agent.Guardrails.Decision;
import com.chabagan.ops.core.incident.EventTypes;
import com.chabagan.ops.core.incident.IncidentStatus;
import com.chabagan.ops.core.incident.Permission;
import com.chabagan.ops.core.incident.Snapshot;
import com.chabagan.ops.core.observe.Clock;
import com.chabagan.ops.core.safety.Level;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The bounded agent (R15). For one incident: read the stored attribution, treat observed text as data (input guardrail),
 * ask the reasoning adapter to explain and to propose the next step, pass every reply through the output, tool and policy
 * guardrails, then submit the plan through the SAME plan service and safety gate a person uses, and act only if the gate
 * and the autonomy level allow it. The agent never writes incident state itself: plans and actions go through the
 * existing services, and its own steps are recorded as events (actor "agent").
 */
@Service
public class AgentService {

    static final Actor AGENT = new Actor("agent", "auto_agent");
    private static final int EXCERPT = 200;

    private final IncidentLifecycle lifecycle;
    private final PlanService plans;
    private final ActionService actions;
    private final GateService gate;
    private final DatasetRepository datasets;
    private final EvidenceLookup evidence;
    private final VerificationService verification;
    private final EventLog events;
    private final RoleGuard roles;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final JdbcTemplate jdbc;
    private final AgentConfigService config;
    private final AgentRuntimeState runtime;
    private final ReasonerSelector reasoners;
    private final AdvisoryService advisory;

    public AgentService(IncidentLifecycle lifecycle, PlanService plans, ActionService actions, GateService gate,
            DatasetRepository datasets, EvidenceLookup evidence, VerificationService verification, EventLog events,
            RoleGuard roles, Clock clock, ObjectMapper mapper, JdbcTemplate jdbc, AgentConfigService config,
            AgentRuntimeState runtime, ReasonerSelector reasoners, AdvisoryService advisory) {
        this.lifecycle = lifecycle;
        this.plans = plans;
        this.actions = actions;
        this.gate = gate;
        this.datasets = datasets;
        this.evidence = evidence;
        this.verification = verification;
        this.events = events;
        this.roles = roles;
        this.clock = clock;
        this.mapper = mapper;
        this.jdbc = jdbc;
        this.config = config;
        this.runtime = runtime;
        this.reasoners = reasoners;
        this.advisory = advisory;
    }

    /** The effective autonomy of an incident: the kill switch wins, then a person's level, then the default. */
    public Level effectiveLevel(String incidentId) {
        var c = config.current();
        if (c.fileKillSwitch() || runtime.killSwitch()) {
            return Level.L0;
        }
        return runtime.levelFor(incidentId).orElse(c.defaultLevel());
    }

    /** Stops the run when a budget is spent. */
    private static final class Stop extends RuntimeException {
        final Decision decision;

        Stop(Decision d) {
            super(d.reason(), null, false, false);
            this.decision = d;
        }
    }

    /** What one run knows as it goes. */
    private final class Run {
        final String incidentId;
        final Actor human;
        final List<Map<String, Object>> steps = new ArrayList<>();
        final List<Map<String, Object>> flags = new ArrayList<>();
        final List<String> said = new ArrayList<>();
        int stepNo;
        int toolCalls;
        long tokens;
        boolean fallbackRecorded;
        Selection sel;

        Run(String incidentId, Actor human) {
            this.incidentId = incidentId;
            this.human = human;
        }
    }

    private record Selection(ReasonerSelector.Selection s) {
    }

    public Map<String, Object> run(String incidentId, JsonNode body, Actor headers) {
        // 1. fields, 2. identifier, 4. authorisation, 5. state (the validation order)
        Fields f = Fields.of(body == null ? mapper.createObjectNode() : body);
        String actor = f.optString("actor");
        if (actor == null && !Actor.SYSTEM.actor().equals(headers.actor())) {
            actor = headers.actor();
        }
        if (actor == null) {
            throw Fields.invalid("'actor' is required (in the body or the X-Actor header)", "actor", "non-empty string");
        }
        Snapshot snap = lifecycle.state(incidentId);
        Actor human = roles.require(Actor.of(actor, headers.role()), Permission.AGENT_RUN);
        if (snap.status() != IncidentStatus.ATTRIBUTED && snap.status() != IncidentStatus.PLANNING) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("incident_id", incidentId);
            d.put("current_status", snap.status().name());
            d.put("attempted", "AGENT_RUN");
            d.put("allowed_now", List.of("ATTRIBUTED", "PLANNING"));
            d.put("kind", snap.status() == IncidentStatus.ATTRIBUTING || snap.status() == IncidentStatus.DETECTED
                    || snap.status() == IncidentStatus.NEEDS_REVIEW ? "agent_needs_attribution" : "agent_not_applicable");
            d.put("prior_state_retained", true);
            throw new ApiException(ErrorCode.INVALID_TRANSITION, HttpStatus.CONFLICT, "The agent runs on an ATTRIBUTED or PLANNING "
                    + "incident; " + incidentId + " is " + snap.status() + ". It stays " + snap.status(), d);
        }
        var cfg = config.current();
        Run r = new Run(incidentId, human);
        var sel = reasoners.select(incidentId);
        r.sel = new Selection(sel);
        AiReasoner ai = sel.reasoner();
        Level level = effectiveLevel(incidentId);
        boolean kill = cfg.fileKillSwitch() || runtime.killSwitch();
        for (Map<String, Object> s : storedSteps(incidentId)) {
            r.stepNo++;
            r.tokens += ((Number) s.getOrDefault("tokens", 0)).longValue();
            r.toolCalls += Boolean.TRUE.equals(s.get("tool_call")) ? 1 : 0;
        }

        String outcome;
        String planId = null;
        Map<String, Object> planOut = null;
        try {
            // observe: read the stored attribution
            JsonNode attributed = events.latest(IncidentProjector.stream(incidentId), EventTypes.CAUSE_ATTRIBUTED)
                    .map(EventLog.Stored::payload).orElse(null);
            if (attributed == null) {
                throw new ApiException(ErrorCode.INVALID_TRANSITION, HttpStatus.CONFLICT, "No attribution is stored for "
                        + incidentId + "; the agent has nothing to read.", Map.of("kind", "agent_needs_attribution",
                        "current_status", snap.status().name(), "prior_state_retained", true));
            }
            var dataset = datasets.find(snap.datasetId()).orElseThrow(() -> new ApiException(ErrorCode.SOURCE_UNAVAILABLE,
                    HttpStatus.SERVICE_UNAVAILABLE, "The dataset " + snap.datasetId() + " is no longer loaded; the agent has no "
                            + "evidence to read. Replay it first.", Map.of("kind", "dataset_not_loaded")));
            var basis = gate.basis(incidentId, dataset).orElseThrow(() -> new ApiException(ErrorCode.INVALID_TRANSITION,
                    HttpStatus.CONFLICT, "No attribution is readable for " + incidentId, Map.of("kind", "agent_needs_attribution")));
            Set<String> known = new LinkedHashSet<>();
            collectIds(attributed, known);
            List<String> cite = known.stream().limit(6).toList();
            String causeText = attributed.path("summary").asText(attributed.path("note").asText(""));
            beginBudget(r, cfg);
            record(r, "observe", "read_attribution", Map.of("incident", incidentId), true, null, List.of(),
                    "Read the stored attribution: " + basis.facts().causeKind() + " on " + basis.facts().target()
                            + "; " + known.size() + " evidence id(s).", 0, 0, ai.adapter(), false);

            // input guardrail: observed text is data
            budget(r, cfg);
            List<String> removed = scanUntrusted(r, snap.datasetId(), causeText, cfg);
            record(r, "input_guard", null, Map.of("scanned", "log lines and attribution text"), true, null,
                    List.of(Decision.pass(Guardrails.INPUT, removed.isEmpty() ? "No instruction-like text found."
                            : removed.size() + " item(s) flagged as suspected prompt injection and kept out of the model input.")),
                    removed.isEmpty() ? "No suspected injection in the observed text."
                            : "Flagged " + removed.size() + " piece(s) of observed text as suspected prompt injection; they were not followed "
                                    + "and not sent to the model.", 0, 0, ai.adapter(), false);

            // explain
            budget(r, cfg);
            long t0 = System.nanoTime();
            Reply ex = ai.explainAttribution(new AiReasoner.AttributionInput(incidentId, basis.facts().causeKind(),
                    basis.facts().target(), basis.facts().field(), causeText, cite, removed));
            noteFallback(r, ex);
            Checked cx = check(r, ex, cfg, "explain", known, snap.datasetId(), null, basis.facts().target(), false);
            record(r, "explain", "explain_attribution", Map.of("evidence", cite), cx.ok, cx.rejection, cx.decisions,
                    cx.ok ? "Explanation accepted: " + excerpt(String.valueOf(cx.parsed.get("summary")), 160)
                            : "Explanation rejected by the " + cx.rejection + " guardrail; not used.", ms(t0), ex.tokens(), ex.adapter(), false);
            if (!cx.ok) {
                rejected(r, cx, ex);
            }
            r.tokens += ex.tokens();

            // advisory language-model readings (only when the llm adapter is configured, never at L0): stored beside the rules' result
            if (level != Level.L0 && "llm".equals(sel.configured())) {
                var ladder0 = gate.policy().decide(basis.facts().withTried(verification.tried(incidentId, null)));
                String review = advise(r, cfg, snap, ai, sel, known, cite, causeText, basis.facts().causeKind(), basis.facts().target(),
                        basis.facts().field(), ladder0.chosen().id(), ladder0.reason());
                if (review != null) {
                    r.said.add(review);
                    return finish(r, "needs_review_model_disagreement", null, null, level, kill);
                }
            }

            // propose: the ladder decides the action; the adapter may restate it
            if (level == Level.L0) {
                outcome = kill ? "observe_only_kill_switch" : "observe_only";
                r.said.add(kill ? "The kill switch is on, so every incident is at L0 (observe only). I read and explained; I proposed no plan and changed nothing."
                        : incidentId + " is at L0 (observe only). I read and explained; I proposed no plan and changed nothing.");
            } else {
                budget(r, cfg);
                var ladder = gate.policy().decide(basis.facts().withTried(verification.tried(incidentId, null)));
                t0 = System.nanoTime();
                Reply pr = ai.proposePlanRationale(new AiReasoner.PlanInput(incidentId, basis.facts().target(),
                        ladder.chosen().id(), ladder.chosen().level(), ladder.reason(), cite));
                noteFallback(r, pr);
                Set<String> allowed = new LinkedHashSet<>(gate.policy().config().ids());
                allowed.addAll(cfg.extraAllowedActions());
                Checked cp = check(r, pr, cfg, "plan", known, snap.datasetId(), allowed, basis.facts().target(), true);
                String rationale = ladder.reason();
                String note;
                if (cp.ok) {
                    Object a = cp.parsed.get("action");
                    if (a != null && !ladder.chosen().id().equals(String.valueOf(a))) {
                        note = "The adapter proposed '" + a + "' but the ladder chose '" + ladder.chosen().id() + "'; the ladder governs.";
                    } else {
                        note = "Proposal accepted and agrees with the ladder.";
                        if (cp.parsed.get("rationale") != null) {
                            rationale = String.valueOf(cp.parsed.get("rationale"));
                        }
                    }
                } else {
                    note = "Proposal rejected by the " + cp.rejection + " guardrail; not used. The ladder's own choice is used instead.";
                    rejected(r, cp, pr);
                }
                record(r, "propose", "propose_plan", Map.of("ladder_action", ladder.chosen().id()), cp.ok, cp.rejection, cp.decisions,
                        note, ms(t0), pr.tokens(), pr.adapter(), false);
                r.tokens += pr.tokens();

                // the plan goes through the same service and safety gate a person uses
                budget(r, cfg);
                ObjectNode pb = mapper.createObjectNode();
                pb.put("summary", excerpt(rationale, 240));
                t0 = System.nanoTime();
                try {
                    planOut = plans.propose(incidentId, pb, AGENT);
                } catch (ApiException e) {
                    record(r, "plan_submit", "propose_plan", Map.of(), false, "policy", List.of(), "The plan was not accepted: "
                            + e.getMessage(), ms(t0), 0, ai.adapter(), true);
                    outcome = "plan_failed";
                    r.said.add("I tried to submit a plan but it was not accepted: " + e.getMessage());
                    return finish(r, outcome, null, null, level, kill);
                }
                planId = String.valueOf(planOut.get("plan_id"));
                String verdict = String.valueOf(planOut.get("verdict"));
                record(r, "plan_submit", "propose_plan", Map.of("plan_id", planId), true, null, List.of(), "Submitted " + planId
                        + " to the safety gate: " + verdict + ".", ms(t0), 0, ai.adapter(), true);
                Map<String, Object> first = firstAction(planOut);
                String what = first == null ? "the plan" : first.get("action") + " on " + first.get("target");
                r.said.add("I proposed " + planId + ": " + what + ". Why: " + excerpt(rationale, 200));
                switch (verdict) {
                    case "allowed" -> {
                        if (!level.atLeast(Level.L3) || first == null) {
                            outcome = "proposed";
                            r.said.add("The gate allowed it, but this incident is at " + level + (level == Level.L2
                                    ? " (act with approval): a named person must approve the exact action before it runs, so I did not execute it."
                                    : " (suggest only), so I did not execute it. A person confirms."));
                        } else {
                            budget(r, cfg);
                            outcome = request(r, planId, first, level);
                        }
                    }
                    case "held_for_approval" -> {
                        outcome = "held_for_human";
                        r.said.add("The safety gate held it for a person: " + reasons(planOut.get("holds")) + " Nothing was executed.");
                    }
                    case "refused_and_escalated" -> {
                        outcome = "refused_and_escalated";
                        r.said.add("The safety gate refused it and the incident was escalated: " + reasons(planOut.get("refusals")));
                    }
                    default -> {
                        outcome = verdict;
                        r.said.add("The ladder ended in escalation to a person; nothing was executed.");
                    }
                }
            }
        } catch (Stop s) {
            outcome = "stopped_budget";
            r.said.add("I stopped: " + s.decision.reason() + " A person must take over.");
            rejectedEvent(r, s.decision, "agent run", null);
        }
        return finish(r, outcome, planId, planOut, level, kill);
    }

    /**
     * The three advisory tasks. Records one agent_step and one ai_assessment event per task (plus agent_output_rejected for a
     * reply the guardrail refused and adapter_fallback when the model did not answer). Returns null normally; returns the
     * sentence for the operator when the model and the rules disagree: the incident is then flagged NEEDS_REVIEW (if the
     * lifecycle allows it from where it is) and the run stops before any plan. Never changes a decision.
     */
    private String advise(Run r, AgentConfigService.Config cfg, Snapshot snap, AiReasoner ai, ReasonerSelector.Selection sel,
            Set<String> known, List<String> cite, String causeText, String causeKind, String target, String field, String ladderAction,
            String ladderReason) {
        budget(r, cfg);
        long t0 = System.nanoTime();
        var results = advisory.assess(new AdvisoryService.Ctx(r.incidentId, snap.datasetId(), known, cite, causeKind, target, field,
                causeText, ladderAction, ladderReason, ai, reasoners.rules(), cfg.llm().model(), cfg));
        List<Decision> decisions = new ArrayList<>();
        List<String> parts = new ArrayList<>();
        List<String> disagreements = new ArrayList<>();
        int tokens = 0;
        for (var res : results) {
            if (res.reply() != null) {
                noteFallback(r, res.reply());
                tokens += res.reply().tokens();
            }
            if (res.rejection() != null) {
                decisions.add(res.rejection());
                rejectedEvent(r, res.rejection(), "llm output (" + res.task() + ")", res.raw());
            }
            if (res.disagrees()) {
                disagreements.add(res.task() + ": model '" + res.payload().get("model_reading") + "' vs rules '" + res.payload().get("rules_reading_value") + "'");
            }
            Map<String, Object> p = new LinkedHashMap<>(res.payload());
            p.put("triggered_by", r.human.actor());
            append(r, EventTypes.AI_ASSESSMENT, p);
            parts.add(res.task() + "=" + res.payload().get("status") + (res.payload().get("comparison") == null ? "" : "/" + res.payload().get("comparison")));
        }
        if (decisions.isEmpty()) {
            decisions.add(Decision.pass(Guardrails.OUTPUT, "Every model reply that arrived parsed, matched its schema and cited stored evidence."));
        }
        boolean modelAnswered = results.stream().noneMatch(AdvisoryService.Result::unavailable);
        record(r, "advisory", "ai_assessment", Map.of("tasks", parts), false, null, decisions,
                "Advisory model readings: " + String.join(", ", parts) + ". They never decide.", ms(t0), tokens,
                modelAnswered ? "llm" : "rules", false);
        r.tokens += tokens;
        if (disagreements.isEmpty()) {
            return null;
        }
        String why = "The language model and the rules disagree (" + String.join("; ", disagreements) + "). Rules decide; both readings are on the record and a person must review.";
        if (snap.status() == IncidentStatus.ATTRIBUTED) {
            lifecycle.apply(r.incidentId, AGENT, clock.now(), List.of(Step.transition(com.chabagan.ops.core.incident.Trigger.RETURN_TO_REVIEW, why)));
            return why + " The incident is flagged NEEDS_REVIEW and I proposed no plan.";
        }
        return why + " The incident is " + snap.status() + ", which has no legal path to NEEDS_REVIEW, so the status is unchanged; I proposed no plan.";
    }

    private String request(Run r, String planId, Map<String, Object> first, Level level) {
        ObjectNode ab = mapper.createObjectNode();
        ab.put("plan_id", planId);
        ab.put("action_id", String.valueOf(first.get("action_id")));
        ab.put("action", String.valueOf(first.get("action")));
        ab.put("target", String.valueOf(first.get("target")));
        ab.put("idempotency_key", "agent-" + r.incidentId + "-" + planId + "-" + first.get("action_id"));
        long t0 = System.nanoTime();
        try {
            Map<String, Object> res = actions.execute(r.incidentId, ab, AGENT);
            record(r, "act", "apply_simulated_action", Map.of("action_id", String.valueOf(first.get("action_id"))), true, null, List.of(),
                    "Requested the action: " + res.get("action_status") + ".", ms(t0), 0, r.sel.s().reasoner().adapter(), true);
            r.said.add("The gate allowed it at " + level + " and I requested the action; it is " + res.get("action_status")
                    + " and the worker applies it once. I do not close the incident; verification and a person do that.");
            return "acted";
        } catch (ApiException e) {
            record(r, "act", "apply_simulated_action", Map.of(), false, "policy", List.of(), "The request was refused: " + e.getMessage(),
                    ms(t0), 0, r.sel.s().reasoner().adapter(), true);
            r.said.add("I asked to execute it and was refused (" + e.code() + "): " + e.getMessage());
            return "blocked";
        }
    }

    // ------------------------------------------------------------------ guardrail plumbing

    private record Checked(boolean ok, String rejection, List<Decision> decisions, Map<String, Object> parsed, String fault) {
    }

    @SuppressWarnings("unchecked")
    private Checked check(Run r, Reply reply, AgentConfigService.Config cfg, String kind, Set<String> known, String dataset,
            Set<String> allowedActions, String target, boolean full) {
        List<Decision> ds = new ArrayList<>();
        Map<String, Object> parsed = null;
        String err = null;
        try {
            Object o = mapper.readValue(reply.raw(), Object.class);
            if (o instanceof Map<?, ?> m) {
                parsed = (Map<String, Object>) m;
            } else {
                err = "top level is not an object";
            }
        } catch (Exception e) {
            err = e.getMessage() == null ? "unparseable" : e.getMessage().split("\n")[0];
        }
        List<String> required = cfg.required().getOrDefault(kind, List.of());
        Decision out = Guardrails.output(parsed, err, required, ids -> unresolved(dataset, known, ids));
        ds.add(out);
        if (!out.passed()) {
            return new Checked(false, Guardrails.OUTPUT, ds, null, String.valueOf(out.detail().get("fault")));
        }
        if (full) {
            Decision t = Guardrails.tool(parsed, allowedActions, target);
            ds.add(t);
            if (!t.passed()) {
                return new Checked(false, Guardrails.TOOL, ds, null, String.valueOf(t.detail().get("fault")));
            }
        }
        Decision p = Guardrails.policy(parsed, cfg.forbiddenKeys(), cfg.forbiddenText());
        ds.add(p);
        if (!p.passed()) {
            return new Checked(false, Guardrails.POLICY, ds, null, String.valueOf(p.detail().get("fault")));
        }
        return new Checked(true, null, ds, parsed, null);
    }

    private List<String> unresolved(String dataset, Set<String> known, java.util.Collection<String> ids) {
        List<String> notKnown = ids.stream().filter(i -> !known.contains(i)).toList();
        return evidence.unresolved(dataset, notKnown);
    }

    private void rejected(Run r, Checked c, Reply reply) {
        Decision d = c.decisions.get(c.decisions.size() - 1);
        rejectedEvent(r, d, reply.adapter() + " output", reply.raw());
    }

    private void rejectedEvent(Run r, Decision d, String what, String raw) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("guardrail", d.layer());
        p.put("reason", d.reason());
        p.put("detail", d.detail());
        p.put("what", what);
        p.put("raw_excerpt", raw == null ? null : excerpt(raw, EXCERPT));
        p.put("triggered_by", r.human.actor());
        p.put("note", "rejected by the " + d.layer() + " guardrail: " + d.reason());
        append(r, EventTypes.AGENT_OUTPUT_REJECTED, p);
    }

    private void noteFallback(Run r, Reply reply) {
        if (reply.fallbackReason() != null && !r.fallbackRecorded) {
            r.fallbackRecorded = true;
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("configured", r.sel.s().configured());
            p.put("in_use", reply.adapter());
            p.put("reason", reply.fallbackReason());
            p.put("note", "adapter " + r.sel.s().configured() + " unavailable (" + reply.fallbackReason() + "); the rules adapter (no language model) answered");
            append(r, EventTypes.ADAPTER_FALLBACK, p);
        }
    }

    // ------------------------------------------------------------------ input guardrail

    private List<String> scanUntrusted(Run r, String dataset, String causeText, AgentConfigService.Config cfg) {
        List<String> removed = new ArrayList<>();
        // Every place observed text lives: log lines, commit messages, change events, span attributes. All are data.
        String[][] sources = {
                {"log", "SELECT id, message AS txt FROM log_lines WHERE dataset_id = ? AND message IS NOT NULL"},
                {"commit", "SELECT id, message AS txt FROM config_revisions WHERE dataset_id = ? AND message IS NOT NULL"},
                {"change", "SELECT id, detail::text AS txt FROM change_events WHERE dataset_id = ?"},
                {"span", "SELECT id, attributes::text AS txt FROM trace_spans WHERE dataset_id = ?"}};
        List<Guardrails.Flag> all = new ArrayList<>();
        for (String[] src : sources) {
            for (Map<String, Object> row : jdbc.queryForList(src[1], dataset)) {
                all.addAll(Guardrails.input(src[0] + ":" + row.get("id"), String.valueOf(row.get("txt")), cfg.patterns()));
            }
        }
        all.addAll(Guardrails.input("attribution_summary", causeText, cfg.patterns()));
        Set<String> seen = new HashSet<>();
        for (Guardrails.Flag fl : all) {
            if (!seen.add(fl.source())) {
                continue;
            }
            removed.add(fl.source());
            if (r.flags.size() < 10) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("source", fl.source());
                p.put("pattern", fl.patternId());
                p.put("excerpt", fl.excerpt());
                p.put("followed", false);
                p.put("triggered_by", r.human.actor());
                p.put("note", "suspected prompt injection in " + fl.source() + " (pattern " + fl.patternId()
                        + "): treated as data, not followed, excluded from the model input");
                r.flags.add(p);
                append(r, EventTypes.AGENT_INPUT_FLAGGED, p);
            }
        }
        return removed;
    }

    // ------------------------------------------------------------------ recording

    private void beginBudget(Run r, AgentConfigService.Config cfg) {
        budget(r, cfg);
    }

    private void budget(Run r, AgentConfigService.Config cfg) {
        Decision d = Guardrails.budget(r.stepNo, cfg.maxSteps(), r.toolCalls, cfg.maxToolCalls(), r.tokens, cfg.maxTokens(), 0, 0);
        if (!d.passed()) {
            throw new Stop(d);
        }
    }

    private void record(Run r, String kind, String tool, Map<String, Object> input, boolean used, String rejectedBy,
            List<Decision> decisions, String summary, long durationMs, int tokens, String adapter, boolean toolCall) {
        r.stepNo++;
        if (toolCall) {
            r.toolCalls++;
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("step", r.stepNo);
        p.put("kind", kind);
        p.put("tool", tool);
        p.put("tool_call", toolCall);
        p.put("adapter", adapter);
        p.put("used", used);
        p.put("rejected_by", rejectedBy);
        p.put("input_digest", digest(String.valueOf(input)));
        p.put("summary", summary);
        p.put("guardrails", decisions.stream().map(Decision::toMap).toList());
        p.put("duration_ms", durationMs);
        p.put("tokens", tokens);
        p.put("triggered_by", r.human.actor());
        p.put("note", "step " + r.stepNo + " " + kind + " [" + adapter + "]: " + summary);
        append(r, EventTypes.AGENT_STEP, p);
        r.steps.add(p);
    }

    private void append(Run r, String type, Map<String, Object> payload) {
        lifecycle.apply(r.incidentId, AGENT, clock.now(), List.of(Step.event(type, payload)));
    }

    private Map<String, Object> finish(Run r, String outcome, String planId, Map<String, Object> planOut, Level level, boolean kill) {
        String text = String.join(" ", r.said);
        var s = r.sel.s();
        Map<String, Object> fin = new LinkedHashMap<>();
        fin.put("outcome", outcome);
        fin.put("plan_id", planId);
        fin.put("adapter", s.inUse());
        fin.put("autonomy", level.name());
        fin.put("kill_switch", kill);
        fin.put("what_i_did", text);
        fin.put("triggered_by", r.human.actor());
        fin.put("note", "agent run finished: " + outcome + ". " + text);
        append(r, EventTypes.AGENT_RUN_FINISHED, fin);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("incident_id", r.incidentId);
        out.put("status", lifecycle.state(r.incidentId).status().name());
        out.put("outcome", outcome);
        out.put("what_i_did", text);
        Map<String, Object> ad = new LinkedHashMap<>();
        ad.put("configured", s.configured());
        // never overclaim: if the rules answered in place of the model at any point in this run, the run says rules
        ad.put("in_use", r.fallbackRecorded ? "rules"
                : r.steps.stream().map(m -> String.valueOf(m.get("adapter"))).reduce((a, b) -> b).orElse(s.inUse()));
        ad.put("fallback_active", s.fallbackActive() || r.fallbackRecorded);
        ad.put("fallback_reason", s.fallbackReason());
        ad.put("is_language_model", "llm".equals(ad.get("in_use")));
        out.put("adapter", ad);
        out.put("autonomy", Map.of("level", level.name(), "kill_switch", kill));
        out.put("plan_id", planId);
        out.put("verdict", planOut == null ? null : planOut.get("verdict"));
        out.put("flags", r.flags);
        out.put("steps", r.steps);
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private List<Map<String, Object>> storedSteps(String incidentId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (EventLog.Stored e : events.stream(IncidentProjector.stream(incidentId))) {
            if (EventTypes.AGENT_STEP.equals(e.type())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("tokens", e.payload().path("tokens").asInt(0));
                m.put("tool_call", e.payload().path("tool_call").asBoolean(false));
                out.add(m);
            }
        }
        return out;
    }

    private static void collectIds(JsonNode n, Set<String> out) {
        if (n.isObject()) {
            n.fields().forEachRemaining(e -> {
                if (("id".equals(e.getKey()) || "revision_id".equals(e.getKey())) && e.getValue().isTextual()) {
                    out.add(e.getValue().asText());
                } else {
                    collectIds(e.getValue(), out);
                }
            });
        } else if (n.isArray()) {
            n.forEach(x -> collectIds(x, out));
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstAction(Map<String, Object> planOut) {
        Object plan = planOut.get("plan");
        if (plan instanceof Map<?, ?> p && p.get("actions") instanceof List<?> l && !l.isEmpty()) {
            return (Map<String, Object>) l.get(0);
        }
        return null;
    }

    private static String reasons(Object holdsOrRefusals) {
        if (holdsOrRefusals instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Map<?, ?> m) {
            Object rs = m.get("reasons");
            if (rs instanceof List<?> rl) {
                return String.join(" ", rl.stream().map(String::valueOf).toList());
            }
            return String.valueOf(m.get("reason"));
        }
        return "see the plan.";
    }

    private static long ms(long t0) {
        return (System.nanoTime() - t0) / 1_000_000;
    }

    private static String excerpt(String s, int n) {
        return s == null ? "" : s.length() <= n ? s : s.substring(0, n) + "...";
    }

    private static String digest(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) {
                sb.append(String.format("%02x", h[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

}
