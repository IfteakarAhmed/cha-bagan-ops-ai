package com.chabagan.ops.app.safety;

import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.core.attribution.Attribution;
import com.chabagan.ops.core.observe.ChangeEvent;
import com.chabagan.ops.core.observe.ChangeEventSource;
import com.chabagan.ops.core.observe.ConfigRevision;
import com.chabagan.ops.core.safety.ChangeFact;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Reads the cause from the incident's own events (the newest generated attribution, or the newest human correction)
 * and the changes to its object from the change records of the dataset. Nothing is hard-coded: a revision or a git
 * change event are treated alike.
 */
@Component
class CauseReader {

    private final EventLog events;
    private final ChangeEventSource changes;
    private final ObjectMapper mapper;

    CauseReader(EventLog events, ChangeEventSource changes, ObjectMapper mapper) {
        this.events = events;
        this.changes = changes;
        this.mapper = mapper;
    }

    /** Empty when no attribution has been generated for the incident. */
    Optional<CauseView> read(String incidentId, DatasetInfo d) {
        EventLog.Stored generated = null;
        EventLog.Stored reviewed = null;
        for (EventLog.Stored e : events.stream(IncidentProjector.stream(incidentId))) {
            if ("cause_attributed".equals(e.type()) || "cause_declined".equals(e.type())) {
                String processing = e.payload().path("processing").asText();
                if ("generated".equals(processing)) {
                    generated = e;
                } else if ("reviewed".equals(processing)) {
                    reviewed = e;
                }
            }
        }
        if (generated == null) {
            return Optional.empty();
        }
        Attribution a = mapper.convertValue(generated.payload().get("attribution"), Attribution.class);
        if (reviewed != null && reviewed.id() > generated.id()) {
            String state = reviewed.payload().path("decision_state").asText();
            if ("declined".equals(state)) {
                return Optional.of(new CauseView(false, null, a.mechanism() == null ? null : a.mechanism().id(), null, null,
                        false, a.symptomService(), List.of()));
            }
            if ("corrected".equals(state)) {
                return Optional.of(fromCorrection(reviewed.payload().path("cause"), a, d));
            }
        }
        if (!a.attributed()) {
            return Optional.of(new CauseView(false, null, a.mechanism() == null ? null : a.mechanism().id(), null, null,
                    false, a.symptomService(), List.of()));
        }
        List<ChangeFact> facts = new ArrayList<>();
        var ce = a.changeEvent();
        String field = a.fields().isEmpty() ? null : a.fields().get(0).field();
        boolean previous = a.fields().stream().anyMatch(f -> f.previousValue() != null);
        if (ce != null) {
            facts.add(new ChangeFact(ce.revisionIds().isEmpty() ? null : ce.revisionIds().get(0), ce.commitSha(),
                    ce.repository(), ce.path(), ce.author(), ce.committedAt(), ce.mergedAt(), ce.syncedAt(), ce.message(),
                    ce.emergency()));
        }
        facts.addAll(laterChanges(d, ce == null ? null : ce.path(), ce == null ? null : ce.commitSha(),
                ce == null ? null : ce.committedAt()));
        return Optional.of(new CauseView(true, a.causeKind(), a.mechanism() == null ? null : a.mechanism().id(),
                a.object() == null ? null : a.object().ref(), field, previous, a.symptomService(), facts));
    }

    private CauseView fromCorrection(JsonNode cause, Attribution generated, DatasetInfo d) {
        String sha = cause.path("change_event").asText(null);
        String field = cause.path("fields").path(0).path("field").asText(null);
        boolean previous = false;
        for (JsonNode f : cause.path("fields")) {
            previous |= !f.path("previous_value").isMissingNode() && !f.path("previous_value").isNull();
        }
        List<ChangeFact> facts = new ArrayList<>();
        Instant committed = instant(cause.path("committed_at"));
        String path = null;
        for (ConfigRevision r : changes.configRevisions(d.context().datasetId(), null, Integer.MAX_VALUE, 0)) {
            if (sha != null && sha.equals(r.commitSha())) {
                path = r.path();
                facts.add(new ChangeFact(r.id(), r.commitSha(), r.repository(), r.path(), r.author(), r.committedAt(),
                        r.mergedAt(), r.syncedAt(), r.message(), r.emergency()));
                break;
            }
        }
        if (facts.isEmpty() && sha != null) {
            facts.add(new ChangeFact(null, sha, null, null, cause.path("author").asText(null), committed,
                    instant(cause.path("merged_at")), instant(cause.path("synced_at")), null, false));
        }
        facts.addAll(laterChanges(d, path, sha, committed));
        return new CauseView(true, cause.path("cause_kind").asText(null),
                generated.mechanism() == null ? null : generated.mechanism().id(), cause.path("object").asText(null), field,
                previous, generated.symptomService(), facts);
    }

    /** Changes to the same path after the cause: undoing the cause would undo these too. */
    private List<ChangeFact> laterChanges(DatasetInfo d, String path, String causeSha, Instant causeAt) {
        List<ChangeFact> out = new ArrayList<>();
        if (path == null || causeAt == null) {
            return out;
        }
        for (ConfigRevision r : changes.configRevisions(d.context().datasetId(), path, Integer.MAX_VALUE, 0)) {
            if (r.committedAt() != null && r.committedAt().isAfter(causeAt) && !r.commitSha().equals(causeSha)) {
                out.add(new ChangeFact(r.id(), r.commitSha(), r.repository(), r.path(), r.author(), r.committedAt(),
                        r.mergedAt(), r.syncedAt(), r.message(), r.emergency()));
            }
        }
        for (ChangeEvent e : changes.changeEvents(d.context().datasetId(), path, causeAt, null, Integer.MAX_VALUE, 0)) {
            if (!"git".equals(e.source())) {
                continue;
            }
            String sha = text(e.detail().get("sha"));
            if (sha != null && !sha.equals(causeSha) && e.at().isAfter(causeAt)) {
                out.add(new ChangeFact(e.id(), sha, e.repository(), e.path(), text(e.detail().get("author")), e.at(), null,
                        null, text(e.detail().get("message")), false));
            }
        }
        return out;
    }

    private static String text(Object o) {
        return o == null ? null : o.toString();
    }

    private static Instant instant(JsonNode n) {
        try {
            return n == null || n.isMissingNode() || n.isNull() ? null : Instant.parse(n.asText());
        } catch (RuntimeException e) {
            return null;
        }
    }
}
