package com.chabagan.ops.app.worker;

import com.chabagan.ops.app.incident.ExecutionGate;
import com.chabagan.ops.app.incident.IncidentLifecycle;
import com.chabagan.ops.app.incident.VerificationService;
import com.chabagan.ops.app.incident.IncidentLifecycle.Step;
import com.chabagan.ops.app.remediation.CauseFieldsReader;
import com.chabagan.ops.app.remediation.RemediationSelector;
import com.chabagan.ops.app.safety.PlanKinds;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.app.store.IncidentRepository;
import com.chabagan.ops.app.store.OutboxRepository;
import com.chabagan.ops.app.store.StoreHealth;
import com.chabagan.ops.core.incident.EventTypes;
import com.chabagan.ops.core.incident.IncidentStatus;
import com.chabagan.ops.core.incident.Snapshot;
import com.chabagan.ops.core.incident.Trigger;
import com.chabagan.ops.core.observe.Clock;
import com.chabagan.ops.core.remediation.ActionCommand;
import com.chabagan.ops.core.remediation.ChangePlanner;
import com.chabagan.ops.core.remediation.PreconditionFailedException;
import com.chabagan.ops.core.remediation.Remediation;
import com.chabagan.ops.core.remediation.RemediationContext;
import com.chabagan.ops.core.remediation.RemediationEvent;
import com.chabagan.ops.core.remediation.RemediationFailedException;
import com.chabagan.ops.core.remediation.RemediationOutcome;
import com.chabagan.ops.core.remediation.RemediationOutcome.AppliedEdit;
import com.chabagan.ops.core.remediation.RemediationUnavailableException;
import com.chabagan.ops.core.remediation.Rung;
import com.chabagan.ops.core.safety.Decision;
import com.chabagan.ops.core.safety.Verdict;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The only thing that executes an action. It claims an outbox row, runs the safety chain once more, applies the command
 * through the Remediation port and records what happened. A row is handled in three steps that survive a kill between
 * any two of them:
 *
 * <ol>
 *   <li>claim (lease, attempts + 1): a row whose lease runs out is claimed again;</li>
 *   <li>apply through the port: idempotent on the row's key and guarded by preconditions, so a second try after a
 *       crash finds the key already applied and changes nothing;</li>
 *   <li>finalize in ONE transaction: the audit event, the status move and the outbox row, skipped if somebody else
 *       already finalized this row.</li>
 * </ol>
 *
 * Nothing is applied unless the event store accepts writes (fail closed), the incident is still EXECUTING and the gate
 * still allows it. Permanent failures (a precondition, a refusal, no approval) are recorded as {@code action_failed}
 * and, for an execution, hand the incident to a person (ESCALATED) instead of looping. Transient ones are retried with a
 * back-off up to {@code ops.worker.max-attempts}.
 */
@Service
public class ActionExecutor {

    private static final Logger log = LoggerFactory.getLogger(ActionExecutor.class);
    private static final Actor WORKER = new Actor("ops-worker", "platform");
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    private final OutboxRepository outbox;
    private final EventLog events;
    private final IncidentLifecycle lifecycle;
    private final IncidentRepository incidents;
    private final RemediationSelector remediation;
    private final CauseFieldsReader causes;
    private final ExecutionGate gate;
    private final Clock clock;
    private final StoreHealth health;
    private final WorkerFaults faults;
    private final VerificationService verification;
    private final boolean autoVerify;
    private final TransactionTemplate tx;
    private final String workerId = "worker-" + UUID.randomUUID().toString().substring(0, 8);
    private final int leaseSeconds;
    private final int maxAttempts;
    private final int backoffSeconds;

    public ActionExecutor(OutboxRepository outbox, EventLog events, IncidentLifecycle lifecycle, IncidentRepository incidents,
            RemediationSelector remediation, CauseFieldsReader causes, ExecutionGate gate, Clock clock, StoreHealth health,
            WorkerFaults faults, VerificationService verification, PlatformTransactionManager tm, @Value("${ops.verification.auto:true}") boolean autoVerify, @Value("${ops.worker.lease-seconds:30}") int leaseSeconds,
            @Value("${ops.worker.max-attempts:3}") int maxAttempts, @Value("${ops.worker.retry-backoff-seconds:2}") int backoffSeconds) {
        this.outbox = outbox;
        this.events = events;
        this.lifecycle = lifecycle;
        this.incidents = incidents;
        this.remediation = remediation;
        this.causes = causes;
        this.gate = gate;
        this.clock = clock;
        this.health = health;
        this.faults = faults;
        this.verification = verification;
        this.autoVerify = autoVerify;
        this.tx = new TransactionTemplate(tm);
        this.leaseSeconds = leaseSeconds;
        this.maxAttempts = maxAttempts;
        this.backoffSeconds = backoffSeconds;
    }

