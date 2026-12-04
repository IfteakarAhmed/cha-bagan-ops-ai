package com.chabagan.ops.core.slo;

import com.chabagan.ops.core.observe.MetricSample;
import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.slo.SliResult.Budget;
import com.chabagan.ops.core.slo.SliResult.CrossCheck;
import com.chabagan.ops.core.slo.SliResult.LadderResult;
import com.chabagan.ops.core.slo.SliResult.PathResult;
import com.chabagan.ops.core.slo.SloConfig.ServiceSlo;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * R1: the user-visible indicator for one edge-path service, with every exclusion shown and the indicator without
 * each, from request rows and from metric series independently, cross-checked, then budget and burn ladder.
 * Pure: the same stored data and the same config always give the same result.
 */
public final class SliCalculator {

    private SliCalculator() {
    }

    /**
     * @param dataSpan the time the observations cover (the dataset window)
     * @param rows every request row of the dataset
     * @param samples the metric samples the config's selectors may need
     */
    public static SliResult compute(SloConfig config, String service, Duration dataSpan,
            List<RequestObservation> rows, List<MetricSample> samples) {
        ServiceSlo slo = config.services().get(service);
        if (slo == null) {
            throw new IllegalArgumentException("service '" + service + "' is not in the SLO configuration");
        }
        List<String> notes = new ArrayList<>();
        PathResult fromRows = RequestPath.compute(slo, config.exclusions(), rows);
        PathResult fromMetrics = MetricPath.compute(slo, config.exclusions(), samples);
        CrossCheck cross = CrossChecker.compare(fromRows, fromMetrics);

        PathResult primary = fromRows.available() ? fromRows : fromMetrics.available() ? fromMetrics : null;
        if (primary == null) {
            notes.add("no data on either path: no indicator, budget or decision");
            return new SliResult(service, slo.objective(), slo.windowDays(), slo.budgetingMethod().text(),
                    dataSpan.toSeconds(), "none", null, fromRows, fromMetrics, cross, null, null, notes);
        }
        if (primary == fromMetrics) {
            notes.add("request rows unavailable; the headline numbers come from the metric series");
        }
        if (cross.comparable() && !cross.match()) {
            notes.add("PATHS DISAGREE: " + cross.note() + "; headline numbers follow the request rows");
        }
        Indicator visible = primary.userVisible();
        Budget budget;
        LadderResult ladder = null;
        if (slo.budgetingMethod() == BudgetingMethod.OCCURRENCES) {
            budget = ErrorBudget.occurrences(visible, dataSpan, slo.objective(), slo.windowDays());
            ladder = BurnLadder.evaluate(visible, dataSpan, slo.objective(), config.ladder(), config.longWindowAssumption());
        } else {
            budget = ErrorBudget.unsupported(slo.budgetingMethod(), slo.objective(), slo.windowDays());
            notes.add(budget.basis());
        }
        return new SliResult(service, slo.objective(), slo.windowDays(), slo.budgetingMethod().text(),
                dataSpan.toSeconds(), primary.path(), visible, fromRows, fromMetrics, cross, budget, ladder, notes);
    }
}
