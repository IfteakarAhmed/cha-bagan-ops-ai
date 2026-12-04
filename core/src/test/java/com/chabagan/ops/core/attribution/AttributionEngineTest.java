package com.chabagan.ops.core.attribution;

import static com.chabagan.ops.core.attribution.Fakes.NOW;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.chabagan.ops.core.attribution.Attribution.Missing;
import com.chabagan.ops.core.attribution.Attribution.RuledOut;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** R2 engine on small synthetic datasets: invented names, no database, no fixtures. */
class AttributionEngineTest {

    private static final String CLUSTER = "outbound|80||store-db.ns.svc.cluster.local";

    /** A caller "front" overflowing the pool of upstream "store-db", with one older and one fresh commit. */
    private static Fakes overflow() {
        Fakes f = new Fakes().service("front", true).service("store-db", true);
        f.metric("M1", "pending_overflow", 500, "cluster", CLUSTER);
        f.metric("M2", "cx_overflow", 600, "cluster", CLUSTER);
        f.metric("M3", "flagged_total", 500, "response_flags", "UO", "response_code", "503", "reporter", "source",
                "source_workload", "front", "destination_service", "store-db");
        f.metric("M4", "ready", 4, "deployment", "store-db");
        f.log("L1", "t1", "front", "warn", "{\"msg\":\"overflow\"}", "response_flags", "UO", "upstream_cluster", CLUSTER,
                "reporter", "source");
        f.span("S1", "t1", "root", null, "front", "SERVER", "ERROR", "http.response.status_code", 503);
        f.span("S2", "t1", "cli", "root", "front", "CLIENT", "ERROR", "http.response.status_code", 503,
                "server.address", "store-db", "response_flags", "UO");
        f.span("S3", "t2", "srv", null, "store-db", "SERVER", "OK", "http.response.status_code", 200);
        f.revision("R-old", "Rule", "store-db", "pool.max", "50", "100", "aaa", NOW.minus(Duration.ofDays(5)), null);
        f.revision("R-new1", "Rule", "store-db", "pool.max", "100", "10", "bbb", NOW.minus(Duration.ofMinutes(20)),
                NOW.minus(Duration.ofMinutes(15)));
        f.revision("R-new2", "Rule", "store-db", "pool.pending", "1000", "5", "bbb", NOW.minus(Duration.ofMinutes(20)),
                NOW.minus(Duration.ofMinutes(15)));
        return f;
    }

    @Test
    void attributesBothFieldsOfOneCommitAndRulesOutTheOlderRevision() {
        Attribution a = overflow().run();
        assertEquals(Attribution.ATTRIBUTED, a.status(), a.summary());
        assertEquals(Attribution.CONFIG_CHANGE, a.causeKind());
        assertEquals("overflow", a.failureMode());
        assertEquals("pool", a.mechanism().id());
        assertEquals("pending_overflow", a.mechanism().distinguishingMetric().name());
        assertEquals("cx_overflow", a.mechanism().earlySignal().name());
        assertEquals("Rule/store-db", a.object().ref());
        assertEquals("store-db", a.object().appliesTo());
        assertTrue(a.object().scopedBy().startsWith("data:"), a.object().scopedBy());
        assertEquals(Set.of("pool.max", "pool.pending"),
                a.fields().stream().map(Attribution.FieldChange::field).collect(Collectors.toSet()));
        assertEquals("bbb", a.changeEvent().commitSha());
        assertEquals("synced_at", a.changeEvent().effectiveBasis());
        assertNotNull(a.changeEvent().committedAt());
        assertNotNull(a.changeEvent().syncedAt());
        assertTrue(a.ruledOut().stream().anyMatch(r -> "R-old".equals(r.recordId()) && r.reason().contains("superseded")));
        assertTrue(a.ruledOut().stream().anyMatch(r -> r.candidate().equals("store-db is down")));
        assertTrue(a.notTheCause().stream().anyMatch(n -> n.entity().equals("front")));
        assertFalse(a.evidence().metrics().isEmpty());
        assertFalse(a.evidence().logs().isEmpty());
        assertFalse(a.evidence().spans().isEmpty());
        assertEquals("front", a.symptomService());
    }