    public String workerId() {
        return workerId;
    }

    /** Handles rows until none is due. Returns how many it handled. */
    public int drain() {
        int n = 0;
        while (n < 10_000 && runOnce()) {
            n++;
        }
        return n;
    }

    /** Claims and handles one row. False when there was nothing to do (or the store refuses execution). */
    public boolean runOnce() {
        if (!health.check().executionAllowed()) {
            return false;                       // fail closed: claim nothing, the rows wait
        }
        Optional<OutboxRepository.Row> claimed = outbox.claim(workerId, leaseSeconds);
        if (claimed.isEmpty()) {
            return false;
        }
        OutboxRepository.Row row = claimed.get();
        try {
            if (OutboxRepository.UNDO.equals(row.kind())) {
                undo(row);
            } else {
                apply(row);
            }
        } catch (WorkerFaults.WorkerCrash crash) {
            throw crash;                        // a kill: leave the row CLAIMED, its lease will run out
        } catch (StoreHealth.Unavailable e) {
            log.warn("outbox row {} deferred: {}", row.id(), e.getMessage());
            outbox.defer(row.id(), e.getMessage(), backoffSeconds);
        } catch (RuntimeException e) {
            log.warn("outbox row {} ({}) failed: {}", row.id(), row.kind(), e.toString());
            retryOrFail(row, e.getClass().getSimpleName() + ": " + e.getMessage(), "worker_error");
        }
        return true;
    }

    // ------------------------------------------------------------------------------------------------- apply

