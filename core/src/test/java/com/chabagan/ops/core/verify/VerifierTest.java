package com.chabagan.ops.core.verify;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.slo.BudgetingMethod;
import com.chabagan.ops.core.slo.LongWindowAssumption;
import com.chabagan.ops.core.slo.SloConfig;
import com.chabagan.ops.core.slo.SloConfig.ServiceSlo;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class VerifierTest {

    private static final Instant T0 = Instant.parse("2026-12-03T02:00:00Z");
    private static final VerificationPolicy POLICY = new VerificationPolicy(1.0, 30, "remediation_attempt", 1, true, true,
            Map.of("roll_back", 0.0002));

    private static SloConfig cfg() {
        var slo = new ServiceSlo("svc", true, "gateway-edge", 0.999, 30, BudgetingMethod.OCCURRENCES, "http_requests_total",
                "http_requests_errors_total", Set.of("error"));
        return new SloConfig(Map.of("svc", slo), List.of(), List.of(), LongWindowAssumption.EXTRAPOLATE);
    }

    @Test
    void noDataAfterTheChangeIsInsufficientNotRecovered() {
        var r = Verifier.verify(cfg(), "svc", T0.plusSeconds(300), T0.plusSeconds(300), List.of(), null, false, "roll_back", POLICY);
        assertEquals(VerificationResult.Status.INSUFFICIENT_DATA, r.status());
    }

    @Test
    void simulatedSourceIsLabelledAndNeedsTheCauseRemoved() {
        var ok = Verifier.verify(cfg(), "svc", T0.plusSeconds(300), T0.plusSeconds(300), List.of(), null, true, "roll_back", POLICY);
        assertEquals(VerificationResult.Status.RECOVERED, ok.status());
        assertEquals("simulated", ok.method());
        var notRemoved = Verifier.verify(cfg(), "svc", T0.plusSeconds(300), T0.plusSeconds(300), List.of(), null, false, "roll_back", POLICY);
        assertEquals(VerificationResult.Status.INSUFFICIENT_DATA, notRemoved.status());
    }

    @Test
    void measuredDataWinsAndAPersistingSymptomIsNotARecovery() {
        List<RequestObservation> rows = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            rows.add(new RequestObservation("R" + i, T0.plusSeconds(120 + i), "/x", "svc", "error", 1, false, false, 1, Set.of()));
        }
        var r = Verifier.verify(cfg(), "svc", T0.plusSeconds(120), T0.plusSeconds(300), rows, null, true, "roll_back", POLICY);
        assertEquals(VerificationResult.Status.NOT_RECOVERED, r.status());
        assertEquals("measured", r.method());
        assertEquals(true, r.causeRemoved());
        assertEquals(false, r.symptomResolved());
    }
}
