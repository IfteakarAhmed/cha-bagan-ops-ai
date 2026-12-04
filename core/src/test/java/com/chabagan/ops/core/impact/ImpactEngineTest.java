package com.chabagan.ops.core.impact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.chabagan.ops.core.attribution.Attribution;
import com.chabagan.ops.core.attribution.Attribution.CauseObject;
import com.chabagan.ops.core.observe.MetricKind;
import com.chabagan.ops.core.observe.MetricSample;
import com.chabagan.ops.core.observe.MetricsQuery;
import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.observe.ScenarioContext;
import com.chabagan.ops.core.observe.ServiceInfo;
import com.chabagan.ops.core.slo.BudgetingMethod;
import com.chabagan.ops.core.slo.Durations;
import com.chabagan.ops.core.slo.LongWindowAssumption;
import com.chabagan.ops.core.slo.SliCalculator;
import com.chabagan.ops.core.slo.SliResult;
import com.chabagan.ops.core.slo.SloConfig;
import com.chabagan.ops.core.slo.SloConfig.ExclusionRule;
import com.chabagan.ops.core.slo.SloConfig.LadderTier;
import com.chabagan.ops.core.slo.SloConfig.ServiceSlo;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** R3 on small synthetic incidents: invented names, no database, no fixtures. */
class ImpactEngineTest implements MetricsQuery {

    private static final Instant T = Instant.parse("2030-01-01T10:00:00Z");
    private static final Duration SPAN = Duration.ofMinutes(5);
    private static final List<Object> PATH = List.of("edge", "front", List.of("store", "auth", "rates"));

    private final List<RequestObservation> rows = new ArrayList<>();
    private final List<MetricSample> samples = new ArrayList<>();

    @Override
    public List<MetricSample> samples(String datasetId, String name, Instant from, Instant to, int limit, int offset) {
        return samples.stream().filter(s -> name == null || s.name().equals(name)).toList();
    }

    @Override
    public List<RequestObservation> requests(String datasetId, Instant from, Instant to, int limit, int offset) {
        return rows;
    }

    // ------------------------------------------------------------------------------------------------ builders

    private void rows(String route, int ok, int failing, int attempt) {
        for (int i = 0; i < ok; i++) {
            rows.add(new RequestObservation("r", T, route, "front", "success", attempt, false, false, 5, Set.of()));
        }
        for (int i = 0; i < failing; i++) {
            rows.add(new RequestObservation("r", T, route, "front", "error", attempt, false, false, 5, Set.of()));
        }
    }

    private void metric(String name, double v, String... labels) {
        Map<String, String> l = new LinkedHashMap<>();
        for (int i = 0; i + 1 < labels.length; i += 2) {
            l.put(labels[i], labels[i + 1]);
        }
        samples.add(new MetricSample(name + l, name, l, MetricKind.WINDOW_TOTAL, T, T.plus(SPAN), v, Set.of()));
    }

    private static SloConfig slo(String ticketFrom) {
        Map<String, ServiceSlo> services = new LinkedHashMap<>();
        services.put("front", new ServiceSlo("front", true, "edge", 0.999, 30, BudgetingMethod.OCCURRENCES,
                "reqs", "errs", Set.of("error")));
        List<LadderTier> ladder = List.of(tier(1, "1h", "5m", 14.4, "page"), tier(2, "6h", "30m", 6, "page"),
                tier(3, "1d", "2h", 3, ticketFrom), tier(4, "3d", "6h", 1, ticketFrom));
        ExclusionRule retried = new ExclusionRule("retried", true, Map.of("attempt_number_gt", 1), "retried attempt",
                new SloConfig.MetricSelector(new SloConfig.SeriesSelector("retries", Map.of()), null, null, true));
        return new SloConfig(services, List.of(retried), ladder, LongWindowAssumption.EXTRAPOLATE);
    }

    private static LadderTier tier(int n, String l, String s, double f, String action) {
        return new LadderTier(n, l, s, Durations.parse(l), Durations.parse(s), f, action);
    }

