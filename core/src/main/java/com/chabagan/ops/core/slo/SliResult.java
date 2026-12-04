package com.chabagan.ops.core.slo;

import java.util.List;

/**
 * Everything R1 computes for one service, as plain data. It is also the {@code indicator_computed} event payload,
 * so the history alone says which rules removed what, what the indicator would be without each, and which
 * long-window assumption drove the decision.
 */
public record SliResult(
        String service,
        double objective,
        int windowDays,
        String budgetingMethod,
        long windowSeconds,
        /** "requests" or "metrics": the path the headline numbers and decision come from. */
        String primaryPath,
        Indicator userVisible,
        PathResult requests,
        PathResult metrics,
        CrossCheck crossCheck,
        Budget budget,
        LadderResult ladder,
        List<String> notes) {

    /** One computation path (request rows or metric series). */
    public record PathResult(
            String path,
            boolean available,
            String note,
            Indicator raw,
            List<RuleResult> rules,
            long removedTotal,
            Indicator userVisible,
            List<String> absentSeries) {
    }

    /**
     * What one exclusion did. {@code applied} false means the rule is disabled: {@code removed} is then what it
     * would remove, and {@code withoutRule} equals the current indicator.
     */
    public record RuleResult(
            String rule,
            boolean applied,
            String description,
            long removed,
            long removedErrors,
            String explanation,
            Indicator withoutRule) {
    }

    public record Discrepancy(String field, long requests, long metrics) {
    }

    /** Row path against metric path. A mismatch is reported, never hidden. */
    public record CrossCheck(boolean comparable, boolean match, String note, List<Discrepancy> discrepancies) {
    }

    public record Budget(
            boolean supported,
            String method,
            double objective,
            int windowDays,
            double allowedFailures,
            double consumedFailures,
            double consumedFraction,
            double remainingFailures,
            double remainingFraction,
            boolean exhausted,
            String basis) {
    }

    public record TierEval(int tier, String longWindow, String shortWindow, double factor, String action,
            double longBurn, double shortBurn, boolean longExceeds, boolean shortExceeds, boolean fires) {
    }

    public record AssumptionEval(String assumption, String meaning, List<TierEval> tiers, List<Integer> firingTiers) {
    }

    /** The one window the data really covers, as a single-window alert would see it. */
    public record SingleWindow(String window, double errorRate, double burnRate, List<Integer> tiersExceeded,
            String note) {
    }

    /** One tier that fired: both windows reached the factor. {@code action} is the tier's configured action. */
    public record FiredTier(int tier, String action, double factor, String longWindow, String shortWindow,
            double longBurn, double shortBurn) {
    }

    /**
     * {@code action} is the action of the most urgent fired tier; {@code fired} lists every fired tier with its own
     * action, so a ticket tier that fires beside a page tier (or alone) is never hidden.
     */
    public record Decision(String assumptionUsed, boolean fires, List<Integer> firingTiers, String action,
            String explanation, List<FiredTier> fired) {
    }

    /** Both assumptions are always computed; {@code decision} follows the configured one. */
    public record LadderResult(AssumptionEval extrapolate, AssumptionEval cleanPrior, SingleWindow singleWindow,
            Decision decision) {
    }
}
