package com.chabagan.ops.core.incident;

import java.util.List;
import java.util.Optional;

/**
 * The lifecycle of one incident. It holds the current state and whether a passed verification is on record for the
 * current attempt. Every change goes through {@link #apply}, which either returns the {@link Transition} or throws;
 * nothing else can move the status.
 */
public final class Incident {

    private IncidentState state;
    private boolean verified;

    private Incident(IncidentStatus status, boolean verified) {
        this.state = States.of(status);
        this.verified = verified;
    }

    public static Incident of(IncidentStatus status, boolean verified) {
        return new Incident(status, verified);
    }

    public IncidentStatus status() {
        return state.status();
    }

    public boolean verified() {
        return verified;
    }

    /** Triggers legal right now. */
    public java.util.Set<Trigger> allowed() {
        return state.allowed();
    }

    /**
     * Applies a trigger. Closing needs a recorded verification; asking for it before the status is checked means a
     * closure with no verification is always reported as that, whatever the status.
     */
    public Transition apply(Trigger trigger) {
        if (trigger == Trigger.CLOSE && !verified) {
            throw new VerificationMissingException(status());
        }
        IncidentStatus from = state.status();
        IncidentStatus to = state.on(trigger).orElseThrow(() -> new IllegalTransitionException(from, trigger, state.allowed()));
        state = States.of(to);
        if (to != IncidentStatus.RESOLVED) {
            verified = false;
        }
        return new Transition(from, to, trigger);
    }

    /** Records that the indicator recovered while VERIFYING; closure by a human is still to come. */
    public void markVerified() {
        verified = true;
    }

    /**
     * The triggers that take an incident in the attribution part of the lifecycle to {@code outcome}, ATTRIBUTED or
     * NEEDS_REVIEW. Empty list = already there; empty optional = no legal route from here.
     */
    public static Optional<List<Trigger>> routeToAttributionOutcome(IncidentStatus from, IncidentStatus outcome) {
        boolean attributed = outcome == IncidentStatus.ATTRIBUTED;
        if (!attributed && outcome != IncidentStatus.NEEDS_REVIEW) {
            throw new IllegalArgumentException("outcome must be ATTRIBUTED or NEEDS_REVIEW");
        }
        Trigger end = attributed ? Trigger.ATTRIBUTE : Trigger.DECLINE;
        return switch (from) {
            case DETECTED -> Optional.of(List.of(Trigger.START_ATTRIBUTION, end));
            case ATTRIBUTING -> Optional.of(List.of(end));
            case NEEDS_REVIEW -> attributed ? Optional.of(List.of(Trigger.REVIEW_INPUT, end)) : Optional.of(List.of());
            case ATTRIBUTED -> attributed ? Optional.of(List.of()) : Optional.of(List.of(Trigger.RETURN_TO_REVIEW));
            default -> Optional.empty();
        };
    }
}
