package com.chabagan.ops.core.slo;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The R1 configuration as plain data. Nothing in here is a constant of the engine: it all comes from slo.yaml. */
public record SloConfig(
        Map<String, ServiceSlo> services,
        List<ExclusionRule> exclusions,
        List<LadderTier> ladder,
        LongWindowAssumption longWindowAssumption) {

    /** One service's objective. Metric names say where its edge counters live; failure outcomes what counts as failed. */
    public record ServiceSlo(String service, boolean edgePath, String measuredAt, double objective, int windowDays,
            BudgetingMethod budgetingMethod, String requestsMetric, String errorsMetric, Set<String> failureOutcomes) {

        public ServiceSlo {
            if (!(objective > 0.0 && objective < 1.0)) {
                throw new IllegalArgumentException("objective must be between 0 and 1 (exclusive), got " + objective);
            }
            if (windowDays <= 0) {
                throw new IllegalArgumentException("window_days must be positive, got " + windowDays);
            }
        }
    }

    /** A series selector: metric name plus labels the series must carry. */
    public record SeriesSelector(String name, Map<String, String> labels) {
    }

    /**
     * Where the metric path finds what a rule removes. {@code errors} counts the failures among the removed
     * requests; if absent, {@code successes} is subtracted from the requests; if both are absent every removed
     * request was a failure. {@code outsideEdge}: the removed requests are not in the edge counters at all (retried
     * attempts), so they are added back to form the raw population.
     */
    public record MetricSelector(SeriesSelector requests, SeriesSelector errors, SeriesSelector successes,
            boolean outsideEdge) {
    }

    /** One exclusion rule. {@code match} is the row-level condition; {@code metrics} may be null. */
    public record ExclusionRule(String id, boolean enabled, Map<String, Object> match, String description,
            MetricSelector metrics) {
    }

    /** One ladder tier: a burn is acted on only when the long AND the short window exceed {@code factor}. */
    public record LadderTier(int tier, String longText, String shortText, Duration longWindow, Duration shortWindow,
            double factor, String action) {
    }

    public SloConfig {
        services = Map.copyOf(services);
        exclusions = List.copyOf(exclusions);
        ladder = List.copyOf(ladder);
    }

    public SloConfig withService(ServiceSlo replacement) {
        Map<String, ServiceSlo> m = new LinkedHashMap<>(services);
        m.put(replacement.service(), replacement);
        return new SloConfig(m, exclusions, ladder, longWindowAssumption);
    }

    public SloConfig withExclusionEnabled(String id, boolean enabled) {
        List<ExclusionRule> out = new ArrayList<>();
        for (ExclusionRule r : exclusions) {
            out.add(r.id().equals(id) ? new ExclusionRule(r.id(), enabled, r.match(), r.description(), r.metrics()) : r);
        }
        return new SloConfig(services, out, ladder, longWindowAssumption);
    }

    public SloConfig withLongWindowAssumption(LongWindowAssumption a) {
        return new SloConfig(services, exclusions, ladder, a);
    }
}
