package com.chabagan.ops.core.slo;

import com.chabagan.ops.core.observe.MetricSample;
import com.chabagan.ops.core.slo.SliResult.PathResult;
import com.chabagan.ops.core.slo.SliResult.RuleResult;
import com.chabagan.ops.core.slo.SloConfig.ExclusionRule;
import com.chabagan.ops.core.slo.SloConfig.SeriesSelector;
import com.chabagan.ops.core.slo.SloConfig.ServiceSlo;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The indicator from metric series alone, independent of the request rows. The edge counters give the
 * population; each rule's selector says how many requests (and how many failures among them) it removes.
 * Series are scoped to the service by their {@code service} and {@code source} labels where they carry them.
 * Rules are subtracted independently, so rules that overlap on the same request show up as a cross-check mismatch.
 */
final class MetricPath {

    private MetricPath() {
    }

    /** A selector's sum, and whether any series matched at all. */
    private record Sum(double value, boolean found) {
    }

    static PathResult compute(ServiceSlo slo, List<ExclusionRule> rules, List<MetricSample> samples) {
        List<String> absent = new ArrayList<>();
        Sum edgeTotal = edge(slo, slo.requestsMetric(), samples);
        Sum edgeErrors = edge(slo, slo.errorsMetric(), samples);
        if (!edgeTotal.found()) {
            return new PathResult("metrics", false, "no '" + slo.requestsMetric() + "' series for service '"
                    + slo.service() + "' at " + slo.measuredAt(), null, List.of(), 0, null, List.of());
        }
        if (!edgeErrors.found()) {
            absent.add(slo.errorsMetric());
        }
        for (ExclusionRule r : rules) {
            if (r.metrics() == null || r.metrics().requests() == null) {
                return new PathResult("metrics", false, "exclusion '" + r.id() + "' has no metric selector",
                        null, List.of(), 0, null, List.of());
            }
        }

        long[] removed = new long[rules.size()];
        long[] removedErrors = new long[rules.size()];
        long rawTotal = Math.round(edgeTotal.value());
        long rawErrors = Math.round(edgeErrors.value());
        for (int i = 0; i < rules.size(); i++) {
            var sel = rules.get(i).metrics();
            Sum req = sum(slo, sel.requests(), samples);
            if (!req.found()) {
                absent.add(rules.get(i).id() + ": " + sel.requests().name());
            }
            removed[i] = Math.round(req.value());
            if (sel.errors() != null) {
                Sum err = sum(slo, sel.errors(), samples);
                if (!err.found()) {
                    absent.add(rules.get(i).id() + ": " + sel.errors().name());
                }
                removedErrors[i] = Math.round(err.value());
            } else if (sel.successes() != null) {
                Sum ok = sum(slo, sel.successes(), samples);
                if (!ok.found()) {
                    absent.add(rules.get(i).id() + ": " + sel.successes().name());
                }
                removedErrors[i] = removed[i] - Math.round(ok.value());
            } else {
                removedErrors[i] = removed[i];
            }
            if (sel.outsideEdge()) {
                rawTotal += removed[i];
                rawErrors += removedErrors[i];
            }
        }

        long appliedRemoved = 0;
        long appliedErrors = 0;
        for (int i = 0; i < rules.size(); i++) {
            if (rules.get(i).enabled()) {
                appliedRemoved += removed[i];
                appliedErrors += removedErrors[i];
            }
        }
        Indicator raw = Indicator.of(rawErrors, rawTotal, slo.objective());
        Indicator visible = Indicator.of(rawErrors - appliedErrors, rawTotal - appliedRemoved, slo.objective());
        List<RuleResult> out = new ArrayList<>();
        for (int i = 0; i < rules.size(); i++) {
            boolean on = rules.get(i).enabled();
            Indicator without = on
                    ? Indicator.of(rawErrors - appliedErrors + removedErrors[i], rawTotal - appliedRemoved + removed[i],
                            slo.objective())
                    : visible;
            String description = rules.get(i).description() != null ? rules.get(i).description() : rules.get(i).id();
            out.add(new RuleResult(rules.get(i).id(), on, description, removed[i], removedErrors[i],
                    String.format(java.util.Locale.US, "removed %,d request%s: %s", removed[i],
                            removed[i] == 1 ? "" : "s", description), without));
        }
        return new PathResult("metrics", true, null, raw, out, appliedRemoved, visible, List.copyOf(absent));
    }

    /** The edge population: series carrying only the scope labels if any exist, else all scoped series (partitions). */
    private static Sum edge(ServiceSlo slo, String name, List<MetricSample> samples) {
        List<MetricSample> scoped = samples.stream().filter(s -> name.equals(s.name()) && inScope(slo, s.labels())).toList();
        if (scoped.isEmpty()) {
            return new Sum(0, false);
        }
        List<MetricSample> exact = scoped.stream().filter(s -> Set.of("service", "source").containsAll(s.labels().keySet())).toList();
        return new Sum(total(exact.isEmpty() ? scoped : exact), true);
    }

    private static Sum sum(ServiceSlo slo, SeriesSelector sel, List<MetricSample> samples) {
        List<MetricSample> matched = samples.stream()
                .filter(s -> sel.name().equals(s.name()) && inScope(slo, s.labels())
                        && s.labels().entrySet().containsAll(sel.labels().entrySet()))
                .toList();
        return new Sum(total(matched), !matched.isEmpty());
    }

    private static double total(List<MetricSample> samples) {
        double t = 0;
        for (MetricSample s : samples) {
            if (s.value() != null) {
                t += s.value();
            }
        }
        return t;
    }

    private static boolean inScope(ServiceSlo slo, Map<String, String> labels) {
        String service = labels.get("service");
        String source = labels.get("source");
        return (service == null || service.equals(slo.service())) && (source == null || source.equals(slo.measuredAt()));
    }
}
