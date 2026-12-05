package com.chabagan.ops.app.incident;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.api.ErrorCode;
import com.chabagan.ops.app.slo.IndicatorService;
import com.chabagan.ops.app.slo.SloConfigService;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.DatasetRepository;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.app.store.IncidentRepository;
import com.chabagan.ops.app.store.IncidentRepository.Incident;
import com.chabagan.ops.core.incident.EventTypes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * The read side. Everything an incident view shows comes from the incident's own stored events and row, so it stays
 * readable when the monitored service, or the dataset it was computed from, is gone. Only the indicator is computed
 * on demand, and is reported as unavailable (not invented) if it cannot be.
 */
@Service
public class IncidentQueryService {

    private final IncidentRepository incidents;
    private final EventLog events;
    private final DatasetRepository datasets;
    private final IndicatorService indicators;
    private final SloConfigService slo;
    private final ObjectMapper mapper;
    private final com.chabagan.ops.app.remediation.git.RemediationReport remediation;

    public IncidentQueryService(IncidentRepository incidents, EventLog events, DatasetRepository datasets,
            IndicatorService indicators, SloConfigService slo, ObjectMapper mapper,
            com.chabagan.ops.app.remediation.git.RemediationReport remediation) {
        this.remediation = remediation;
        this.incidents = incidents;
        this.events = events;
        this.datasets = datasets;
        this.indicators = indicators;
        this.slo = slo;
        this.mapper = mapper;
    }

    public List<Map<String, Object>> list(String severity, String status, String service) {
        return incidents.list(severity, status, service).stream().map(this::summary).toList();
    }

    public Map<String, Object> detail(String incidentId, Actor who) {
        Incident inc = find(incidentId);
        List<EventLog.Stored> stream = events.stream(IncidentProjector.stream(incidentId));
        Map<String, Object> out = summary(inc);
        out.put("blast_radius", parse(inc.blastRadius()));
        out.put("verification", parse(inc.verification()));
        out.put("closure", parse(inc.closure()));
        out.put("attribution", attribution(stream));
        out.put("plans", plans(stream));
        out.put("remediation", remediation.summary(incidentId));
        out.put("indicator", indicator(inc, who));
        out.put("history", stream.stream().map(this::entry).toList());
        return out;
    }

