package com.chabagan.ops.app.incident;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.api.ErrorCode;
import com.chabagan.ops.app.safety.GateService;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.DatasetRepository;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.core.incident.EventTypes;
import com.chabagan.ops.core.remediation.LadderPolicy;
import com.chabagan.ops.core.remediation.ProposedAction;
import com.chabagan.ops.core.remediation.Rung;
import com.chabagan.ops.core.safety.Decision;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * What both halves of execution share: reading the stored plan and approvals, and running the safety chain again with
 * fresh evidence. The API runs it when an action is requested, the worker runs it again right before it applies, so an
 * approval withdrawn, a human change or a budget spent in between is caught at the last moment.
 */
@Component
public class ExecutionGate {

    private final EventLog events;
    private final GateService gate;
    private final DatasetRepository datasets;

    public ExecutionGate(EventLog events, GateService gate, DatasetRepository datasets) {
        this.events = events;
        this.gate = gate;
        this.datasets = datasets;
    }

    public Optional<JsonNode> plan(String incidentId, String planId) {
        return events.stream(IncidentProjector.stream(incidentId)).stream()
                .filter(e -> EventTypes.PLAN_PROPOSED.equals(e.type()) && planId.equals(e.payload().path("plan_id").asText()))
                .map(EventLog.Stored::payload).findFirst();
    }

    public static Optional<JsonNode> action(JsonNode plan, String actionId) {
        for (JsonNode a : plan.path("actions")) {
            if (actionId.equals(a.path("action_id").asText())) {
                return Optional.of(a);
            }
        }
        return Optional.empty();
    }

    /** Who approved this action (or its whole plan), or null. */
    public String approver(String incidentId, String planId, String actionId) {
        return events.stream(IncidentProjector.stream(incidentId)).stream().filter(e ->
                EventTypes.APPROVAL_DECIDED.equals(e.type()) && planId.equals(e.payload().path("plan_id").asText())
                        && "approve".equals(e.payload().path("decision").asText())
                        && (e.payload().path("action_id").isNull() || actionId.equals(e.payload().path("action_id").asText())))
                .map(EventLog.Stored::actor).findFirst().orElse(null);
    }

    public Optional<Rung> rung(String action) {
        return gate.policy().config().find(action);
    }

    public LadderPolicy policy() {
        return gate.policy();
    }

    /**
     * The safety chain at the moment of a request, with fresh evidence. Null when the plan cannot be rebuilt (no
     * dataset or attribution, an action no longer on the ladder): the plan's own approval flag then decides.
     */
    public Decision atRequest(String incidentId, String datasetId, JsonNode planned, String actionId, String key, String approver) {
        return evaluate(incidentId, datasetId, planned, actionId, key, approver, null);
    }

    /** The same chain run by the worker just before it applies; the request itself does not count against the hourly budget. */
    public Decision atExecution(String incidentId, String datasetId, JsonNode planned, String actionId, String key,
            String approver, long requestEventId) {
        return evaluate(incidentId, datasetId, planned, actionId, key, approver, requestEventId);
    }

    private Decision evaluate(String incidentId, String datasetId, JsonNode planned, String actionId, String key,
            String approver, Long requestEventId) {
        Optional<DatasetInfo> d = datasets.find(datasetId);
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
            return requestEventId == null ? gate.evaluate(incidentId, d.get(), basis.get(), a, key, approver, 0)
                    : gate.evaluateAtExecution(incidentId, d.get(), basis.get(), a, key, approver, requestEventId);
        } catch (RuntimeException e) {
            throw new ApiException(ErrorCode.SOURCE_UNAVAILABLE, "The safety gate could not be evaluated (" + e.getMessage()
                    + "); nothing was executed.", Map.of("kind", "safety_gate", "prior_state_retained", true));
        }
    }
}
