package com.chabagan.ops.core.verify;

import java.util.Map;

/** Everything the verifier is allowed to decide with; read from configuration, never from code. */
public record VerificationPolicy(double recoveredBurnBelow, long minPostActionSeconds, String attemptContextKey,
        int escalateAfterFailed, boolean simulatedEnabled, boolean simulatedNeedsCauseRemoved,
        Map<String, Double> simulatedResidualRate) {
}
