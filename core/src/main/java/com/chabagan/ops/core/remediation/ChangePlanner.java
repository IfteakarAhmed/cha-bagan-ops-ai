package com.chabagan.ops.core.remediation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Strategy that turns a ladder rung and the attributed cause into the edits to apply, and an executed action into
 * its inverse. A rung whose policy needs a recorded previous value ({@code has_previous_value: true}) restores
 * that value on the object the cause names; every other rung writes a marker field on its target, labelled
 * simulated, so each rung can be executed and undone. Nothing here names a rung, an object or a field.
 */
public final class ChangePlanner {

    /** A changed field of the cause, as attribution recorded it. */
    public record CauseField(String field, String previousValue, String currentValue) {
    }

    public static final String MARKER_PREFIX = "ops.action.";

    private ChangePlanner() {
    }

    public static ActionCommand plan(Rung rung, String scope, String actionId, String target, String causeObject,
            List<CauseField> causeFields, String key, String actor, Instant at) {
        boolean restores = Boolean.TRUE.equals(rung.when().hasPreviousValue()) && target != null && target.equals(causeObject)
                && causeFields.stream().anyMatch(f -> f.previousValue() != null);
        List<FieldEdit> edits = new ArrayList<>();
        if (restores) {
            for (CauseField f : causeFields) {
                if (f.previousValue() != null) {
                    edits.add(FieldEdit.expecting(f.field(), f.currentValue(), f.previousValue()));
                }
            }
        } else {
            edits.add(FieldEdit.adding(MARKER_PREFIX + actionId, rung.id()));
        }
        return new ActionCommand(scope, target, key, actionId, rung.id(), edits, actor, at, !restores);
    }

    /** The inverse of what was applied: each field expects what the action left and goes back to what it replaced. */
    public static ActionCommand inverse(String scope, String objectRef, String actionId, String action,
            List<RemediationOutcome.AppliedEdit> applied, boolean marker, String undoKey, String actor, Instant at) {
        List<FieldEdit> edits = new ArrayList<>();
        for (RemediationOutcome.AppliedEdit c : applied) {
            edits.add(FieldEdit.exactly(c.field(), c.after(), c.before()));
        }
        return new ActionCommand(scope, objectRef, undoKey, actionId, action, edits, actor, at, marker);
    }

    /** The rung of a stored action, if the ladder still has it. */
    public static Optional<Rung> rung(LadderConfig ladder, String action) {
        return ladder.find(action);
    }
}
