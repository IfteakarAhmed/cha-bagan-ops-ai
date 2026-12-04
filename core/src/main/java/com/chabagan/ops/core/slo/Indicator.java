package com.chabagan.ops.core.slo;

/** A population with its failures: error rate, indicator (1 - error rate) and burn rate against an objective. */
public record Indicator(long errors, long total, double errorRate, double sli, double burnRate) {

    /** An empty population has error rate 0: there is nothing to burn the budget with. */
    public static Indicator of(long errors, long total, double objective) {
        double rate = total <= 0 ? 0.0 : (double) errors / total;
        return new Indicator(errors, total, rate, 1.0 - rate, burnRate(rate, objective));
    }

    /** Burn rate = observed error rate / the error rate the objective permits (1 - objective). */
    public static double burnRate(double errorRate, double objective) {
        return errorRate / (1.0 - objective);
    }
}