    private static List<ServiceInfo> directory() {
        return List.of(new ServiceInfo("edge", "edge", "t", true, true), new ServiceInfo("front", "front", "t", true, true),
                new ServiceInfo("store", "store", "t", true, true), new ServiceInfo("auth", "auth", "t", true, true),
                new ServiceInfo("rates", "rates", "t", true, true), new ServiceInfo("store-cache", "store-cache", "t", false, true),
                new ServiceInfo("mailer", "mailer", "t", false, true));
    }

    private ScenarioContext context(Map<String, Object> facts) {
        return new ScenarioContext("ds", "x.json", null, null, null, T, T.plus(SPAN), null, null, directory(), PATH, null, facts);
    }

    private SliResult sli(SloConfig cfg, List<MetricSample> metricSamples) {
        List<RequestObservation> front = rows.stream().filter(r -> "front".equals(r.service())).toList();
        return SliCalculator.compute(cfg, "front", SPAN, front, metricSamples);
    }

    private static CauseObject object(String kind, String name, String appliesTo, boolean userVisible) {
        return new CauseObject(kind, name, null, appliesTo, "data", userVisible, userVisible, true);
    }

    private static Attribution config(String appliesTo, boolean userVisible) {
        return attribution(Attribution.ATTRIBUTED, Attribution.CONFIG_CHANGE, object("Rule", appliesTo, appliesTo, userVisible),
                List.of(appliesTo));
    }

    private static Attribution attribution(String status, String kind, CauseObject o, List<String> failing) {
        return new Attribution("ds", status, Attribution.GENERATED, kind, "front", "mode", "mode", null, o, List.of(), null,
                Attribution.Evidence.empty(), List.of(), List.of(), List.of(), List.of(), null,
                Attribution.ATTRIBUTED.equals(status) ? "a cause" : "declined: nothing", List.of(), T, T, List.of(), failing);
    }

    private Impact assess(Attribution a, SloConfig cfg, Map<String, Object> facts, ImpactConfig impact) {
        List<MetricSample> edge = List.of();
        return new ImpactEngine(impact, this).assess(context(facts), a, cfg, sli(cfg, edge), "front");
    }

    private Impact assess(Attribution a, SloConfig cfg) {
        return assess(a, cfg, Map.of(), ImpactConfig.defaults());
    }

    /** 10,000 requests, the given number failing, spread over three routes in proportion to their traffic. */
    private void burn(int failing) {
        rows("/a", 6_000 - failing * 6 / 10, failing * 6 / 10, 1);
        rows("/b", 3_000 - failing * 3 / 10, failing * 3 / 10, 1);
        rows("/c", 1_000 - failing / 10, failing / 10, 1);
    }

    // ------------------------------------------------------------------------------------------------- blast radius

    @Test
    void radiusIsTheFailingServiceAndItsCallersAlongTheCallPath() {
        burn(500);
        Impact i = assess(config("store", true), slo("page"));
        BlastRadius r = i.blastRadius();
        assertEquals(List.of("store", "front", "edge"), r.serviceIds());
        assertEquals("origin", r.services().get(0).role());
        assertEquals("edge -> front -> store", r.services().get(2).via());
        assertEquals(BlastRadius.SERVICE_WIDE, r.scope());
    }

    @Test
    void siblingsDependenciesAndNearNamesAreNeverInTheRadius() {
        burn(500);
        BlastRadius r = assess(config("store", true), slo("page")).blastRadius();
        for (String s : List.of("auth", "rates", "store-cache", "mailer")) {
            assertFalse(r.serviceIds().contains(s), s);
            assertTrue(r.notAffected().stream().anyMatch(n -> n.service().equals(s)), s);
        }
        assertTrue(r.notAffected().stream().filter(n -> n.service().equals("auth")).findFirst().orElseThrow().reason()
                .startsWith("sibling branch"));
        assertTrue(r.notAffected().stream().filter(n -> n.service().equals("store-cache")).findFirst().orElseThrow().reason()
                .contains("no call path"));
        BlastRadius mid = assess(config("front", true), slo("page")).blastRadius();
        assertEquals(List.of("front", "edge"), mid.serviceIds());
        assertTrue(mid.notAffected().stream().filter(n -> n.service().equals("store")).findFirst().orElseThrow().reason()
                .startsWith("called by front"));
    }