    @Test
    void missingSpanDeclinesAndNamesIt() {
        Fakes f = overflow();
        f.spans.clear();
        Attribution a = f.run();
        assertEquals(Attribution.DECLINED, a.status());
        assertNull(a.causeKind());
        assertTrue(a.missingEvidence().stream().anyMatch(m -> m.kind().equals("span")), a.summary());
        assertNotNull(a.reviewQuestion());
    }

    @Test
    void statsNotCollectedDeclines() {
        Fakes f = overflow();
        f.samples.removeIf(s -> s.name().endsWith("_overflow"));
        Attribution a = f.run();
        assertEquals(Attribution.DECLINED, a.status());
        assertTrue(a.missingEvidence().stream().map(Missing::what).anyMatch(w -> w.contains("pending_overflow")));
        assertTrue(a.missingEvidence().stream().map(Missing::what).anyMatch(w -> w.contains("active_overflow")));
    }

    @Test
    void twoCommitsAreAmbiguous() {
        Fakes f = overflow();
        f.revision("R-other", "Rule", "store-db", "pool.h2", "1", "2", "ccc", NOW.minus(Duration.ofMinutes(10)), null);
        f.revision("R-other2", "Rule", "store-db", "pool.pending", "5", "4", "ddd", NOW.minus(Duration.ofMinutes(5)), null);
        Attribution a = f.run();
        assertEquals(Attribution.DECLINED, a.status());
        // pool.pending of bbb is superseded by ddd; pool.max of bbb is still live: two commits remain
        assertTrue(a.reviewQuestion().contains("bbb") && a.reviewQuestion().contains("ddd"), a.reviewQuestion());
        assertTrue(a.ruledOut().stream().anyMatch(r -> "R-other".equals(r.recordId()) && r.reason().contains("governs h2")));
    }

    @Test
    void similarNameIsNeverMatched() {
        Fakes f = overflow();
        f.revisions.clear();
        f.revision("R-near", "Rule", "store-db-cache", "pool.max", "100", "10", "eee", NOW.minus(Duration.ofMinutes(20)), null);
        Attribution a = f.run();
        assertEquals(Attribution.DECLINED, a.status());
        assertTrue(a.reviewQuestion().contains("does not tie"), a.reviewQuestion());
    }

    @Test
    void changeOutsideLookbackOrAfterNowIsNotTheCause() {
        Fakes f = overflow();
        f.revisions.clear();
        f.revision("R-late", "Rule", "store-db", "pool.max", "100", "10", "fff", NOW.plusSeconds(60), null);
        f.revision("R-early", "Rule", "store-db", "pool.pending", "100", "10", "ggg", NOW.minus(Duration.ofDays(3)), null);
        Attribution a = f.run();
        assertEquals(Attribution.DECLINED, a.status());
        Map<String, String> why = a.ruledOut().stream().filter(r -> r.recordId() != null)
                .collect(Collectors.toMap(RuledOut::recordId, RuledOut::reason));
        assertTrue(why.get("R-late").contains("after the decision time"));
        assertTrue(why.get("R-early").contains("lookback"));
    }

    @Test
    void reporterScopeNeedsTheDataOrAnOverride() {
        Fakes f = new Fakes().service("edge", true);
        f.metric("M1", "rate_limited", 900, "workload", "edge");
        f.log("L1", "t1", "edge", "warn", "{}", "response_flags", "RL", "reporter", "destination");
        f.span("S1", "t1", "s", null, "edge", "SERVER", "ERROR", "http.response.status_code", 429, "response_flags", "RL");
        f.revision("R1", "Filter", "edge-limiter", "bucket.tokens", "100", "10", "hhh", NOW.minus(Duration.ofHours(1)), null);
        Attribution without = f.run();
        assertEquals(Attribution.DECLINED, without.status());
        assertTrue(without.reviewQuestion().contains("Does it configure edge"), without.reviewQuestion());

        f.appliesTo.put("Filter/edge-limiter", "edge");
        Attribution with = f.run();
        assertEquals(Attribution.ATTRIBUTED, with.status(), with.summary());
        assertEquals("Filter/edge-limiter", with.object().ref());
        assertTrue(with.object().scopedBy().startsWith("directory override"));
    }

