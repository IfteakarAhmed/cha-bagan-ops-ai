package com.chabagan.ops.core.slo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.chabagan.ops.core.observe.MetricKind;
import com.chabagan.ops.core.observe.MetricSample;
import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.slo.SloConfig.ExclusionRule;
import com.chabagan.ops.core.slo.SloConfig.LadderTier;
import com.chabagan.ops.core.slo.SloConfig.MetricSelector;
import com.chabagan.ops.core.slo.SloConfig.SeriesSelector;
import com.chabagan.ops.core.slo.SloConfig.ServiceSlo;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The R1 engine on small synthetic populations: no database, no fixtures. */
class SliCalculatorTest {

    private static final Instant T = Instant.parse("2026-12-02T20:00:00Z");
    private static final Duration SPAN = Duration.ofMinutes(5);

    private static RequestObservation row(boolean error, boolean canary, boolean mesh, int attempt) {
        return new RequestObservation("r", T, "/charge", "payments-api", error ? "error" : "success", attempt, canary,
                mesh, 10, Set.of());
    }

    private static List<RequestObservation> rows(int plainOk, int plainErr, int canaryErr, int meshErr, int retryErr) {
        List<RequestObservation> out = new ArrayList<>();
        for (int i = 0; i < plainOk; i++) out.add(row(false, false, false, 1));
        for (int i = 0; i < plainErr; i++) out.add(row(true, false, false, 1));
        for (int i = 0; i < canaryErr; i++) out.add(row(true, true, false, 1));
        for (int i = 0; i < meshErr; i++) out.add(row(true, false, true, 1));
        for (int i = 0; i < retryErr; i++) out.add(row(true, false, false, 2));
        return out;
    }

    private static MetricSample m(String name, Map<String, String> labels, double v) {
        return new MetricSample(name + labels, name, labels, MetricKind.WINDOW_TOTAL, T, T.plus(SPAN), v, Set.of());
    }

    private static List<ExclusionRule> rules(boolean canaryOn) {
        Map<String, String> edge = Map.of("service", "payments-api", "source", "gateway-edge");
        return List.of(
                new ExclusionRule("canary-route", canaryOn, Map.of("is_canary", true), "rollout = canary",
                        new MetricSelector(new SeriesSelector("http_requests_total", Map.of("rollout", "canary")),
                                new SeriesSelector("http_requests_errors_total", Map.of("rollout", "canary")), null, false)),
                new ExclusionRule("mesh-local-rate-limit", true, Map.of("mesh_rejected", true), null,
                        new MetricSelector(new SeriesSelector("envoy_http_local_rate_limited", Map.of()), null, null, false)),
                new ExclusionRule("retried-attempt", true, Map.of("attempt_number_gt", 1), null,
                        new MetricSelector(new SeriesSelector("envoy_cluster_upstream_rq_retry", Map.of()), null,
                                new SeriesSelector("envoy_cluster_upstream_rq_retry_success", Map.of()), true)));
    }

    private static List<LadderTier> ladder() {
        return List.of(tier(1, "1h", "5m", 14.4), tier(2, "6h", "30m", 6), tier(3, "1d", "2h", 3), tier(4, "3d", "6h", 1));
    }

    private static LadderTier tier(int n, String l, String s, double f) {
        return new LadderTier(n, l, s, Durations.parse(l), Durations.parse(s), f, "page");
    }

    private static SloConfig config(double objective, LongWindowAssumption a, boolean canaryOn, List<LadderTier> ladder) {
        Map<String, ServiceSlo> services = new LinkedHashMap<>();
        services.put("payments-api", new ServiceSlo("payments-api", true, "gateway-edge", objective, 30,
                BudgetingMethod.OCCURRENCES, "http_requests_total", "http_requests_errors_total", Set.of("error")));
        return new SloConfig(services, rules(canaryOn), ladder, a);
    }

    /** Scenario-A shaped: 30,000 requests, 4,260 failures, no exclusion matches anything. */
    private static List<RequestObservation> scenarioA() {
        return rows(25_740, 4_260, 0, 0, 0);
    }

    private static List<MetricSample> metricsA() {
        Map<String, String> edge = Map.of("service", "payments-api", "source", "gateway-edge");
        return List.of(m("http_requests_total", edge, 30_000), m("http_requests_errors_total", edge, 4_260));
    }