    @Test
    void anObjectOffTheEdgePathIsAnInternalDependencyWithNoAssumedCallers() {
        burn(5);
        Impact i = assess(config("mailer", false), slo("page"));
        assertEquals(BlastRadius.INTERNAL_DEPENDENCY, i.blastRadius().scope());
        assertEquals(List.of("mailer"), i.blastRadius().serviceIds());
        assertTrue(i.blastRadius().notes().get(0).contains("not in the dependency graph"));
        assertEquals(Severity.SEV2, i.severity().level());
    }

    @Test
    void routesCarryTheirUserVisibleCountAndRate() {
        burn(500);
        BlastRadius r = assess(config("store", true), slo("page")).blastRadius();
        assertEquals(10_000, r.userVisible().requests());
        assertEquals(500, r.userVisible().errors());
        assertEquals(0.05, r.userVisible().errorRate(), 1e-9);
        assertEquals(3, r.routes().size());
        assertEquals("/a", r.routes().get(0).route());
        assertEquals(300, r.routes().get(0).errors());
    }

    @Test
    void aCrashedReplicaIsTheRadiusAndTheServiceIsNot() {
        burn(4);
        Attribution pod = attribution(Attribution.ATTRIBUTED, Attribution.WORKLOAD_INSTANCE,
                new CauseObject("Pod", "front-x1", null, "front", "data", true, true, true), List.of("front"));
        metric("ready", 5, "deployment", "front");
        metric("desired", 6, "deployment", "front");
        ImpactConfig cfg = new ImpactConfig(null, new ImpactConfig.Replicas("pods", "deployment", "ready", "desired"),
                ImpactConfig.defaults().severity());
        Impact i = assess(pod, slo("page"), Map.of("pods", Map.of("front", List.of("front-x1", "front-x2"))), cfg);
        assertEquals(BlastRadius.SINGLE_INSTANCE, i.blastRadius().scope());
        assertEquals(List.of("front-x1"), i.blastRadius().instances());
        assertEquals(List.of("front"), i.blastRadius().serviceIds());
        assertEquals("replica front-x1: 1 of 6; 5 of 6 ready", i.blastRadius().services().get(0).limit());
        assertTrue(i.blastRadius().notAffected().stream().anyMatch(n -> n.service().equals("edge")));
        assertEquals(Severity.SEV2, i.severity().level());
        assertTrue(i.severity().reason().contains("front-x1"));
    }

    // ----------------------------------------------------------------------------------------------------- severity

    @Test
    void aFiredPageTierIsSev1AndTheReasonShowsEveryFiredTierAndTheOtherAssumption() {
        burn(500);
        Severity s = assess(config("store", true), slo("ticket")).severity();
        assertEquals(Severity.SEV1, s.level());
        assertTrue(s.reason().contains("page tier 1"), s.reason());
        assertTrue(s.reason().contains("page tier 2"), s.reason());
        assertTrue(s.reason().contains("ticket tier 3"), s.reason());
        assertTrue(s.reason().contains("ticket tier 4"), s.reason());
        assertTrue(s.reason().contains("extrapolate"), s.reason());
        assertTrue(s.reason().contains("clean_prior"), s.reason());
        assertEquals(4, s.factors().size());
    }

    @Test
    void onlyTicketTiersFiringIsSev3BurningAboveTicketBelowPage() {
        burn(50); // 0.5% = 5x: tiers 3 and 4 (3x, 1x) fire, tier 1 and 2 (14.4x, 6x) do not
        Severity s = assess(config("store", true), slo("ticket")).severity();
        assertEquals(Severity.SEV3, s.level());
        assertTrue(s.reason().startsWith("burning above ticket threshold, below page threshold"), s.reason());
        assertTrue(s.reason().contains("ticket tier 3"), s.reason());
        assertTrue(s.reason().contains("ticket tier 4"), s.reason());
        assertFalse(s.reason().contains("page tier"), s.reason());
    }

    @Test
    void theSameBurnPagesWhenTheTiersAreConfiguredToPage() {
        burn(50);
        assertEquals(Severity.SEV1, assess(config("store", true), slo("page")).severity().level());
    }

    @Test
    void noBurnAndNoConfinementIsSev3() {
        burn(5);
        Severity s = assess(config("store", true), slo("ticket")).severity();
        assertEquals(Severity.SEV3, s.level());
        assertTrue(s.reason().contains("no ladder tier fires"), s.reason());
    }

