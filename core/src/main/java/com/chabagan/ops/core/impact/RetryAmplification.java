package com.chabagan.ops.core.impact;

import com.chabagan.ops.core.attribution.Signals;
import com.chabagan.ops.core.observe.MetricsQuery;
import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.slo.SliResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Retry amplification from the counters of the proxy, cross-checked against the request rows.
 * <pre>
 *   failed attempts          = user-visible failures + retries           (every failed request failed once, then retried)
 *   attempts per failed req  = failed attempts / user-visible failures
 *   failed-attempt rate      = failed attempts / attempts sent
 *   load amplification       = attempts sent / (attempts sent - retries)
 * </pre>
 * The error budget is charged on the user-visible failures only: the retried failed attempts are the same
 * user failure seen again and are never charged a second time.
 */
public record RetryAmplification(
        boolean available,
        String note,
        List<Counter> counters,
        long attemptsSent,
        long retries,
        long retriesSucceeded,
        long userVisibleFailures,
        long failedAttempts,
        double failedAttemptRate,
        double attemptsPerFailedRequest,
        double loadAmplification,
        List<String> formulas,
        RowsCheck rowsCheck,
        String budgetCharge) {

    /** A counter as read: its role, the metric name, the stored series it came from and its total. */
    public record Counter(String role, String name, List<String> seriesIds, double value) {
    }

    /** The same quantities from the request rows (all attempts). */
    public record RowsCheck(boolean comparable, boolean match, long attemptsSent, long failedAttempts, long retriedAttempts,
            String note) {
    }

    public static RetryAmplification unavailable(String note) {
        return new RetryAmplification(false, note, List.of(), 0, 0, 0, 0, 0, 0, 0, 0, List.of(), null, null);
    }

    public static RetryAmplification compute(String datasetId, ImpactConfig.Retry cfg, MetricsQuery metrics, SliResult sli,
            List<RequestObservation> serviceRows, Set<String> failureOutcomes) {
        if (cfg == null) {
            return unavailable("no retry counters are configured");
        }
        Counter attempts = counter(datasetId, "attempts sent", cfg.attempts(), metrics);
        Counter retries = counter(datasetId, "retries", cfg.retries(), metrics);
        if (attempts == null || retries == null) {
            return unavailable("retry counters not collected: " + (attempts == null ? cfg.attempts() : "")
                    + (attempts == null && retries == null ? ", " : "") + (retries == null ? cfg.retries() : ""));
        }
        Counter success = cfg.retrySuccess() == null ? null : counter(datasetId, "retries that succeeded", cfg.retrySuccess(), metrics);
        List<Counter> used = new ArrayList<>(List.of(attempts, retries));
        if (success != null) {
            used.add(success);
        }
        long sent = Math.round(attempts.value());
        long retried = Math.round(retries.value());
        long rescued = success == null ? 0 : Math.round(success.value());
        if (sent <= 0 || retried <= 0) {
            return new RetryAmplification(false, "no retries observed: " + cfg.retries() + " = " + retried, used, sent,
                    retried, rescued, 0, 0, 0, 0, 0, List.of(), null, null);
        }
        long visible = sli == null || sli.userVisible() == null ? rowsVisibleFailures(serviceRows, failureOutcomes)
                : sli.userVisible().errors();
        long failed = visible + retried;
        double perRequest = visible > 0 ? (double) failed / visible : 0;
        double rate = (double) failed / sent;
        double load = sent > retried ? (double) sent / (sent - retried) : 0;

        long rowAttempts = serviceRows.size();
        long rowFailed = serviceRows.stream().filter(r -> failureOutcomes.contains(r.outcome())).count();
        long rowRetried = serviceRows.stream().filter(r -> r.attemptNumber() > 1).count();
        RowsCheck check;
        if (rowAttempts == 0) {
            check = new RowsCheck(false, false, 0, 0, 0, "no request rows to compare with");
        } else {
            boolean match = rowAttempts == sent && rowFailed == failed && rowRetried == retried;
            check = new RowsCheck(true, match, rowAttempts, rowFailed, rowRetried, match
                    ? "request rows agree with the counters"
                    : String.format(Locale.US, "request rows differ: %,d attempts / %,d failed / %,d retried against counters %,d / %,d / %,d",
                            rowAttempts, rowFailed, rowRetried, sent, failed, retried));
        }
        List<String> formulas = List.of(
                String.format(Locale.US, "failed attempts = user-visible failures + retries = %,d + %,d = %,d", visible, retried, failed),
                String.format(Locale.US, "attempts per failed request = %,d / %,d = %.2f", failed, visible, perRequest),
                String.format(Locale.US, "failed-attempt rate = %,d / %,d = %.2f%%", failed, sent, rate * 100),
                String.format(Locale.US, "load amplification = %,d / (%,d - %,d) = %.3fx", sent, sent, retried, load));
        String charge = sli == null || sli.userVisible() == null ? null : String.format(Locale.US,
                "error budget charged on the user-visible failures only: %,d of %,d requests (%.2f%%)%s; the %,d retried failed "
                        + "attempts are the same failures seen again and are not charged",
                sli.userVisible().errors(), sli.userVisible().total(), sli.userVisible().errorRate() * 100,
                sli.budget() != null && sli.budget().supported() ? String.format(Locale.US, ", %.2f%% of the %d-day budget",
                        sli.budget().consumedFraction() * 100, sli.windowDays()) : "", retried);
        return new RetryAmplification(true, null, used, sent, retried, rescued, visible, failed, rate, perRequest, load,
                formulas, check, charge);
    }

    private static long rowsVisibleFailures(List<RequestObservation> rows, Set<String> failureOutcomes) {
        return rows.stream().filter(r -> r.attemptNumber() <= 1 && failureOutcomes.contains(r.outcome())).count();
    }

    private static Counter counter(String datasetId, String role, String name, MetricsQuery metrics) {
        if (name == null) {
            return null;
        }
        var totals = Signals.totals(metrics.samples(datasetId, name, null, null, Integer.MAX_VALUE, 0));
        if (totals.isEmpty()) {
            return null;
        }
        return new Counter(role, name, totals.stream().map(Signals.SeriesTotal::seriesId).toList(),
                totals.stream().mapToDouble(Signals.SeriesTotal::value).sum());
    }
}