    private void apply(OutboxRepository.Row row) {
        EventLog.Stored req = events.byId(row.requestEventId()).orElse(null);
        if (req == null) {
            outbox.fail(row.id(), "the request event " + row.requestEventId() + " no longer exists");
            return;
        }
        String incidentId = row.incidentId();
        Optional<Snapshot> found = incidents.find(incidentId).isPresent() ? Optional.of(lifecycle.state(incidentId)) : Optional.empty();
        if (found.isEmpty()) {
            outbox.fail(row.id(), "incident " + incidentId + " no longer exists");
            return;
        }
        Snapshot snap = found.get();
        Actor requester = new Actor(req.actor(), req.role());
        JsonNode p = req.payload();
        String planId = p.path("plan_id").asText();
        String actionId = p.path("action_id").asText();
        String action = p.path("action").asText();
        String target = p.path("target").asText();
        String key = row.idempotencyKey();

        if (snap.status() != IncidentStatus.EXECUTING) {
            fail(row, req, requester, "incident_not_executing", "The incident is " + snap.status() + ", not EXECUTING: a person "
                    + "stopped or changed it after the action was queued, so nothing was applied.", Map.of("current_status", snap.status().name()),
                    false);
            return;
        }
        JsonNode plan = gate.plan(incidentId, planId).orElse(null);
        JsonNode planned = plan == null ? null : ExecutionGate.action(plan, actionId).orElse(null);
        if (planned == null) {
            fail(row, req, requester, "plan_missing", "Plan " + planId + " or action " + actionId + " is not in the history.", Map.of(), true);
            return;
        }
        // The safety chain once more, with fresh evidence and the approval as it stands now.
        String approver = gate.approver(incidentId, planId, actionId);
        Decision decision = gate.atExecution(incidentId, snap.datasetId(), planned, actionId, key, approver, row.requestEventId());
        if (decision != null && decision.refused()) {
            Verdict r = decision.refusal();
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("guard", r.guard());
            ev.put("guard_evidence", r.evidence());
            fail(row, req, requester, PlanKinds.kind(r.guard()), r.reason(), ev, true);
            return;
        }
        boolean needsApproval = planned.path("requires_approval").asBoolean() || (decision != null && decision.held());
        if (needsApproval && approver == null) {
            Verdict recent = decision == null ? null : decision.holds().stream()
                    .filter(h -> "human_recency".equals(h.guard()) || "emergency".equals(h.guard())).findFirst().orElse(null);
            Map<String, Object> ev = new LinkedHashMap<>();
            if (recent != null) {
                ev.put("guard", recent.guard());
                ev.put("guard_evidence", recent.evidence());
            }
            fail(row, req, requester, recent != null ? PlanKinds.kind(recent.guard()) : "approval_missing", recent != null
                    ? recent.reason() : "Action " + actionId + " needs an approval that is not on record.", ev, true);
            return;
        }
        Optional<Rung> rung = gate.rung(action);
        if (rung.isEmpty()) {
            fail(row, req, requester, "action_not_on_ladder", "'" + action + "' is no longer a rung of the recovery ladder.", Map.of(), true);
            return;
        }
        Optional<CauseFieldsReader.Cause> cause = causes.read(incidentId);
        Instant at = clock.now();
        ActionCommand cmd = ChangePlanner.plan(rung.get(), snap.datasetId(), actionId, target,
                cause.map(CauseFieldsReader.Cause::objectRef).orElse(null),
                cause.map(CauseFieldsReader.Cause::fields).orElse(List.of()), key, requester.actor(), at)
                .withContext(new RemediationContext(incidentId, cause.map(CauseFieldsReader.Cause::changeEvent).orElse(null), planId,
                        planned.path("reason").asText(null), approver, needsApproval, evidenceOf(cause)));

        health.requireWritable();               // the audit record must be writable before the effect (fail closed)
        RemediationOutcome outcome;
        try {
            outcome = remediation.current().apply(cmd);
        } catch (PreconditionFailedException e) {
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("object", e.objectRef());
            ev.put("field", e.field());
            ev.put("expected", e.expected());
            ev.put("actual", e.actual());
            fail(row, req, requester, "precondition_failed", e.getMessage(), ev, true);
            return;
        } catch (RemediationFailedException e) {
            Map<String, Object> ev = new LinkedHashMap<>(e.detail());
            fail(row, req, requester, e.kind(), e.getMessage(), ev, true, e.events());   // the adapter already compensated
            return;
        } catch (RemediationUnavailableException e) {
            retryOrFail(row, e.getMessage(), "remediation_unavailable");
            return;
        }
        faults.afterApply(row);                 // chaos switch: a kill here leaves the effect without its audit record

        Map<String, Object> done = new LinkedHashMap<>();
        done.put("kind", OutboxRepository.APPLY);
        done.put("request_event_id", row.requestEventId());
        done.put("plan_id", planId);
        done.put("action_id", actionId);
        done.put("action", action);
        done.put("target", target);
        done.put("marker", cmd.marker());
        done.put("outcome", outcome.toMap());
        done.put("approved_by", approver);
        done.put("gate", decision == null ? null : decision.verdicts().stream().map(Verdict::toMap).toList());
        done.put("evidence", justification(planned, cause));
        done.put("executed_by", workerId);
        done.put("attempts", row.attempts());
        done.put("note", "action " + actionId + " (" + action + " on " + target + ") executed for " + requester.actor()
                + (approver == null ? "" : ", approved by " + approver) + ": " + summary(outcome));
        finalizeRow(row, requester, plan, done, true, outcome.events());
        if (autoVerify && lifecycle.state(row.incidentId()).status() == IncidentStatus.VERIFYING) {
            verification.autoVerify(row.incidentId());      // R6: the platform re-measures; nobody has to vouch for the recovery
        }
    }

    // -------------------------------------------------------------------------------------------------- undo

