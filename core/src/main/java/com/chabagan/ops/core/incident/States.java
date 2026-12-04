package com.chabagan.ops.core.incident;

import static com.chabagan.ops.core.incident.IncidentStatus.*;
import static com.chabagan.ops.core.incident.Trigger.*;

import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** The ten states of Section 9, one class each. {@link #of} is the only way to get one. */
final class States {

    private States() {
    }

    static IncidentState of(IncidentStatus status) {
        return switch (status) {
            case DETECTED -> new Detected();
            case ATTRIBUTING -> new Attributing();
            case ATTRIBUTED -> new Attributed();
            case NEEDS_REVIEW -> new NeedsReview();
            case PLANNING -> new Planning();
            case AWAITING_APPROVAL -> new AwaitingApproval();
            case EXECUTING -> new Executing();
            case VERIFYING -> new Verifying();
            case RESOLVED -> new Resolved();
            case ESCALATED -> new Escalated();
        };
    }

    /** Shared plumbing: a state is its status plus its own transition table. */
    private abstract static class Base implements IncidentState {
        private final IncidentStatus status;
        private final Map<Trigger, IncidentStatus> next = new EnumMap<>(Trigger.class);

        Base(IncidentStatus status) {
            this.status = status;
        }

        final void to(Trigger trigger, IncidentStatus target) {
            next.put(trigger, target);
        }

        @Override
        public final IncidentStatus status() {
            return status;
        }

        @Override
        public final Optional<IncidentStatus> on(Trigger trigger) {
            return Optional.ofNullable(next.get(trigger));
        }

        @Override
        public final Set<Trigger> allowed() {
            return Set.copyOf(next.keySet());
        }
    }

    /** The anomaly was found; the cause is not claimed. Moves to ATTRIBUTING. */
    static final class Detected extends Base {
        Detected() {
            super(DETECTED);
            to(START_ATTRIBUTION, ATTRIBUTING);
        }
    }

    /** Evidence is being correlated. Moves to ATTRIBUTED or NEEDS_REVIEW. */
    static final class Attributing extends Base {
        Attributing() {
            super(ATTRIBUTING);
            to(ATTRIBUTE, ATTRIBUTED);
            to(DECLINE, NEEDS_REVIEW);
        }
    }

    /** A cause is claimed with evidence. Moves to PLANNING. */
    static final class Attributed extends Base {
        Attributed() {
            super(ATTRIBUTED);
            to(BEGIN_PLANNING, PLANNING);
            to(RETURN_TO_REVIEW, NEEDS_REVIEW);
        }
    }

    /** The platform cannot attribute, or a human must choose. Moves to ATTRIBUTING on reviewer input. */
    static final class NeedsReview extends Base {
        NeedsReview() {
            super(NEEDS_REVIEW);
            to(REVIEW_INPUT, ATTRIBUTING);
        }
    }

    /** A plan is being assembled. Moves to AWAITING_APPROVAL or EXECUTING; may escalate. */
    static final class Planning extends Base {
        Planning() {
            super(PLANNING);
            to(REQUEST_APPROVAL, AWAITING_APPROVAL);
            to(BEGIN_EXECUTION, EXECUTING);
            to(ESCALATE, ESCALATED);
        }
    }

    /** An action needs a human. Moves to EXECUTING on approval, to NEEDS_REVIEW on rejection. */
    static final class AwaitingApproval extends Base {
        AwaitingApproval() {
            super(AWAITING_APPROVAL);
            to(APPROVE, EXECUTING);
            to(REJECT, NEEDS_REVIEW);
        }
    }

    /** An approved action is being applied. Moves to VERIFYING; may escalate. */
    static final class Executing extends Base {
        Executing() {
            super(EXECUTING);
            to(COMPLETE_EXECUTION, VERIFYING);
            to(ESCALATE, ESCALATED);
        }
    }

    /** Waiting to see the indicator recover. RESOLVED needs a verification; failure goes back to PLANNING. */
    static final class Verifying extends Base {
        Verifying() {
            super(VERIFYING);
            to(CLOSE, RESOLVED);
            to(NOT_RECOVERED, PLANNING);
            to(ESCALATE, ESCALATED);
        }
    }

    /** Closed by a human. Only a reopen leaves it. */
    static final class Resolved extends Base {
        Resolved() {
            super(RESOLVED);
            to(REOPEN, ATTRIBUTING);
        }
    }

    /** Automatic handling stopped. A human resumes it, back to PLANNING. */
    static final class Escalated extends Base {
        Escalated() {
            super(ESCALATED);
            to(RESUME, PLANNING);
        }
    }
}