    @Test
    void burnRateIsErrorRateOverTheRateTheObjectivePermits() {
        SliResult r = SliCalculator.compute(config(0.999, LongWindowAssumption.EXTRAPOLATE, true, ladder()),
                "payments-api", SPAN, scenarioA(), metricsA());
        assertEquals(0.142, r.userVisible().errorRate(), 1e-9);
        assertEquals(142.0, r.userVisible().burnRate(), 1e-6);
        assertTrue(r.crossCheck().match(), r.crossCheck().note());
    }

    @Test
    void budgetMatchesAppendixC() {
        SliResult r = SliCalculator.compute(config(0.999, LongWindowAssumption.EXTRAPOLATE, true, ladder()),
                "payments-api", SPAN, scenarioA(), metricsA());
        assertEquals(259_200.0, r.budget().allowedFailures(), 1e-6);
        assertEquals(4_260.0 / 259_200.0, r.budget().consumedFraction(), 1e-9);   // 1.64 %
        assertEquals(1.0 - 4_260.0 / 259_200.0, r.budget().remainingFraction(), 1e-9);
    }

    @Test
    void bothAssumptionsAreAlwaysComputedAndTheConfiguredOneDecides() {
        SliResult ext = SliCalculator.compute(config(0.999, LongWindowAssumption.EXTRAPOLATE, true, ladder()),
                "payments-api", SPAN, scenarioA(), metricsA());
        SliResult clean = SliCalculator.compute(config(0.999, LongWindowAssumption.CLEAN_PRIOR, true, ladder()),
                "payments-api", SPAN, scenarioA(), metricsA());
        for (SliResult r : List.of(ext, clean)) {
            assertEquals(List.of(1, 2, 3, 4), r.ladder().extrapolate().firingTiers());
            assertEquals(List.of(), r.ladder().cleanPrior().firingTiers());
            assertEquals(142.0, r.ladder().singleWindow().burnRate(), 1e-6);
            assertEquals(List.of(1, 2, 3, 4), r.ladder().singleWindow().tiersExceeded());
        }
        // Erratum 5: a clean prior 55 minutes gives 11.8x over the hour, below 14.4x.
        assertEquals(11.83, clean.ladder().cleanPrior().tiers().get(0).longBurn(), 0.01);
        assertEquals("extrapolate", ext.ladder().decision().assumptionUsed());
        assertTrue(ext.ladder().decision().fires());
        assertEquals("clean_prior", clean.ladder().decision().assumptionUsed());
        assertFalse(clean.ladder().decision().fires());
    }

    @Test
    void aTierNeedsTheLongAndTheShortWindowTogether() {
        // clean_prior: 1h burn 11.83x, 5m burn 142x. Factor 10 -> both exceed. Factor 12 -> only the short one does.
        List<LadderTier> tiers = List.of(tier(1, "1h", "5m", 10), tier(2, "1h", "5m", 12));
        SliResult r = SliCalculator.compute(config(0.999, LongWindowAssumption.CLEAN_PRIOR, true, tiers),
                "payments-api", SPAN, scenarioA(), metricsA());
        assertEquals(List.of(1), r.ladder().cleanPrior().firingTiers());
        var t2 = r.ladder().cleanPrior().tiers().get(1);
        assertFalse(t2.longExceeds());
        assertTrue(t2.shortExceeds());
        assertFalse(t2.fires());
    }

    @Test
    void loweringTheObjectiveRecomputesBurnAndTiers() {
        SliResult strict = SliCalculator.compute(config(0.999, LongWindowAssumption.EXTRAPOLATE, true, ladder()),
                "payments-api", SPAN, scenarioA(), metricsA());
        SliResult loose = SliCalculator.compute(config(0.99, LongWindowAssumption.EXTRAPOLATE, true, ladder()),
                "payments-api", SPAN, scenarioA(), metricsA());
        assertEquals(142.0, strict.userVisible().burnRate(), 1e-6);
        assertEquals(14.2, loose.userVisible().burnRate(), 1e-6);
        assertEquals(List.of(1, 2, 3, 4), strict.ladder().decision().firingTiers());
        assertEquals(List.of(2, 3, 4), loose.ladder().decision().firingTiers());   // 14.2x < 14.4x: tier 1 drops out
        assertEquals(10 * strict.budget().allowedFailures(), loose.budget().allowedFailures(), 1e-6);
    }

