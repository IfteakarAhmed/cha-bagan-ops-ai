package com.chabagan.ops.app.remediation;

import com.chabagan.ops.core.remediation.ActionCommand;
import com.chabagan.ops.core.remediation.FieldEdit;
import com.chabagan.ops.core.remediation.ObjectState;
import com.chabagan.ops.core.remediation.PreconditionFailedException;
import com.chabagan.ops.core.remediation.Remediation;
import com.chabagan.ops.core.remediation.RemediationOutcome;
import com.chabagan.ops.core.remediation.RemediationOutcome.AppliedEdit;
import com.chabagan.ops.core.remediation.RemediationUnavailableException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Remediation adapter 1: a simulated cluster kept in Postgres (V9). Per scenario and object it holds the fields as the
 * cluster would, seeded from the scenario's configuration revisions the first time the object is touched. Every change
 * is a row in the append-only {@code sim_changes} with its before and after, so the prior value is never lost; an undo
 * appends rows. One transaction per command: the object row is locked, the key is looked up (a key already applied
 * returns its recorded changes and changes nothing), every precondition is checked against the value held now, then all
 * edits and their history rows are written together.
 */
@Component
public class SimulatedClusterRemediation implements Remediation {

    public static final String NAME = "simulated";
    private static final TypeReference<LinkedHashMap<String, String>> FIELDS = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;

    public SimulatedClusterRemediation(JdbcTemplate jdbc, PlatformTransactionManager tm, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(tm);
        this.mapper = mapper;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public RemediationOutcome apply(ActionCommand command) {
        return run(command, "apply", RemediationOutcome.APPLIED);
    }

    @Override
    public RemediationOutcome undo(ActionCommand command) {
        return run(command, "undo", RemediationOutcome.UNDONE);
    }

    @Override
    public ObjectState snapshot(String scope, String objectRef) {
        return tx.execute(s -> {
            seed(scope, objectRef);
            return jdbc.queryForObject("SELECT version, fields::text FROM sim_objects WHERE dataset_id = ? AND object_ref = ?",
                    (rs, n) -> new ObjectState(objectRef, rs.getLong(1), fields(rs.getString(2))), scope, objectRef);
        });
    }

    private RemediationOutcome run(ActionCommand c, String kind, String result) {
        try {
            return tx.execute(s -> doRun(c, kind, result));
        } catch (DataAccessException | TransactionException e) {
            throw new RemediationUnavailableException("the simulated cluster could not be reached: " + e.getMessage(), e);
        }
    }

    private RemediationOutcome doRun(ActionCommand c, String kind, String result) {
        seed(c.scope(), c.objectRef());
        long version = 0;
        Map<String, String> fields = new LinkedHashMap<>();
        var row = jdbc.queryForMap("SELECT version, fields::text AS fields FROM sim_objects WHERE dataset_id = ? AND object_ref = ? "
                + "FOR UPDATE", c.scope(), c.objectRef());
        version = ((Number) row.get("version")).longValue();
        fields.putAll(fields(String.valueOf(row.get("fields"))));

        // The same key again: its recorded changes, nothing new.
        List<Map<String, Object>> done = jdbc.queryForList("SELECT field, before, after, version_before, version_after FROM sim_changes "
                + "WHERE dataset_id = ? AND idempotency_key = ? AND kind = ? ORDER BY id", c.scope(), c.idempotencyKey(), kind);
        if (!done.isEmpty()) {
            List<AppliedEdit> changes = new ArrayList<>();
            for (Map<String, Object> d : done) {
                changes.add(new AppliedEdit((String) d.get("field"), (String) d.get("before"), (String) d.get("after")));
            }
            return new RemediationOutcome(result, true, true, NAME, changes, ((Number) done.get(0).get("version_before")).longValue(),
                    ((Number) done.get(0).get("version_after")).longValue());
        }

        // Preconditions, against the values held now. Nothing is written unless all of them hold.
        for (FieldEdit e : c.edits()) {
            String current = fields.get(e.field());
            if (!e.holds(current)) {
                throw new PreconditionFailedException(c.objectRef(), e.field(), e.describeExpectation(), current);
            }
        }
        long after = version + 1;
        List<AppliedEdit> changes = new ArrayList<>();
        for (FieldEdit e : c.edits()) {
            String before = fields.get(e.field());
            if (e.value() == null) {
                fields.remove(e.field());
            } else {
                fields.put(e.field(), e.value());
            }
            changes.add(new AppliedEdit(e.field(), before, e.value()));
            jdbc.update("INSERT INTO sim_changes (dataset_id, object_ref, field, before, after, kind, idempotency_key, action_id, "
                    + "applied_by, at, version_before, version_after, marker) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    c.scope(), c.objectRef(), e.field(), before, e.value(), kind, c.idempotencyKey(), c.actionId(), c.actor(),
                    OffsetDateTime.ofInstant(c.at(), ZoneOffset.UTC), version, after, c.marker());
        }
        jdbc.update("UPDATE sim_objects SET version = ?, fields = ?::jsonb WHERE dataset_id = ? AND object_ref = ?", after,
                json(fields), c.scope(), c.objectRef());
        return new RemediationOutcome(result, false, true, NAME, changes, version, after);
    }

    /** Creates the object the first time it is touched, from the latest value of each field in the revisions. */
    private void seed(String scope, String objectRef) {
        jdbc.update("""
                INSERT INTO sim_objects (dataset_id, object_ref, version, fields, seeded_from)
                SELECT ?, ?, 0, COALESCE(jsonb_object_agg(r.field, r.current_value) FILTER (WHERE r.current_value IS NOT NULL), '{}'::jsonb),
                       'config_revisions'
                FROM (SELECT DISTINCT ON (field) field, current_value FROM config_revisions
                      WHERE dataset_id = ? AND field IS NOT NULL AND (object_kind || '/' || object_name) = ?
                      ORDER BY field, committed_at DESC, id DESC) r
                ON CONFLICT (dataset_id, object_ref) DO NOTHING""", scope, objectRef, scope, objectRef);
    }

    private Map<String, String> fields(String json) {
        try {
            return mapper.readValue(json, FIELDS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("stored cluster fields are not JSON", e);
        }
    }

    private String json(Map<String, String> fields) {
        try {
            return mapper.writeValueAsString(fields);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
