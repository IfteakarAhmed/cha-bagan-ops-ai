package com.chabagan.ops.core.slo;

import com.chabagan.ops.core.slo.SliResult.AssumptionEval;
import com.chabagan.ops.core.slo.SliResult.Decision;
import com.chabagan.ops.core.slo.SliResult.FiredTier;
import com.chabagan.ops.core.slo.SliResult.LadderResult;
import com.chabagan.ops.core.slo.SliResult.SingleWindow;
import com.chabagan.ops.core.slo.SliResult.TierEval;
import com.chabagan.ops.core.slo.SloConfig.LadderTier;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The multi-window multi-burn-rate ladder. A tier fires only when the burn over its long window AND over its short
 * window both reach its factor. The data covers one span (5 minutes in the fixtures); a window longer than that is
 * valued by the {@link LongWindowAssumption}. Both assumptions are always evaluated; the configured one decides.
 */
final class BurnLadder {

    private BurnLadder() {
    }

    static LadderResult evaluate(Indicator visible, Duration dataSpan, double objective, List<LadderTier> tiers,
            LongWindowAssumption configured) {
        List<LadderTier> ordered = tiers.stream().sorted(Comparator.comparingInt(LadderTier::tier)).toList();
        AssumptionEval extrapolate = assume(LongWindowAssumption.EXTRAPOLATE, visible, dataSpan, objective, ordered);
        AssumptionEval cleanPrior = assume(LongWindowAssumption.CLEAN_PRIOR, visible, dataSpan, objective, ordered);
        AssumptionEval used = configured == LongWindowAssumption.EXTRAPOLATE ? extrapolate : cleanPrior;

        List<Integer> exceeded = ordered.stream().filter(t -> visible.burnRate() >= t.factor()).map(LadderTier::tier).toList();
        SingleWindow single = new SingleWindow(text(dataSpan), visible.errorRate(), visible.burnRate(), exceeded,
                "the one window the data covers, on its own: a single-window alert would act on these tiers, ignoring the AND");
        return new LadderResult(extrapolate, cleanPrior, single, decide(used, configured, ordered));
    }

    private static AssumptionEval assume(LongWindowAssumption a, Indicator visible, Duration span, double objective,
            List<LadderTier> tiers) {
        List<TierEval> out = new ArrayList<>();
        List<Integer> firing = new ArrayList<>();
        for (LadderTier t : tiers) {
            double longBurn = Indicator.burnRate(rate(a, visible, span, t.longWindow()), objective);
            double shortBurn = Indicator.burnRate(rate(a, visible, span, t.shortWindow()), objective);
            boolean longOk = longBurn >= t.factor();
            boolean shortOk = shortBurn >= t.factor();
            boolean fires = longOk && shortOk;
            if (fires) {
                firing.add(t.tier());
            }
            out.add(new TierEval(t.tier(), t.longText(), t.shortText(), t.factor(), t.action(), longBurn, shortBurn,
                    longOk, shortOk, fires));
        }
        return new AssumptionEval(a.text(), a.meaning(), List.copyOf(out), List.copyOf(firing));
    }

    /** Error rate over a window of the given length under an assumption. */
    private static double rate(LongWindowAssumption a, Indicator visible, Duration span, Duration window) {
        if (window.compareTo(span) <= 0 || a == LongWindowAssumption.EXTRAPOLATE) {
            return visible.errorRate();
        }
        if (visible.total() == 0 || span.isZero()) {
            return 0.0;
        }
        double requestsInWindow = visible.total() * ((double) window.toSeconds() / span.toSeconds());
        return visible.errors() / requestsInWindow;
    }

    private static Decision decide(AssumptionEval used, LongWindowAssumption configured, List<LadderTier> tiers) {
        List<Integer> firing = used.firingTiers();
        if (!firing.isEmpty()) {
            LadderTier first = tiers.stream().filter(t -> t.tier() == firing.get(0)).findFirst().orElseThrow();
            List<FiredTier> fired = new ArrayList<>();
            StringBuilder each = new StringBuilder();
            for (TierEval e : used.tiers()) {
                if (e.fires()) {
                    fired.add(new FiredTier(e.tier(), e.action(), e.factor(), e.longWindow(), e.shortWindow(), e.longBurn(),
                            e.shortBurn()));
                    each.append(each.length() == 0 ? "" : "; ").append(String.format(Locale.US,
                            "tier %d (%s) needs %.1fx, observed %.1fx on %s and %.1fx on %s", e.tier(), e.action(),
                            e.factor(), e.longBurn(), e.longWindow(), e.shortBurn(), e.shortWindow()));
                }
            }
            String why = String.format(Locale.US, "tier%s %s fire%s under %s (%s): long and short window both reach the factor; most urgent tier %d (%s) needs %.1fx. Fired: %s",
                    firing.size() == 1 ? "" : "s", firing, firing.size() == 1 ? "s" : "", configured.text(),
                    configured.meaning(), first.tier(), first.action(), first.factor(), each);
            return new Decision(configured.text(), true, firing, first.action(), why, List.copyOf(fired));
        }
        TierEval t1 = used.tiers().isEmpty() ? null : used.tiers().get(0);
        String why = t1 == null ? "no ladder tiers configured" : String.format(Locale.US,
                "no tier fires under %s (%s): tier %d needs %.1fx on %s and %s, observed %.1fx and %.1fx",
                configured.text(), configured.meaning(), t1.tier(), t1.factor(), t1.longWindow(), t1.shortWindow(),
                t1.longBurn(), t1.shortBurn());
        return new Decision(configured.text(), false, List.of(), "none", why, List.of());
    }

    static String text(Duration d) {
        long s = d.toSeconds();
        if (s % 86_400 == 0 && s > 0) {
            return s / 86_400 + "d";
        }
        if (s % 3_600 == 0 && s > 0) {
            return s / 3_600 + "h";
        }
        if (s % 60 == 0 && s > 0) {
            return s / 60 + "m";
        }
        return s + "s";
    }
}
