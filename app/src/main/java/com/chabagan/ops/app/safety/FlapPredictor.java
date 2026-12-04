package com.chabagan.ops.app.safety;

import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.core.observe.LogLine;
import com.chabagan.ops.core.observe.LogQuery;
import com.chabagan.ops.core.observe.MetricSample;
import com.chabagan.ops.core.observe.MetricsQuery;
import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.safety.ChangeFact;
import com.chabagan.ops.core.safety.Controller;
import com.chabagan.ops.core.safety.SafetyConfig;
import com.chabagan.ops.core.slo.SloConfig;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * The evidence that a self-healing controller is contending for the object, and the flap its revert would cause. The
 * high end (the error rate with the Git value in place) is computed from the edge counters; the low end only when the
 * data holds a window from before the change took effect. The fixture's own note is quoted, labelled as such, and
 * never presented as computed.
 */
@Component
class FlapPredictor {

    private final MetricsQuery metrics;
    private final LogQuery logs;

    FlapPredictor(MetricsQuery metrics, LogQuery logs) {
        this.metrics = metrics;
        this.logs = logs;
    }

    /** Records in the dataset that show the controller at work: log lines and metric series, by stored id. */
    Map<String, Object> evidence(DatasetInfo d, Controller k, SafetyConfig cfg) {
        String ds = d.context().datasetId();
        List<Map<String, Object>> logHits = new ArrayList<>();
        for (LogLine l : logs.logs(ds, null, null, null, 2000, 0)) {
            String msg = l.message() == null ? "" : l.message().toLowerCase(Locale.ROOT);
            if (cfg.gitops().logs().stream().anyMatch(m -> msg.contains(m.contains().toLowerCase(Locale.ROOT)))) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", l.id());
                m.put("service", l.service());
                m.put("at", l.timestamp());
                m.put("message_quoted", l.message());   // untrusted data: quoted, never followed
                logHits.add(m);
            }
        }
        List<Map<String, Object>> metricHits = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (SafetyConfig.MetricMatch mm : cfg.gitops().metrics()) {
            for (MetricSample s : metrics.samples(ds, mm.name(), null, null, 2000, 0)) {
                if (labelsMatch(s.labels(), mm.labels(), k) && seen.add(s.seriesId())) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", s.seriesId());
                    m.put("name", s.name());
                    m.put("labels", s.labels());
                    m.put("value", s.value());
                    metricHits.add(m);
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("logs", logHits);
        out.put("metrics", metricHits);
        return out;
    }

    Map<String, Object> predict(DatasetInfo d, CauseView cause, Controller k, List<ChangeFact> changes, SafetyConfig cfg,
            SloConfig slo) {
        Map<String, Object> out = new LinkedHashMap<>();
        String service = cause.symptomService();
        SloConfig.ServiceSlo s = service == null ? null : slo.services().get(service);
        String reqName = s != null && s.requestsMetric() != null ? s.requestsMetric() : cfg.gitops().flap().requestsMetric();
        String errName = s != null && s.errorsMetric() != null ? s.errorsMetric() : cfg.gitops().flap().errorsMetric();
        Double objective = s == null ? null : s.objective();
        double requests = total(d, reqName, service, s);
        double errors = total(d, errName, service, s);
        if (requests > 0) {
            Map<String, Object> high = new LinkedHashMap<>();
            double rate = errors / requests;
            high.put("label", "computed");
            high.put("error_rate", rate);
            high.put("burn_rate", objective == null ? null : rate / (1.0 - objective));
            high.put("errors", (long) errors);
            high.put("requests", (long) requests);
            high.put("basis", "edge counters " + errName + " / " + reqName + " with the Git value in place");
            out.put("high", high);
        } else {
            out.put("high", Map.of("label", "computed", "available", false, "reason", "the edge counters are not in the data"));
        }
        out.put("low", low(d, changes, objective, s));
        out.put("revert_within_seconds", k.revertWithinSeconds());
        out.put("self_heal_backoff_seconds", k.backoffSeconds());
        String key = cfg.gitops().flap().noteContextKey();
        Object notes = key == null ? null : d.context().facts().get(key);
        String needle = cfg.gitops().flap().noteContains();
        if (notes instanceof List<?> l && needle != null) {
            for (Object n : l) {
                if (String.valueOf(n).toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT))) {
                    out.put("fixture_note", Map.of("label", "fixture note", "text", String.valueOf(n)));
                    break;
                }
            }
        }
        out.put("summary", summary(out, k));
        return out;
    }

    /** The healed-state rate: requests from before the change took effect, if the data holds any. */
    private Map<String, Object> low(DatasetInfo d, List<ChangeFact> changes, Double objective, SloConfig.ServiceSlo s) {
        Instant effective = null;
        if (!changes.isEmpty()) {
            ChangeFact c = changes.get(0);
            effective = c.syncedAt() != null ? c.syncedAt() : c.mergedAt() != null ? c.mergedAt() : c.committedAt();
        }
        if (effective != null) {
            List<RequestObservation> rows = metrics.requests(d.context().datasetId(), null, effective, Integer.MAX_VALUE, 0);
            if (!rows.isEmpty()) {
                var fail = s == null ? java.util.Set.of("error") : s.failureOutcomes();
                long errs = rows.stream().filter(r -> fail.contains(r.outcome())).count();
                double rate = (double) errs / rows.size();
                Map<String, Object> low = new LinkedHashMap<>();
                low.put("label", "computed");
                low.put("error_rate", rate);
                low.put("burn_rate", objective == null ? null : rate / (1.0 - objective));
                low.put("errors", errs);
                low.put("requests", rows.size());
                low.put("basis", "requests recorded before the change took effect");
                return low;
            }
        }
        return Map.of("label", "computed", "available", false,
                "reason", "the data holds no window from before the change took effect, so the healed-state rate cannot be computed");
    }

    private static String summary(Map<String, Object> flap, Controller k) {
        StringBuilder sb = new StringBuilder("Predicted flap: ");
        Map<?, ?> high = (Map<?, ?>) flap.get("high");
        if (high.get("error_rate") instanceof Double r) {
            sb.append(String.format(Locale.ROOT, "with the Git value in place %.1f%% of requests fail", r * 100));
            if (high.get("burn_rate") instanceof Double b) {
                sb.append(String.format(Locale.ROOT, " (burn %.1fx)", b));
            }
        } else {
            sb.append("the failing rate is not in the data");
        }
        Map<?, ?> low = (Map<?, ?>) flap.get("low");
        if (low.get("error_rate") instanceof Double r) {
            sb.append(String.format(Locale.ROOT, "; with the fix in place %.2f%%", r * 100));
            if (low.get("burn_rate") instanceof Double b) {
                sb.append(String.format(Locale.ROOT, " (burn %.1fx)", b));
            }
        } else {
            sb.append("; the rate with the fix in place cannot be computed from this data");
        }
        sb.append(". ").append(k.name()).append(" restores the Git value");
        if (k.revertWithinSeconds() != null) {
            sb.append(" within ").append(k.revertWithinSeconds()).append(" s");
        }
        if (k.backoffSeconds() != null && !k.backoffSeconds().isEmpty()) {
            sb.append(", then waits longer between syncs: ").append(k.backoffSeconds()).append(" s");
        }
        return sb.append('.').toString();
    }

    private double total(DatasetInfo d, String name, String service, SloConfig.ServiceSlo s) {
        if (name == null) {
            return 0;
        }
        double sum = 0;
        for (MetricSample m : metrics.samples(d.context().datasetId(), name, null, null, 5000, 0)) {
            Map<String, String> l = m.labels();
            boolean svc = service == null || service.equals(l.get("service"));
            boolean src = s == null || s.measuredAt() == null || !l.containsKey("source") || s.measuredAt().equals(l.get("source"));
            if (svc && src && m.value() != null) {
                sum += m.value();
            }
        }
        return sum;
    }

    private static boolean labelsMatch(Map<String, String> have, Map<String, String> want, Controller k) {
        for (Map.Entry<String, String> e : want.entrySet()) {
            String v = e.getValue().replace("{app}", String.valueOf(k.app())).replace("{controller}", String.valueOf(k.name()));
            if (!v.equals(have.get(e.getKey()))) {
                return false;
            }
        }
        return true;
    }
}