    private void undo(OutboxRepository.Row row) {
        EventLog.Stored req = events.byId(row.requestEventId()).orElse(null);
        if (req == null || incidents.find(row.incidentId()).isEmpty()) {
            outbox.fail(row.id(), "the request or its incident no longer exists");
            return;
        }
        String incidentId = row.incidentId();
        Snapshot snap = lifecycle.state(incidentId);
        Actor requester = new Actor(req.actor(), req.role());
        String actionId = row.actionId();
        EventLog.Stored executed = events.byId(req.payload().path("executed_event_id").asLong(-1)).orElse(null);
        if (executed == null) {
            fail(row, req, requester, "action_not_executed", "The executed record of " + actionId + " is not in the history.", Map.of(), false);
            return;
        }
        List<AppliedEdit> applied = new ArrayList<>();
        for (JsonNode c : executed.payload().path("outcome").path("changes")) {
            applied.add(new AppliedEdit(c.path("field").asText(), text(c.path("before")), text(c.path("after"))));
        }
        ActionCommand cmd = ChangePlanner.inverse(snap.datasetId(), executed.payload().path("target").asText(), actionId,
                executed.payload().path("action").asText(), applied, executed.payload().path("marker").asBoolean(false),
                row.idempotencyKey(), requester.actor(), clock.now()).withContext(new RemediationContext(incidentId, null,
                executed.payload().path("plan_id").asText(null), req.payload().path("reason").asText(null), null, false, Map.of()));
        health.requireWritable();
        RemediationOutcome outcome;
        try {
            outcome = remediation.current().undo(cmd);
        } catch (PreconditionFailedException e) {
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("object", e.objectRef());
            ev.put("field", e.field());
            ev.put("expected", e.expected());
            ev.put("actual", e.actual());
            fail(row, req, requester, "precondition_failed", e.getMessage() + " The value was changed after the action, so it is "
                    + "not restored over that change.", ev, false);
            return;
        } catch (RemediationFailedException e) {
            fail(row, req, requester, e.kind(), e.getMessage(), new LinkedHashMap<>(e.detail()), false, e.events());
            return;
        } catch (RemediationUnavailableException e) {
            retryOrFail(row, e.getMessage(), "remediation_unavailable");
            return;
        }
        faults.afterApply(row);
        Map<String, Object> done = new LinkedHashMap<>();
        done.put("kind", OutboxRepository.UNDO);
        done.put("request_event_id", row.requestEventId());
        done.put("plan_id", executed.payload().path("plan_id").asText(null));
        done.put("action_id", actionId);
        done.put("action", executed.payload().path("action").asText(null));
        done.put("target", executed.payload().path("target").asText(null));
        done.put("original_event_id", executed.id());
        done.put("reason", req.payload().path("reason").asText(null));
        done.put("outcome", outcome.toMap());
        done.put("executed_by", workerId);
        done.put("attempts", row.attempts());
        done.put("note", "action " + actionId + " undone for " + requester.actor() + ": " + summary(outcome));
        finalizeRow(row, requester, null, done, false, outcome.events());
    }

    // --------------------------------------------------------------------------------------------- recording

    /** The audit event, the status move and the outbox row in one transaction; skipped if the row was finalized already. */
    private void finalizeRow(OutboxRepository.Row row, Actor requester, JsonNode plan, Map<String, Object> payload, boolean apply,
            List<RemediationEvent> remediationEvents) {
        tx.executeWithoutResult(s -> {
            incidents.lockRow(row.incidentId());
            if (!outbox.isOpen(row.id())) {
                return;                          // a worker that took over after our lease ran out already recorded this
            }
            Snapshot cur = lifecycle.state(row.incidentId());
            List<Step> steps = new ArrayList<>(remediationSteps(remediationEvents));   // pr_opened ... sync_applied come first
            String type = apply ? EventTypes.ACTION_EXECUTED : EventTypes.ACTION_UNDONE;
            if (apply && cur.status() == IncidentStatus.EXECUTING && plan != null
                    && remaining(row.incidentId(), plan, payload.get("action_id").toString()).isEmpty()) {
                steps.add(Step.of(Trigger.COMPLETE_EXECUTION, type, payload, "every action of plan " + payload.get("plan_id") + " has run"));
            } else {
                steps.add(Step.event(type, payload));
            }
            lifecycle.apply(row.incidentId(), requester, clock.now(), steps);
            outbox.done(row.id());
        });
    }

    /** A failure that trying again cannot fix: recorded with its reason and evidence; an execution then goes to a person. */
    private void fail(OutboxRepository.Row row, EventLog.Stored req, Actor requester, String kind, String reason,
            Map<String, Object> evidence, boolean escalate) {
        fail(row, req, requester, kind, reason, evidence, escalate, List.of());
    }

    /** As above; {@code before} are the facts the adapter produced on the way (pr_opened, ci_failed, remediation_compensated ...). */
    private void fail(OutboxRepository.Row row, EventLog.Stored req, Actor requester, String kind, String reason,
            Map<String, Object> evidence, boolean escalate, List<RemediationEvent> before) {
        tx.executeWithoutResult(s -> {
            incidents.lockRow(row.incidentId());
            if (!outbox.isOpen(row.id())) {
                return;
            }
            Snapshot cur = lifecycle.state(row.incidentId());
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("kind", kind);
            p.put("request_event_id", row.requestEventId());
            p.put("operation", row.kind());
            p.put("plan_id", req.payload().path("plan_id").asText(null));
            p.put("action_id", row.actionId());
            p.put("action", req.payload().path("action").asText(null));
            p.put("target", req.payload().path("target").asText(null));
            p.put("reason", reason);
            p.put("evidence", evidence);
            p.put("attempts", row.attempts());
            p.put("executed_by", workerId);
            p.put("current_status", cur.status().name());
            boolean toPerson = escalate && cur.status() == IncidentStatus.EXECUTING;
            p.put("note", "action " + row.actionId() + " was not " + (OutboxRepository.UNDO.equals(row.kind()) ? "undone" : "applied")
                    + " (" + kind + "): " + reason + (toPerson ? " Handed to a person." : ""));
            List<Step> steps = new ArrayList<>(remediationSteps(before));
            steps.add(Step.event(EventTypes.ACTION_FAILED, p));
            if (toPerson) {
                Map<String, Object> ep = new LinkedHashMap<>();
                ep.put("plan_id", p.get("plan_id"));
                ep.put("action_id", row.actionId());
                ep.put("reason", reason);
                ep.put("failure_kind", kind);
                ep.put("note", "escalated to a person: action " + row.actionId() + " could not be applied (" + kind + "). " + reason);
                steps.add(Step.of(Trigger.ESCALATE, EventTypes.INCIDENT_ESCALATED, ep, reason));
            }
            lifecycle.apply(row.incidentId(), toPerson ? WORKER : requester, clock.now(), steps);
            outbox.fail(row.id(), kind + ": " + reason);
        });
    }

