package com.chabagan.ops.core.remediation;

/**
 * Driven port: the thing that changes the cluster. An adapter must make {@link #apply} idempotent on the command's
 * key (the same key twice leaves one effect), check every precondition against the value it holds now, and keep the
 * prior value of everything it changes. Adapters: a simulated cluster and, later, a Git pull-request adapter.
 */
public interface Remediation {

    /** The name an operator picks it by (config {@code ops.remediation.adapter}). */
    String name();

    /**
     * Applies the edits, all or none.
     *
     * @throws PreconditionFailedException a field no longer holds what the command expected: nothing was changed
     * @throws RemediationUnavailableException the cluster could not be reached: nothing was changed, trying again is safe
     */
    RemediationOutcome apply(ActionCommand command);

    /** Applies the inverse edits of an earlier outcome, with the same guarantees. The command's key is the undo's own. */
    RemediationOutcome undo(ActionCommand command);

    /** The current state of an object, as the cluster holds it. */
    ObjectState snapshot(String scope, String objectRef);
}
