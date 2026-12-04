package com.chabagan.ops.core.attribution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.chabagan.ops.core.attribution.FailureClassifier.Classification;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Response flag x reporter x status, read per trace. */
class FailureClassifierTest {

    private static Classification classify(Fakes f) {
        return new FailureClassifier(Fakes.config()).classify(f.logs, f.spans, f.samples);
    }

    @Test
    void flagAnywhereInTraceDecidesItsMode() {
        Fakes f = new Fakes();
        f.span("S1", "t1", "root", null, "edge", "SERVER", "ERROR", "http.response.status_code", 503);
        f.span("S2", "t1", "cli", "root", "front", "CLIENT", "ERROR", "http.response.status_code", 503,
                "response_flags", "UO", "server.address", "store-db");
        Classification c = classify(f);
        assertEquals(1, c.modes().get("overflow").groups().size());
        assertTrue(c.unclassified().isEmpty());
        assertEquals(List.of("store-db"), List.copyOf(c.modes().get("overflow").upstreams()));
    }

    @Test
    void noFlagAtBothReportersIsAGenuineUpstreamError() {
        Fakes f = new Fakes();
        f.span("S1", "t1", "cli", null, "front", "CLIENT", "ERROR", "http.response.status_code", 503, "response_flags", "-");
        f.span("S2", "t1", "srv", "cli", "store-db", "SERVER", "ERROR", "http.response.status_code", 503);
        Classification c = classify(f);
        assertEquals(1, c.modes().get("upstream_5xx").groups().size());
        assertTrue(c.modes().get("upstream_5xx").upstreams().contains("store-db"));
    }

    @Test
    void oneSidedUnflaggedErrorStaysUnclassified() {
        Fakes f = new Fakes();
        f.span("S1", "t1", "srv", null, "edge", "SERVER", "ERROR", "http.response.status_code", 503);
        assertEquals(1, classify(f).unclassified().size());
    }

    @Test
    void statusMustMatchTheRow() {
        Fakes f = new Fakes();
        // RL is listed for 429 only: a 503 carrying RL is not shedding
        f.span("S1", "t1", "s", null, "edge", "SERVER", "ERROR", "http.response.status_code", 503, "response_flags", "RL");
        assertTrue(classify(f).modes().get("shed").groups().isEmpty());
    }

    @Test
    void amplifierKeepsTheFailureItAmplifies() {
        Fakes f = new Fakes();
        f.span("S1", "t1", "cli", null, "front", "CLIENT", "ERROR", "http.response.status_code", 503, "response_flags", "URX");
        f.span("S2", "t1", "srv", "cli", "store-db", "SERVER", "ERROR", "http.response.status_code", 503);
        var g = classify(f).modes().get("retried_out").groups().get(0);
        assertEquals("upstream_5xx", g.underlyingMode());
    }

    @Test
    void messageHintStandsForAMissingFlag() {
        Fakes f = new Fakes();
        f.log("L1", "t1", "front", "warn", "{\"msg\":\"... reset reason: overflow\",\"upstream\":\"store-db\",\"code\":503}");
        var sig = classify(f).modes().get("overflow").groups().get(0).signals().get(0);
        assertTrue(sig.flagDerived());
        assertEquals(503, sig.status());
        assertEquals("store-db", sig.upstream());
    }

    @Test
    void flaggedSeriesAreWeighted() {
        Fakes f = new Fakes();
        f.metric("M1", "flagged_total", 40, "response_flags", "UO", "response_code", "503", "reporter", "source",
                "destination_service", "store-db", "source_workload", "front");
        var t = classify(f).modes().get("overflow");
        assertEquals(40.0, t.seriesTotal());
        assertTrue(t.reporters().contains("front"));
    }

    @Test
    void envoyClusterNameReducesToItsHost() {
        assertEquals("store-db", Signals.host("outbound|8080||store-db.ns.svc.cluster.local"));
        assertEquals("store-db", Signals.host("store-db"));
        assertEquals("store-db", Signals.host("store-db:8080"));
    }
}