    @Test
    void retryAmplifierIsNotTheCause() {
        Fakes f = new Fakes().service("front", true).service("store-db", true);
        f.metric("M1", "rq_retry", 200, "cluster", CLUSTER);
        f.log("L1", "t1", "front", "warn", "{}", "response_flags", "URX", "reporter", "source");
        f.span("S1", "t1", "cli", null, "front", "CLIENT", "ERROR", "http.response.status_code", 503,
                "server.address", "store-db", "response_flags", "URX");
        f.span("S2", "t1", "srv", "cli", "store-db", "SERVER", "ERROR", "http.response.status_code", 503);
        f.revision("R1", "Route", "front-to-store", "retries.attempts", "0", "2", "iii", NOW.minus(Duration.ofHours(2)), null);
        Attribution a = f.run();
        assertEquals(Attribution.DECLINED, a.status());
        assertEquals("upstream_5xx", a.failureMode());
        assertTrue(a.ruledOut().stream().anyMatch(r -> "R1".equals(r.recordId()) && r.reason().startsWith("amplifier")));
        assertTrue(a.reviewQuestion().contains("store-db"), a.reviewQuestion());
    }

    @Test
    void canaryRouteNotTheService() {
        Fakes f = new Fakes().service("front", true).service("store-db", true);
        f.rows(900, 2, false).rows(0, 98, true);
        f.facts.put("canaries", List.of(Map.of("route", "Route/front-to-store", "subset", "canary")));
        f.metric("M1", "errors_total", 98, "subset", "canary");
        f.log("L1", "t1", "front", "error", "{\"subset\":\"canary\",\"upstream\":\"store-db\"}", "reporter", "source");
        f.span("S1", "t1", "cli", null, "front", "CLIENT", "ERROR", "http.response.status_code", 503,
                "server.address", "store-db", "subset", "canary");
        f.revision("R1", "Rule", "store-db-canary", "subsets.v", "1", "2", "jjj", NOW.minus(Duration.ofMinutes(30)), null);
        Attribution a = f.run();
        assertEquals(Attribution.ATTRIBUTED, a.status(), a.summary());
        assertEquals(Attribution.CANARY_ROUTE, a.causeKind());
        assertEquals("Route/front-to-store", a.object().ref());
        assertEquals("canary", a.object().subset());
        assertTrue(a.notTheCause().stream().anyMatch(n -> n.entity().equals("front")));
        assertEquals("R1", a.correlatedChanges().get(0).revisionId());
    }

    @Test
    void onePodIsAWorkloadInstance() {
        Fakes f = new Fakes().service("front", true);
        f.metric("M1", "pod_ready", 0, "pod", "front-abc");
        f.metric("M2", "ready", 3, "deployment", "front");
        f.metric("M3", "desired", 4, "deployment", "front");
        f.log("L1", null, "front", "error", "{\"pod\":\"front-abc\",\"reason\":\"CrashLoopBackOff\"}", "reporter", "source");
        f.span("S1", "t1", "s", null, "front", "SERVER", "ERROR", "http.response.status_code", 503,
                "k8s.pod.name", "front-abc", "response_flags", "UC");
        Attribution a = f.run();
        assertEquals(Attribution.ATTRIBUTED, a.status(), a.summary());
        assertEquals(Attribution.WORKLOAD_INSTANCE, a.causeKind());
        assertEquals("front-abc", a.object().name());
        assertEquals("front", a.object().appliesTo());
        assertTrue(a.notTheCause().stream().anyMatch(n -> n.entity().equals("front") && n.reason().contains("3 of 4")));
    }

    @Test
    void offEdgeCauseIsNotUserVisible() {
        Fakes f = overflow();
        f.services.clear();
        f.service("front", true).service("store-db", false);
        Attribution a = f.run();
        assertEquals(Attribution.ATTRIBUTED, a.status());
        assertFalse(a.object().userVisible());
    }

    @Test
    void unknownUpstreamIsNeverMapped() {
        Fakes f = overflow();
        f.services.clear();
        f.service("front", true).service("store-db-cache", true);
        Attribution a = f.run();
        assertEquals(Attribution.DECLINED, a.status());
        assertTrue(a.reviewQuestion().contains("not a known service"), a.reviewQuestion());
    }

