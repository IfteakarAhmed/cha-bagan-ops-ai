package com.chabagan.ops.core.incident;

import java.util.Optional;
import java.util.Set;

/**
 * One lifecycle status as an object (State pattern). A state knows which triggers it accepts and where they lead;
 * an illegal transition cannot be expressed because {@link #on} has no answer for it.
 */
public interface IncidentState {

    IncidentStatus status();

    /** The status this trigger leads to from here, or empty when the trigger is not legal in this state. */
    Optional<IncidentStatus> on(Trigger trigger);

    /** The triggers legal in this state. */
    Set<Trigger> allowed();
}
