package com.chabagan.ops.app.incident;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.api.ErrorCode;
import com.chabagan.ops.app.incident.IncidentLifecycle.Step;
import com.chabagan.ops.app.remediation.RemediationSelector;
import com.chabagan.ops.app.safety.VerificationConfigService;
import com.chabagan.ops.app.slo.IndicatorService;
import com.chabagan.ops.app.slo.SloConfigService;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.DatasetRepository;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.core.incident.EventTypes;
import com.chabagan.ops.core.incident.IncidentStatus;
import com.chabagan.ops.core.incident.Snapshot;
import com.chabagan.ops.core.incident.Trigger;
import com.chabagan.ops.core.observe.Clock;
import com.chabagan.ops.core.observe.MetricsQuery;
import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.slo.Indicator;
import com.chabagan.ops.core.remediation.ObjectState;
import com.chabagan.ops.core.verify.VerificationPolicy;
import com.chabagan.ops.core.verify.VerificationResult;
import com.chabagan.ops.core.verify.Verifier;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * R6: the platform verifies recovery itself. It re-measures the user-visible indicator on the data after the change,
 * records before and after (and whether they were measured or simulated), moves the incident, and hands it to a person
 * when the recovery failed often enough. A caller's opinion never decides; a disagreement is kept as evidence.
 */
@Service
public class VerificationService {

    private static final Logger log = LoggerFactory.getLogger(VerificationService.class);
    private static final Actor PLATFORM = new Actor("ops-verifier", "platform");

    private final IncidentLifecycle lifecycle;
    private final EventLog events;
    private final DatasetRepository datasets;
    private final MetricsQuery metrics;
    private final SloConfigService slo;
    private final VerificationConfigService config;
    private final RemediationSelector remediation;
    private final IndicatorService indicators;
    private final Clock clock;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;

    public VerificationService(IncidentLifecycle lifecycle, EventLog events, DatasetRepository datasets, MetricsQuery metrics,
            SloConfigService slo, VerificationConfigService config, RemediationSelector remediation, IndicatorService indicators, Clock clock,
            com.fasterxml.jackson.databind.ObjectMapper mapper) {
        this.lifecycle = lifecycle;
        this.events = events;
        this.datasets = datasets;
        this.metrics = metrics;
        this.slo = slo;
        this.config = config;
        this.remediation = remediation;
        this.indicators = indicators;
        this.clock = clock;
        this.mapper = mapper;
    }

    /** Called by the worker right after an execution completes. Never throws: a failure leaves the incident in VERIFYING. */
    public void autoVerify(String incidentId) {
        try {
            measure(incidentId, PLATFORM, null, null, "auto");
        } catch (RuntimeException e) {
            log.warn("automatic verification of {} did not complete: {}", incidentId, e.toString());
        }
    }