    /** The stats are not collected at all; one failing flag at the source and one live change on one mechanism. */
    private static Fakes statsNotCollected() {
        Fakes f = overflow().withFallback();
        f.samples.removeIf(s -> s.name().endsWith("_overflow"));
        return f;
    }

    @Test
    void uncollectedStatsAreACaveatWhenOneMechanismIsLeft() {
        Attribution a = statsNotCollected().run();
        assertEquals(Attribution.ATTRIBUTED, a.status(), a.summary());
        assertEquals("pool", a.mechanism().id());
        assertEquals("bbb", a.changeEvent().commitSha());
        assertEquals(Set.of("pool.max", "pool.pending"),
                a.fields().stream().map(Attribution.FieldChange::field).collect(Collectors.toSet()));
        assertTrue(a.missingEvidence().stream().allMatch(m -> m.kind().equals("stats")), a.missingEvidence().toString());
        assertTrue(a.missingEvidence().stream().map(Missing::what).anyMatch(w -> w.contains("pending_overflow")));
        assertTrue(a.notes().stream().anyMatch(n -> n.contains("inferred")));
        assertTrue(a.ruledOut().stream().anyMatch(r -> r.candidate().equals("h2")
                && r.reason().startsWith("same failure mode, not supported")), a.ruledOut().toString());
    }

    @Test
    void fallbackStandsInForMissingLogAndMetricOnlyWhenTheGateWouldFail() {
        Fakes f = statsNotCollected();
        f.samples.clear();
        f.logs.clear();
        f.metric("M9", "errors_total", 500, "service", "front");
        f.log("L9", null, "ctl", "info", "{\"resource\":\"Rule/store-db\"}");
        f.log("L8", null, "ctl", "info", "{\"resource\":\"Rule/other\"}");
        Attribution a = f.run();
        assertEquals(Attribution.ATTRIBUTED, a.status(), a.summary());
        assertEquals(List.of("M9"), a.evidence().metrics().stream().map(Attribution.EvidenceRef::id).toList());
        assertEquals(List.of("L9"), a.evidence().logs().stream().map(Attribution.EvidenceRef::id).toList());
        assertFalse(a.evidence().spans().isEmpty());
    }

    @Test
    void fallbackStillNeedsAMetricLogAndSpan() {
        Fakes f = statsNotCollected();
        f.samples.clear();
        f.logs.clear();
        Attribution a = f.run();
        assertEquals(Attribution.DECLINED, a.status());
        assertTrue(a.missingEvidence().stream().map(Missing::kind).collect(Collectors.toSet()).containsAll(Set.of("metric", "log")));
    }

    @Test
    void aStatCollectedAtZeroIsNotMissingAndTheFallbackDoesNotApply() {
        Fakes f = overflow().withFallback();
        f.samples.removeIf(s -> s.name().endsWith("_overflow"));
        f.metric("M1", "pending_overflow", 0, "cluster", CLUSTER);
        Attribution a = f.run();
        assertEquals(Attribution.DECLINED, a.status(), a.summary());
    }

    @Test
    void fallbackDoesNotChooseBetweenTwoMechanismsWithLiveChanges() {
        Fakes f = statsNotCollected();
        f.revision("R-h2", "Rule", "store-db", "pool.h2", "10", "1", "bbb", NOW.minus(Duration.ofMinutes(20)),
                NOW.minus(Duration.ofMinutes(15)));
        Attribution a = f.run();
        assertEquals(Attribution.DECLINED, a.status(), a.summary());
        assertTrue(a.missingEvidence().stream().anyMatch(m -> m.kind().equals("stats")));
    }

    @Test
    void fallbackNeedsTheFlagAtTheSourceReporter() {
        Fakes f = statsNotCollected();
        f.samples.clear();
        f.logs.clear();
        f.spans.removeIf(s -> s.spanKind().equals("CLIENT"));
        f.span("S4", "t1", "srv", "root", "store-db", "SERVER", "ERROR", "http.response.status_code", 503,
                "response_flags", "UO");
        f.metric("M9", "errors_total", 500, "service", "front");
        Attribution a = f.run();
        assertEquals(Attribution.DECLINED, a.status(), a.summary());
    }
}
