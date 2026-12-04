package com.chabagan.ops.core.incident;

import java.util.Set;

/** The trigger is not legal from the current status. The incident is left as it was. */
public final class IllegalTransitionException extends RuntimeException {

    private final transient IncidentStatus current;
    private final transient Trigger attempted;
    private final transient Set<Trigger> allowed;

    public IllegalTransitionException(IncidentStatus current, Trigger attempted, Set<Trigger> allowed) {
        super("Trigger " + attempted + " is not valid while the incident is " + current);
        this.current = current;
        this.attempted = attempted;
        this.allowed = allowed;
    }

    public IncidentStatus current() {
        return current;
    }

    public Trigger attempted() {
        return attempted;
    }

    public Set<Trigger> allowed() {
        return allowed;
    }
}
