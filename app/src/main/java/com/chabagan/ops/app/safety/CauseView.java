package com.chabagan.ops.app.safety;

import com.chabagan.ops.core.safety.ChangeFact;
import java.util.List;

/** The cause an incident currently stands on (generated, or as a person corrected it), as the safety code reads it. */
record CauseView(boolean attributed, String causeKind, String mechanism, String objectRef, String field,
        boolean hasPreviousValue, String symptomService, List<ChangeFact> changes) {
}
