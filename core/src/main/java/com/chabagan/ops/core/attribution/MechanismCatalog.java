package com.chabagan.ops.core.attribution;

import com.chabagan.ops.core.attribution.AttributionConfig.Mechanism;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Mechanism -> candidate fields and distinguishing metrics, from the configuration. Inside one failure mode the
 * mechanism is chosen by its distinguishing metric only: collected and above zero. When the stats a mechanism needs
 * are not collected the catalog says so instead of guessing.
 */
public final class MechanismCatalog {

    /** One distinguishing metric as observed: {@code collected == false} means no series of that name exists. */
    public record Observed(String metric, boolean collected, double total, List<Signals.SeriesTotal> series) {
    }

    /**
     * The outcome of choosing a mechanism for a mode. {@code mechanism} is null when none could be chosen; then
     * {@code problem} says why and {@code missingStats} lists metrics that were not collected.
     */
    public record Selection(String mode, Mechanism mechanism, List<Mechanism> candidates, Map<String, Observed> observed,
            String problem, List<String> missingStats) {
    }

    private final AttributionConfig cfg;

    public MechanismCatalog(AttributionConfig cfg) {
        this.cfg = cfg;
    }

    public List<Mechanism> forMode(String mode) {
        return cfg.mechanisms().stream().filter(m -> m.failureMode().equals(mode)).toList();
    }

    public List<Mechanism> all() {
        return cfg.mechanisms();
    }

    /** Observed totals of one metric, by name. */
    public static Observed observe(String metric, Function<String, List<Signals.SeriesTotal>> series) {
        if (metric == null) {
            return new Observed(null, false, 0, List.of());
        }
        List<Signals.SeriesTotal> s = series.apply(metric);
        return new Observed(metric, !s.isEmpty(), s.stream().mapToDouble(Signals.SeriesTotal::value).sum(), s);
    }

    public Selection select(String mode, Function<String, List<Signals.SeriesTotal>> series) {
        List<Mechanism> mechs = forMode(mode);
        Map<String, Observed> observed = new LinkedHashMap<>();
        if (mechs.isEmpty()) {
            return new Selection(mode, null, mechs, observed,
                    "no mechanism in the catalog maps to failure mode '" + mode + "': no configuration field governs it",
                    List.of());
        }
        List<Mechanism> positive = new ArrayList<>();
        List<String> notCollected = new ArrayList<>();
        for (Mechanism m : mechs) {
            Observed o = observe(m.distinguishingMetric(), series);
            observed.put(m.id(), o);
            if (!o.collected()) {
                notCollected.add(m.distinguishingMetric());
            } else if (o.total() > 0) {
                positive.add(m);
            }
        }
        if (positive.size() == 1) {
            return new Selection(mode, positive.get(0), mechs, observed, null, List.of());
        }
        if (positive.size() > 1) {
            return new Selection(mode, null, mechs, observed, "several mechanisms of '" + mode
                    + "' show their distinguishing metric above zero: " + positive.stream().map(Mechanism::id).toList(),
                    List.of());
        }
        if (!notCollected.isEmpty()) {
            return new Selection(mode, null, mechs, observed, "the mesh stats that tell the mechanisms of '" + mode
                    + "' apart are not collected: " + notCollected + " (evidence unavailable)", notCollected);
        }
        return new Selection(mode, null, mechs, observed, "the distinguishing metrics of '" + mode
                + "' are collected but all zero", List.of());
    }
}