    @Test
    void everyExclusionShowsWhatItRemovedAndTheIndicatorWithoutIt() {
        // 100 ok + 10 plain errors + 40 canary errors + 50 mesh errors + 20 retried errors.
        List<RequestObservation> data = rows(100, 10, 40, 50, 20);
        Map<String, String> edge = Map.of("service", "payments-api", "source", "gateway-edge");
        List<MetricSample> metrics = List.of(
                m("http_requests_total", edge, 200), m("http_requests_errors_total", edge, 100),
                m("http_requests_total", Map.of("service", "payments-api", "source", "gateway-edge", "rollout", "canary"), 40),
                m("http_requests_errors_total", Map.of("service", "payments-api", "source", "gateway-edge", "rollout", "canary"), 40),
                m("envoy_http_local_rate_limited", Map.of("workload", "gateway-edge"), 50),
                m("envoy_cluster_upstream_rq_retry", Map.of("workload", "payments-api"), 20),
                m("envoy_cluster_upstream_rq_retry_success", Map.of("workload", "payments-api"), 0));
        SliResult r = SliCalculator.compute(config(0.999, LongWindowAssumption.EXTRAPOLATE, true, ladder()),
                "payments-api", SPAN, data, metrics);

        var canary = r.requests().rules().get(0);
        assertEquals(40, canary.removed());
        assertEquals("removed 40 requests: rollout = canary", canary.explanation());
        assertEquals(110, r.userVisible().total());                // 220 - 40 - 50 - 20
        assertEquals(10, r.userVisible().errors());
        // Without the canary rule the 40 canary errors come back.
        assertEquals(50, canary.withoutRule().errors());
        assertEquals(150, canary.withoutRule().total());
        assertEquals(110 + 50, r.requests().rules().get(1).withoutRule().total());
        assertTrue(r.crossCheck().match(), r.crossCheck().discrepancies().toString());
    }

    @Test
    void aDisabledRuleDoesNotRemoveAnythingButStillReportsWhatItWould() {
        SliResult r = SliCalculator.compute(config(0.999, LongWindowAssumption.EXTRAPOLATE, false, ladder()),
                "payments-api", SPAN, rows(100, 10, 40, 0, 0), List.of());
        var canary = r.requests().rules().get(0);
        assertFalse(canary.applied());
        assertEquals(40, canary.removed());
        assertEquals(150, r.userVisible().total());
        assertEquals(canary.withoutRule(), r.userVisible());
    }

    @Test
    void aMismatchBetweenThePathsIsReportedNotHidden() {
        Map<String, String> edge = Map.of("service", "payments-api", "source", "gateway-edge");
        List<MetricSample> off = List.of(m("http_requests_total", edge, 30_000), m("http_requests_errors_total", edge, 4_000));
        SliResult r = SliCalculator.compute(config(0.999, LongWindowAssumption.EXTRAPOLATE, true, ladder()),
                "payments-api", SPAN, scenarioA(), off);
        assertTrue(r.crossCheck().comparable());
        assertFalse(r.crossCheck().match());
        assertTrue(r.crossCheck().discrepancies().stream().anyMatch(d -> d.field().equals("user_visible_errors")
                && d.requests() == 4_260 && d.metrics() == 4_000));
        assertTrue(r.notes().stream().anyMatch(n -> n.startsWith("PATHS DISAGREE")));
    }

    @Test
    void noRowsFallsBackToMetricsAndSaysSo() {
        SliResult r = SliCalculator.compute(config(0.999, LongWindowAssumption.EXTRAPOLATE, true, ladder()),
                "payments-api", SPAN, List.of(), metricsA());
        assertEquals("metrics", r.primaryPath());
        assertEquals(4_260, r.userVisible().errors());
        assertFalse(r.crossCheck().comparable());
    }

    @Test
    void timeslicesIsReportedAsNotImplementedNeverQuietlyUsedAsOccurrences() {
        Map<String, ServiceSlo> s = Map.of("payments-api", new ServiceSlo("payments-api", true, "gateway-edge", 0.999, 30,
                BudgetingMethod.TIMESLICES, "http_requests_total", "http_requests_errors_total", Set.of("error")));
        SloConfig c = new SloConfig(s, rules(true), ladder(), LongWindowAssumption.EXTRAPOLATE);
        SliResult r = SliCalculator.compute(c, "payments-api", SPAN, scenarioA(), metricsA());
        assertFalse(r.budget().supported());
        assertEquals(null, r.ladder());
    }

    @Test
    void anUnknownMatchKeyIsAConfigurationError() {
        ExclusionRule bad = new ExclusionRule("x", true, Map.of("colour", "blue"), null, null);
        assertThrows(IllegalArgumentException.class, () -> ExclusionFactory.create(bad));
        assertThrows(IllegalArgumentException.class, () -> Durations.parse("soon"));
    }
}
