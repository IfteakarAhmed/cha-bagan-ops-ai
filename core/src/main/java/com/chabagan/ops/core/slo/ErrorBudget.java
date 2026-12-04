package com.chabagan.ops.core.slo;

import com.chabagan.ops.core.slo.SliResult.Budget;
import java.time.Duration;
import java.util.Locale;

/**
 * Error budget by occurrences. The budget is the failures the objective permits over the budget window, assuming
 * traffic keeps the observed user-visible rate (Appendix C: 100 req/s, 99.9%, 30 days = 259,200 failures).
 * Consumption counts only the failures in the data; history before the data is unknown, not assumed.
 */
final class ErrorBudget {

    private ErrorBudget() {
    }

    static Budget occurrences(Indicator visible, Duration dataSpan, double objective, int windowDays) {
        double perSecond = dataSpan.isZero() ? 0.0 : (double) visible.total() / dataSpan.toSeconds();
        double windowRequests = perSecond * windowDays * 86_400.0;
        double allowed = (1.0 - objective) * windowRequests;
        double consumed = visible.errors();
        double fraction = allowed > 0 ? consumed / allowed : 0.0;
        String basis = String.format(Locale.US,
                "%,d user-visible requests in %,d s (%.1f req/s) assumed to continue for %d days; only failures inside the data count as consumed",
                visible.total(), dataSpan.toSeconds(), perSecond, windowDays);
        return new Budget(true, BudgetingMethod.OCCURRENCES.text(), objective, windowDays, allowed, consumed, fraction,
                Math.max(0.0, allowed - consumed), Math.max(0.0, 1.0 - fraction), fraction >= 1.0, basis);
    }

    static Budget unsupported(BudgetingMethod method, double objective, int windowDays) {
        return new Budget(false, method.text(), objective, windowDays, 0, 0, 0, 0, 0, false,
                "budgeting_method '" + method.text() + "' is not implemented; no budget or ladder was computed");
    }
}