    /**
     * Re-measures and records. {@code claimed} is the caller's own opinion (may be null): it never decides.
     */
    public Map<String, Object> measure(String incidentId, Actor who, Boolean claimed, String claimedReason, String trigger) {
        Snapshot snap = lifecycle.state(incidentId);
        if (snap.status() != IncidentStatus.VERIFYING) {
            String why = "The incident is " + snap.status() + "; a verification needs it to be VERIFYING. It stays " + snap.status();
            lifecycle.recordRefusal(incidentId, who, clock.now(), "verification", ErrorCode.INVALID_TRANSITION, why, snap.status().name());
            throw new ApiException(ErrorCode.INVALID_TRANSITION, why,
                    Map.of("incident_id", incidentId, "current_status", snap.status().name(), "required_status", "VERIFYING",
                            "prior_state_retained", true));
        }
        EventLog.Stored executed = latestExecuted(incidentId).orElseThrow(() -> new ApiException(ErrorCode.INVALID_TRANSITION,
                "No executed action is recorded on " + incidentId + ", so there is nothing to verify.",
                Map.of("kind", "no_executed_action", "incident_id", incidentId, "prior_state_retained", true)));
        DatasetInfo d = datasets.find(snap.datasetId()).orElseThrow(() -> new ApiException(ErrorCode.SOURCE_UNAVAILABLE,
                "The dataset " + snap.datasetId() + " is not loaded, so the indicator cannot be re-measured.",
                Map.of("kind", "dataset", "prior_state_retained", true)));
        VerificationPolicy policy = config.current();
        var cfg = slo.current();
        Instant appliedAt = appliedAt(d, policy, executed);
        String action = executed.payload().path("action").asText();
        String target = executed.payload().path("target").asText();
        boolean causeRemoved = causeRemoved(snap.datasetId(), target, executed);
        List<RequestObservation> rows = metrics.requests(snap.datasetId(), null, null, Integer.MAX_VALUE, 0);
        Indicator before = before(snap, d);
        VerificationResult r = Verifier.verify(cfg, snap.service(), appliedAt, d.context().windowEnd(), rows, before,
                causeRemoved, action, policy);

        Map<String, Object> p = new LinkedHashMap<>(r.toMap());
        p.put("trigger", trigger);
        p.put("action_id", executed.payload().path("action_id").asText(null));
        p.put("plan_id", executed.payload().path("plan_id").asText(null));
        p.put("rung", action);
        p.put("target", target);
        p.put("executed_event_id", executed.id());
        p.put("applied_at", String.valueOf(appliedAt));
        if (claimed != null) {
            boolean measured = r.status() == VerificationResult.Status.RECOVERED;
            p.put("caller_claim", Map.of("recovered", claimed, "reason", String.valueOf(claimedReason),
                    "agrees_with_measurement", r.status() == VerificationResult.Status.INSUFFICIENT_DATA ? "n/a" : claimed == measured,
                    "note", "the caller's claim is recorded as evidence only; the measurement decides"));
        }
        Instant at = clock.now();
        List<Step> steps = new ArrayList<>();
        switch (r.status()) {
            case RECOVERED -> {
                p.put("note", "recovery verified (" + r.method() + "): " + r.reason() + "; closure by a human is next");
                steps.add(Step.event(EventTypes.RECOVERY_VERIFIED, p));
            }
            case INSUFFICIENT_DATA -> {
                p.put("note", "verification inconclusive: " + r.reason());
                steps.add(Step.event(EventTypes.VERIFICATION_INCONCLUSIVE, p));
            }
            case NOT_RECOVERED -> {
                p.put("note", "indicator did not recover (" + r.method() + "): " + r.reason() + "; back to PLANNING");
                steps.add(Step.of(Trigger.NOT_RECOVERED, EventTypes.VERIFICATION_FAILED, p, r.reason()));
                int failed = failedCount(incidentId) + 1;
                if (failed >= policy.escalateAfterFailed()) {
                    Map<String, Object> ep = new LinkedHashMap<>();
                    ep.put("reason", "verification failed " + failed + " time(s): " + r.reason());
                    ep.put("failure_kind", "verification_failed");
                    ep.put("evidence_bundle", r.toMap());
                    ep.put("tried", tried(incidentId, rung(p)));
                    ep.put("note", "escalated to a person: the recovery was not verified after " + action + " on " + target
                            + "; the same action is not proposed again");
                    steps.add(Step.of(Trigger.ESCALATE, EventTypes.INCIDENT_ESCALATED, ep, r.reason()));
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        var applied = lifecycle.apply(incidentId, who, at, steps);
        out.put("incident_id", incidentId);
        out.put("status", applied.incident().status().name());
        out.put("verification", r.toMap());
        out.put("recovered", r.status() == VerificationResult.Status.RECOVERED);
        return out;
    }

    /** Rungs already tried on this incident and why they did not work: the ladder skips them (no loop). */
    public Map<String, String> tried(String incidentId, Object ignored) {
        Map<String, String> m = new LinkedHashMap<>();
        for (EventLog.Stored e : events.stream(IncidentProjector.stream(incidentId))) {
            if (EventTypes.VERIFICATION_FAILED.equals(e.type())) {
                m.put(e.payload().path("rung").asText(), e.payload().path("reason").asText("did not recover") + " (event " + e.id() + ")");
            }
        }
        return m;
    }

    private static String rung(Map<String, Object> p) {
        return String.valueOf(p.get("rung"));
    }

    private int failedCount(String incidentId) {
        return (int) events.stream(IncidentProjector.stream(incidentId)).stream()
                .filter(e -> EventTypes.VERIFICATION_FAILED.equals(e.type())).count();
    }

    private Optional<EventLog.Stored> latestExecuted(String incidentId) {
        return events.latest(IncidentProjector.stream(incidentId), EventTypes.ACTION_EXECUTED);
    }

    /** When the change took effect: the dataset's recorded attempt time when it has one (replay), else the action's own time. */
    @SuppressWarnings("unchecked")
    private static Instant appliedAt(DatasetInfo d, VerificationPolicy p, EventLog.Stored executed) {
        Object attempt = p.attemptContextKey() == null ? null : d.context().facts().get(p.attemptContextKey());
        if (attempt instanceof Map<?, ?> m && m.get("at") != null) {
            try {
                return java.time.OffsetDateTime.parse(String.valueOf(m.get("at"))).toInstant();
            } catch (RuntimeException ignored) {
                // fall through to the action's own time
            }
        }
        return executed.at();
    }

    private boolean causeRemoved(String scope, String target, EventLog.Stored executed) {
        try {
            ObjectState now = remediation.current().snapshot(scope, target);
            boolean any = false;
            for (var c : executed.payload().path("outcome").path("changes")) {
                any = true;
                String want = c.path("after").isNull() ? null : c.path("after").asText();
                if (!java.util.Objects.equals(want, now.fields().get(c.path("field").asText()))) {
                    return false;
                }
            }
            return any;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The user-visible indicator recorded before the change (the latest indicator_computed of the incident's dataset). */
    private Indicator before(Snapshot snap, DatasetInfo d) {
        try {
            indicators.indicators(d, slo.current(), snap.service(), PLATFORM, "verification", false);   // stored if it never was
        } catch (RuntimeException e) {
            log.warn("indicator for {} could not be stored: {}", snap.service(), e.toString());
        }
        return events.latest("indicator:" + snap.datasetId() + ":" + snap.service(), "indicator_computed")
                .map(e -> {
                    try {
                        return mapper.treeToValue(e.payload().path("result").path("user_visible"), Indicator.class);
                    } catch (Exception ex) {
                        return null;
                    }
                }).orElse(null);
    }
}