    /** A failure that may pass: back in the queue with a back-off, or failed for good once the attempts are used up. */
    private void retryOrFail(OutboxRepository.Row row, String error, String kind) {
        if (row.attempts() >= maxAttempts) {
            EventLog.Stored req = events.byId(row.requestEventId()).orElse(null);
            if (req != null) {
                try {
                    fail(row, req, new Actor(req.actor(), req.role()), kind, "gave up after " + row.attempts() + " attempts: " + error,
                            Map.of("last_error", String.valueOf(error)), OutboxRepository.APPLY.equals(row.kind()));
                    return;
                } catch (RuntimeException e) {
                    log.error("could not record the failure of outbox row {}: {}", row.id(), e.toString());
                }
            }
            return;                              // the store is not taking writes: the lease runs out, the row is tried later
        }
        try {
            outbox.release(row.id(), error, backoffSeconds * row.attempts());
        } catch (RuntimeException e) {
            log.error("could not release outbox row {}: {}", row.id(), e.toString());
        }
    }

    private List<String> remaining(String incidentId, JsonNode plan, String justNow) {
        List<String> done = new ArrayList<>();
        for (EventLog.Stored e : events.stream(IncidentProjector.stream(incidentId))) {
            if (EventTypes.ACTION_EXECUTED.equals(e.type()) && plan.path("plan_id").asText().equals(e.payload().path("plan_id").asText())) {
                done.add(e.payload().path("action_id").asText());
            }
        }
        done.add(justNow);
        List<String> left = new ArrayList<>();
        for (JsonNode a : plan.path("actions")) {
            if (!done.contains(a.path("action_id").asText())) {
                left.add(a.path("action_id").asText());
            }
        }
        return left;
    }

    /** The evidence that justified the action: the plan's reason and ladder level, and the attribution it rests on. */
    private Map<String, Object> justification(JsonNode planned, Optional<CauseFieldsReader.Cause> cause) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("reason", planned.path("reason").asText(null));
        m.put("ladder_level", planned.path("ladder_level").asText(null));
        cause.ifPresent(c -> {
            m.put("cause_object", c.objectRef());
            m.put("change_event", c.changeEvent());
            m.put("cause_event_id", c.eventId());
            m.put("attribution_evidence", c.evidence());
            m.put("fields", c.fields());
        });
        return m;
    }

    /** The adapter's facts as history events, in the order they happened; each keeps its own time. */
    private static List<Step> remediationSteps(List<RemediationEvent> list) {
        List<Step> steps = new ArrayList<>();
        for (RemediationEvent e : list) {
            Map<String, Object> p = new LinkedHashMap<>(e.payload());
            p.put("happened_at", String.valueOf(e.at()));
            steps.add(Step.event(e.type(), p));
        }
        return steps;
    }

    private static Map<String, Object> evidenceOf(Optional<CauseFieldsReader.Cause> cause) {
        if (cause.isEmpty() || cause.get().evidence() == null || cause.get().evidence().isMissingNode()) {
            return Map.of();
        }
        return JSON.convertValue(cause.get().evidence(), new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String, Object>>() {
        });
    }

    private static String summary(RemediationOutcome o) {
        if (o.changes().isEmpty()) {
            return "no field changed";
        }
        List<String> parts = new ArrayList<>();
        for (AppliedEdit c : o.changes()) {
            parts.add(c.field() + " " + (c.before() == null ? "(unset)" : c.before()) + " -> " + (c.after() == null ? "(removed)" : c.after()));
        }
        return String.join("; ", parts);
    }

    private static String text(JsonNode n) {
        return n.isMissingNode() || n.isNull() ? null : n.asText();
    }
}
