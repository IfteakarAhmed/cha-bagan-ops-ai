package com.chabagan.ops.core.impact;

import com.chabagan.ops.core.attribution.Attribution;
import com.chabagan.ops.core.slo.SliResult;
import com.chabagan.ops.core.slo.SliResult.AssumptionEval;
import com.chabagan.ops.core.slo.SliResult.FiredTier;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Severity from measured impact and burn, never from how many log lines or reports there were (no such count is an
 * input). Rules in order, the first that matches decides; all are shown:
 * <ol>
 *   <li>UNATTRIBUTED: the attribution was declined. The burn is still stated, never hidden.</li>
 *   <li>SEV-1: a fired ladder tier whose action is in {@code sev1_actions} (page), under the configured assumption.</li>
 *   <li>SEV-2: confined to a subset: a canary, one replica, one internal dependency, or one route.</li>
 *   <li>SEV-3: anything else: a ticket tier burning below the page threshold, or no measured burn.</li>
 * </ol>
 */
public final class SeverityPolicy {

    private SeverityPolicy() {
    }

    public static Severity decide(Attribution a, SliResult sli, BlastRadius radius, ImpactConfig.SeverityRules rules) {
        boolean hasLadder = sli != null && sli.ladder() != null;
        List<FiredTier> fired = hasLadder ? sli.ladder().decision().fired() : List.of();
        List<FiredTier> pages = fired.stream().filter(t -> rules.sev1Actions().contains(t.action())).toList();
        String burn = burn(sli);
        String firedText = fired.isEmpty() ? "no ladder tier fires" : "fired " + fired.stream().map(SeverityPolicy::tier)
                .collect(Collectors.joining("; "));
        String assumption = hasLadder ? assumption(sli) : "";

        List<Severity.Factor> factors = new ArrayList<>();
        boolean unattributed = !a.attributed();
        factors.add(new Severity.Factor("unattributed", unattributed, unattributed
                ? "attribution declined: " + a.summary() : "a cause was attributed: " + a.summary()));
        factors.add(new Severity.Factor("page_burn", !pages.isEmpty(), burn + "; " + firedText
                + (pages.isEmpty() ? "; no fired tier has an action in " + rules.sev1Actions() : "") + assumption));
        String confinement = confinement(radius, rules);
        factors.add(new Severity.Factor("confined_to_subset", confinement != null,
                confinement != null ? confinement : "not confined: " + radius.basis()));
        boolean ticketOnly = !fired.isEmpty() && pages.isEmpty();
        factors.add(new Severity.Factor("below_page", true, ticketOnly
                ? "burning above ticket threshold, below page threshold: " + burn + "; " + firedText
                : burn + "; " + firedText));

        if (unattributed) {
            String real = fired.isEmpty() ? "" : "; the burn is real" + (pages.isEmpty() ? " (ticket tiers only)" : " and page-worthy")
                    + " and is not downgraded: a human must review the evidence";
            return new Severity(Severity.UNATTRIBUTED, "attribution declined, so no cause is named (" + a.summary() + "). "
                    + burn + "; " + firedText + real + assumption, factors);
        }
        if (!pages.isEmpty()) {
            return new Severity(Severity.SEV1, burn + "; " + firedText + ": a page tier fires" + assumption, factors);
        }
        if (confinement != null) {
            return new Severity(Severity.SEV2, confinement + "; " + burn + "; " + firedText, factors);
        }
        if (ticketOnly) {
            return new Severity(Severity.SEV3, "burning above ticket threshold, below page threshold: " + burn + "; "
                    + firedText + assumption, factors);
        }
        return new Severity(Severity.SEV3, "a cause is attributed but no ladder tier fires and nothing is confined to a "
                + "subset: " + burn + "; " + firedText, factors);
    }

    private static String confinement(BlastRadius r, ImpactConfig.SeverityRules rules) {
        switch (r.scope()) {
            case BlastRadius.CANARY_SUBSET:
                return "degradation confined to a canary subset (" + r.basis() + ")";
            case BlastRadius.SINGLE_INSTANCE:
                return "degradation confined to one replica " + r.instances()
                        + (r.services().isEmpty() || r.services().get(0).limit() == null ? ""
                                : " (" + r.services().get(0).limit() + ")");
            case BlastRadius.INTERNAL_DEPENDENCY:
                return "degradation confined to an internal dependency off the edge path " + r.serviceIds();
            default:
                break;
        }
        long failures = r.routes().stream().mapToLong(BlastRadius.AffectedRoute::errors).sum();
        if (failures >= Math.max(1, rules.routeMinFailures()) && r.routes().size() + r.healthyRoutes().size() > 1) {
            BlastRadius.AffectedRoute top = r.routes().get(0);
            double share = (double) top.errors() / failures;
            if (share >= rules.routeMinShare()) {
                return String.format(Locale.US, "degradation confined to one route %s (%.0f%% of the user-visible failures)",
                        top.route(), share * 100);
            }
        }
        return null;
    }

    private static String burn(SliResult sli) {
        if (sli == null || sli.userVisible() == null) {
            return "no SLO or no data for the service: no user-visible burn was computed";
        }
        var v = sli.userVisible();
        return String.format(Locale.US, "user-visible burn %.1fx (%,d of %,d requests failed, %.3f%%) against a %.3f%% objective",
                v.burnRate(), v.errors(), v.total(), v.errorRate() * 100, sli.objective() * 100);
    }

    private static String tier(FiredTier t) {
        return String.format(Locale.US, "%s tier %d (needs %.1fx, long %.1fx on %s, short %.1fx on %s)", t.action(), t.tier(),
                t.factor(), t.longBurn(), t.longWindow(), t.shortBurn(), t.shortWindow());
    }

    /** The assumption that decided, and what the other one would have said, so neither is hidden. */
    private static String assumption(SliResult sli) {
        var d = sli.ladder().decision();
        boolean extrapolate = "extrapolate".equals(d.assumptionUsed());
        AssumptionEval other = extrapolate ? sli.ladder().cleanPrior() : sli.ladder().extrapolate();
        String otherText = other.firingTiers().isEmpty()
                ? "no tier would fire" + (other.tiers().isEmpty() ? "" : String.format(Locale.US,
                        " (tier %d needs %.1fx, long window %.1fx, short %.1fx)", other.tiers().get(0).tier(),
                        other.tiers().get(0).factor(), other.tiers().get(0).longBurn(), other.tiers().get(0).shortBurn()))
                : "tiers " + other.firingTiers() + " would fire";
        return ". Decided under long_window_assumption " + d.assumptionUsed() + "; under " + other.assumption() + ": " + otherText;
    }
}
