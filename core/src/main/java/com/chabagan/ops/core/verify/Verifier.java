package com.chabagan.ops.core.verify;

import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.slo.Indicator;
import com.chabagan.ops.core.slo.SliCalculator;
import com.chabagan.ops.core.slo.SliResult;
import com.chabagan.ops.core.slo.SloConfig;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * R6: re-measures the user-visible indicator on the data after the change (same exclusions, same engine as R1) and
 * decides. Pure: the same inputs always give the same result. Measured data always wins; the simulated source is used
 * only when the dataset holds too little data after the change, and is always labelled.
 */
public final class Verifier {

    public static final String MEASURED = "measured";
    public static final String SIMULATED = "simulated";

    private Verifier() {
    }

    /**
     * @param appliedAt when the change took effect
     * @param dataEnd the end of the data
     * @param before the indicator recorded before the change (may be null)
     * @param causeRemoved whether the changed field now holds the intended value
     * @param actionKind the ladder action that ran (selects the simulated profile)
     */
    public static VerificationResult verify(SloConfig cfg, String service, Instant appliedAt, Instant dataEnd,
            List<RequestObservation> rows, Indicator before, boolean causeRemoved, String actionKind, VerificationPolicy p) {
        double objective = cfg.services().get(service).objective();
        List<RequestObservation> post = rows.stream().filter(r -> !r.timestamp().isBefore(appliedAt)).toList();
        Duration span = dataEnd == null ? Duration.ZERO : Duration.between(appliedAt, dataEnd);
        Indicator after = null;
        String method = null;
        if (!post.isEmpty() && span.toSeconds() >= p.minPostActionSeconds()) {
            SliResult r = SliCalculator.compute(cfg, service, span, post, List.of());
            if (r.userVisible() != null) {
                after = r.userVisible();
                method = MEASURED;
            }
        }
        if (after == null && p.simulatedEnabled() && (causeRemoved || !p.simulatedNeedsCauseRemoved()) && p.simulatedResidualRate().containsKey(actionKind)) {
            double rate = p.simulatedResidualRate().get(actionKind);
            after = new Indicator(0, 0, rate, 1.0 - rate, Indicator.burnRate(rate, objective));
            method = SIMULATED;
        }
        if (after == null) {
            return new VerificationResult(VerificationResult.Status.INSUFFICIENT_DATA, "none", before, null,
                    p.recoveredBurnBelow(), appliedAt, dataEnd, post.size(), causeRemoved, false,
                    "only " + post.size() + " requests and " + Math.max(0, span.toSeconds()) + " s of data after the change (need "
                            + p.minPostActionSeconds() + " s); nothing is claimed either way");
        }
        boolean resolved = after.burnRate() < p.recoveredBurnBelow();
        String why;
        VerificationResult.Status status;
        if (resolved && causeRemoved) {
            status = VerificationResult.Status.RECOVERED;
            why = String.format("burn %.2fx after the change, below %.2fx; the cause is removed and the symptom resolved (%s)",
                    after.burnRate(), p.recoveredBurnBelow(), method);
        } else if (resolved) {
            status = VerificationResult.Status.NOT_RECOVERED;
            why = "the symptom eased but the cause is not removed (the field does not hold the intended value)";
        } else {
            status = VerificationResult.Status.NOT_RECOVERED;
            why = String.format("burn %.2fx after the change is not below %.2fx; %s", after.burnRate(), p.recoveredBurnBelow(),
                    causeRemoved ? "the cause was removed but the symptom persists (another cause, or the prior value is also bad)"
                            : "the cause is not removed");
        }
        return new VerificationResult(status, method, before, after, p.recoveredBurnBelow(), appliedAt, dataEnd, post.size(),
                causeRemoved, resolved, why);
    }
}
