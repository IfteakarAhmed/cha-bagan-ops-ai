package com.chabagan.ops.core.remediation;

import java.time.Instant;
import java.util.List;

/**
 * The Command of Command + Saga: everything needed to apply an action once and to take it back. The idempotency key
 * names the request; the edits carry their preconditions; {@code scope} is the cluster the object lives in (the
 * dataset of the scenario). Time is the Clock port's, passed in.
 */
public record ActionCommand(String scope, String objectRef, String idempotencyKey, String actionId, String action,
        List<FieldEdit> edits, String actor, Instant at, boolean marker, RemediationContext context) {

    public ActionCommand {
        edits = List.copyOf(edits);
    }

    /** A command with no repository context (the simulated cluster needs none). */
    public ActionCommand(String scope, String objectRef, String idempotencyKey, String actionId, String action,
            List<FieldEdit> edits, String actor, Instant at, boolean marker) {
        this(scope, objectRef, idempotencyKey, actionId, action, edits, actor, at, marker, null);
    }

    public ActionCommand withContext(RemediationContext c) {
        return new ActionCommand(scope, objectRef, idempotencyKey, actionId, action, edits, actor, at, marker, c);
    }
}