    @Test
    void aDeclinedAttributionIsUnattributedAndTheRealBurnIsStillStated() {
        burn(500);
        Attribution declined = attribution(Attribution.DECLINED, null, null, List.of("store"));
        Impact i = assess(declined, slo("ticket"));
        assertEquals(Severity.UNATTRIBUTED, i.severity().level());
        assertTrue(i.severity().reason().contains("the burn is real and page-worthy and is not downgraded"), i.severity().reason());
        assertTrue(i.severity().reason().contains("page tier 1"), i.severity().reason());
        assertEquals(BlastRadius.UNATTRIBUTED_OBSERVED, i.blastRadius().scope());
        assertEquals(List.of("store", "front", "edge"), i.blastRadius().serviceIds());
    }

    @Test
    void failuresOnOneRouteAreSev2WhenNoPageTierFires() {
        rows("/a", 5_000 - 9, 9, 1);
        rows("/b", 5_000, 0, 1);
        rows("/c", 0, 0, 1);
        Impact i = assess(config("store", true), slo("ticket"));
        assertEquals(Severity.SEV2, i.severity().level());
        assertTrue(i.severity().reason().contains("one route /a"), i.severity().reason());
    }

    @Test
    void logsAndReportsAreNotInputs() {
        // The policy takes an attribution, an indicator and a radius: nothing counts log lines or reports, so a flood
        // of them cannot move the severity. Same inputs, same answer.
        burn(5);
        Severity a = assess(config("store", true), slo("ticket")).severity();
        Severity b = assess(config("store", true), slo("ticket")).severity();
        assertEquals(a, b);
        assertNotNull(a.reason());
    }

    // --------------------------------------------------------------------------------------------- retry amplification

    @Test
    void retryAmplificationComesFromTheCountersAndAgreesWithTheRows() {
        // 30,000 requests; 1,200 fail after 2 retries each: 3,600 failed attempts of 32,400 sent, 2,400 of them retries
        rows("/a", 28_800, 0, 1);
        rows("/a", 0, 1_200, 1);
        rows("/a", 0, 2_400, 2);
        metric("sent", 32_400, "workload", "front");
        metric("retried", 2_400, "workload", "front");
        metric("rescued", 0, "workload", "front");
        metric("reqs", 30_000, "service", "front", "source", "edge");
        metric("errs", 1_200, "service", "front", "source", "edge");
        ImpactConfig cfg = new ImpactConfig(new ImpactConfig.Retry("sent", "retried", "rescued"), null,
                ImpactConfig.defaults().severity());
        SloConfig slo = slo("ticket");
        List<MetricSample> edge = samples;
        Impact i = new ImpactEngine(cfg, this).assess(context(Map.of()), attribution(Attribution.DECLINED, null, null, List.of("store")),
                slo, sli(slo, edge), "front");
        RetryAmplification r = i.retry();
        assertTrue(r.available(), r.note());
        assertEquals(3.0, r.attemptsPerFailedRequest(), 1e-9);
        assertEquals(3_600.0 / 32_400, r.failedAttemptRate(), 1e-9);
        assertEquals(1.08, r.loadAmplification(), 1e-9);
        assertEquals(1_200, r.userVisibleFailures());
        assertEquals(3_600, r.failedAttempts());
        assertEquals(3, r.counters().size());
        assertTrue(r.rowsCheck().match(), r.rowsCheck().note());
        assertTrue(r.budgetCharge().contains("1,200 of 30,000"), r.budgetCharge());
        assertTrue(r.budgetCharge().contains("2,400 retried failed attempts"), r.budgetCharge());
        assertEquals(1_200, i.errorRates().userVisible().errors());
        assertEquals(3_600, i.errorRates().internal().errors());
    }

    @Test
    void withoutRetryCountersThereIsNoAmplificationAndItSaysWhy() {
        burn(5);
        ImpactConfig cfg = new ImpactConfig(new ImpactConfig.Retry("sent", "retried", null), null, ImpactConfig.defaults().severity());
        Impact i = new ImpactEngine(cfg, this).assess(context(Map.of()), config("store", true), slo("page"), sli(slo("page"), List.of()), "front");
        assertFalse(i.retry().available());
        assertTrue(i.retry().note().contains("not collected"), i.retry().note());
    }
}