    public Map<String, Object> timeline(String incidentId) {
        find(incidentId);
        List<EventLog.Stored> stream = events.stream(IncidentProjector.stream(incidentId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("entity_id", incidentId);
        out.put("events", stream.stream().map(this::entry).toList());
        return out;
    }

    /** Decision history of an incident, a plan or an action. Unknown ids are 404, never mapped to another. */
    public Map<String, Object> history(String entityId) {
        if (incidents.find(entityId).isPresent()) {
            return timeline(entityId);
        }
        List<EventLog.Stored> hits = new ArrayList<>(events.byPayloadRef("plan_id", entityId));
        hits.addAll(events.byPayloadRef("action_id", entityId));
        if (hits.isEmpty()) {
            throw new ApiException(ErrorCode.UNKNOWN_REFERENCE, "No incident, plan or action '" + entityId
                    + "' was found; no other id is substituted", Map.of("kind", "entity", "entity_id", entityId));
        }
        hits.sort(java.util.Comparator.comparingLong(EventLog.Stored::id));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("entity_id", entityId);
        out.put("events", hits.stream().distinct().map(this::entry).toList());
        return out;
    }

    // ---------------------------------------------------------------------------------------------- pieces

    private Incident find(String incidentId) {
        return incidents.find(incidentId).orElseThrow(() -> new ApiException(ErrorCode.UNKNOWN_REFERENCE,
                "Incident '" + incidentId + "' was not found; no other incident is substituted",
                Map.of("kind", "incident", "incident_id", incidentId)));
    }

    private Map<String, Object> summary(Incident i) {
        Optional<DatasetInfo> d = datasets.find(i.datasetId());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("incident_id", i.incidentId());
        m.put("title", d.map(x -> x.context().title()).orElse(null));
        m.put("scenario", d.map(x -> x.context().scenario()).orElse(null));
        m.put("service", i.service());
        m.put("dataset_id", i.datasetId());
        m.put("status", i.status());
        m.put("severity", i.severity());
        m.put("severity_reason", i.severityReason());
        m.put("severity_set_by", i.severitySetBy());
        m.put("opened_at", i.openedAt());
        m.put("opened_by", i.openedBy());
        m.put("updated_at", i.updatedAt());
        m.put("closed_at", i.closedAt());
        return m;
    }

    /** The newest generated attribution with the newest human review beside it. */
    private Map<String, Object> attribution(List<EventLog.Stored> stream) {
        EventLog.Stored generated = null;
        EventLog.Stored review = null;
        for (EventLog.Stored e : stream) {
            if (EventTypes.CAUSE_ATTRIBUTED.equals(e.type()) || EventTypes.CAUSE_DECLINED.equals(e.type())) {
                String processing = e.payload().path("processing").asText();
                if ("generated".equals(processing)) {
                    generated = e;
                } else if ("reviewed".equals(processing)) {
                    review = e;
                }
            }
        }
        if (generated == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("generated", mapper.convertValue(generated.payload().get("attribution"), Object.class));
        m.put("generated_event_id", generated.id());
        m.put("review", review == null ? null : entry(review));
        return m;
    }

    /** Plans with their actions and, for each, whether it was approved and executed. */
    private List<Map<String, Object>> plans(List<EventLog.Stored> stream) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (EventLog.Stored e : stream) {
            if (!EventTypes.PLAN_PROPOSED.equals(e.type())) {
                continue;
            }
            String planId = e.payload().path("plan_id").asText();
            Map<String, Object> plan = new LinkedHashMap<>();
            plan.put("plan_id", planId);
            plan.put("summary", e.payload().path("summary").asText());
            plan.put("proposed_by", e.actor());
            plan.put("proposed_at", e.at());
            plan.put("ladder", mapper.convertValue(e.payload().get("ladder"), Object.class));
            List<Map<String, Object>> actions = new ArrayList<>();
            for (JsonNode a : e.payload().path("actions")) {
                String id = a.path("action_id").asText();
                Map<String, Object> m = mapper.convertValue(a, new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String, Object>>() {
                });
                m.put("approval", "none required");
                m.put("executed", false);
                m.put("status", "NOT_REQUESTED");
                for (EventLog.Stored x : stream) {
                    if (!planId.equals(x.payload().path("plan_id").asText())) {
                        continue;
                    }
                    if (EventTypes.APPROVAL_DECIDED.equals(x.type())
                            && (x.payload().path("action_id").isNull() || id.equals(x.payload().path("action_id").asText()))) {
                        m.put("approval", x.payload().path("decision").asText() + "d by " + x.actor());
                    }
                    if (!id.equals(x.payload().path("action_id").asText())) {
                        continue;
                    }
                    switch (x.type()) {
                        case EventTypes.ACTION_REQUESTED -> m.put("status", "QUEUED");
                        case EventTypes.ACTION_EXECUTED -> {
                            m.put("executed", true);
                            m.put("status", "EXECUTED");
                            m.put("outcome", mapper.convertValue(x.payload().get("outcome"), Object.class));
                        }
                        case EventTypes.ACTION_FAILED -> {
                            if (!"undo".equals(x.payload().path("operation").asText())) {
                                m.put("status", "FAILED");
                            }
                        }
                        case EventTypes.ACTION_UNDONE -> m.put("status", "UNDONE");
                        default -> { }
                    }
                }
                if (Boolean.TRUE.equals(m.get("requires_approval")) && "none required".equals(m.get("approval"))) {
                    m.put("approval", "awaiting");
                }
                if (a.path("gate").path("refused_by").isTextual()) {
                    m.put("approval", "refused by guard " + a.path("gate").path("refused_by").asText());
                }
                actions.add(m);
            }
            plan.put("actions", actions);
            out.add(plan);
        }
        return out;
    }

    private Object indicator(Incident inc, Actor who) {
        try {
            DatasetInfo d = datasets.find(inc.datasetId()).orElse(null);
            if (d == null) {
                return Map.of("available", false, "reason", "the dataset " + inc.datasetId() + " is no longer loaded");
            }
            return Map.of("available", true, "services", indicators.indicators(d, slo.current(), inc.service(), who,
                    IndicatorService.TRIGGER_REQUEST, false));
        } catch (RuntimeException e) {
            return Map.of("available", false, "reason", "the indicator could not be computed: " + e.getMessage());
        }
    }

    Map<String, Object> entry(EventLog.Stored e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", e.id());
        m.put("seq", e.seq());
        m.put("type", e.type());
        m.put("at", e.at());
        m.put("actor", e.actor());
        m.put("role", e.role());
        m.put("entity_id", e.payload().path("incident_id").asText(null));
        m.put("note", e.payload().path("note").asText(null));
        m.put("before", mapper.convertValue(e.payload().get("before"), Object.class));
        m.put("after", mapper.convertValue(e.payload().get("after"), Object.class));
        m.put("idempotency_key", e.idempotencyKey());
        m.put("payload", mapper.convertValue(e.payload(), Object.class));
        return m;
    }

    private Object parse(String json) {
        try {
            return json == null ? null : mapper.readValue(json, Object.class);
        } catch (java.io.IOException e) {
            return null;
        }
    }
}
