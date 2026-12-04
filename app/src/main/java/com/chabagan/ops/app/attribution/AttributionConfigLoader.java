package com.chabagan.ops.app.attribution;

import com.chabagan.ops.core.attribution.AttributionConfig;
import com.chabagan.ops.core.attribution.AttributionConfig.Canary;
import com.chabagan.ops.core.attribution.AttributionConfig.Deployment;
import com.chabagan.ops.core.attribution.AttributionConfig.FailureModeRule;
import com.chabagan.ops.core.attribution.AttributionConfig.FlagSeries;
import com.chabagan.ops.core.attribution.AttributionConfig.HealthSignal;
import com.chabagan.ops.core.attribution.AttributionConfig.Mechanism;
import com.chabagan.ops.core.attribution.AttributionConfig.MessageHint;
import com.chabagan.ops.core.attribution.AttributionConfig.MessageKeys;
import com.chabagan.ops.core.attribution.AttributionConfig.Pod;
import com.chabagan.ops.core.attribution.AttributionConfig.PodCondition;
import com.chabagan.ops.core.attribution.AttributionConfig.Reporter;
import com.chabagan.ops.core.attribution.AttributionConfig.Scope;
import com.chabagan.ops.core.attribution.AttributionConfig.StatsFallback;
import com.chabagan.ops.core.attribution.AttributionConfig.SymptomSeries;
import com.chabagan.ops.core.attribution.AttributionConfig.UpstreamDown;
import com.chabagan.ops.core.slo.Durations;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Reads config/attribution.yaml into the pure {@link AttributionConfig}. Unknown keys are ignored; bad values fail. */
final class AttributionConfigLoader {

    private AttributionConfigLoader() {
    }

    @SuppressWarnings("unchecked")
    static AttributionConfig load(Path file) throws IOException {
        Object parsed;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            parsed = new Yaml(new SafeConstructor(new LoaderOptions())).load(r);
        }
        if (!(parsed instanceof Map<?, ?> doc)) {
            throw new IllegalArgumentException("top level must be a mapping");
        }
        Map<String, Object> root = (Map<String, Object>) doc;

        List<FailureModeRule> modes = new ArrayList<>();
        for (Map<String, Object> m : maps(root.get("failure_modes"), "failure_modes")) {
            modes.add(new FailureModeRule(req(m, "flag", "failure_modes"), Reporter.parse(str(m.get("reporter"))),
                    strings(m.get("status")), req(m, "mode", "failure_modes"), str(m.get("description")),
                    Boolean.TRUE.equals(m.get("amplifier"))));
        }
        if (modes.isEmpty()) {
            throw new IllegalArgumentException("'failure_modes' must list at least one row");
        }
        List<MessageHint> hints = new ArrayList<>();
        for (Map<String, Object> m : maps(root.get("log_message_hints"), "log_message_hints")) {
            hints.add(new MessageHint(req(m, "contains", "log_message_hints"), req(m, "flag", "log_message_hints")));
        }
        Map<String, Object> keys = map(root.get("log_message_keys"), "log_message_keys");
        MessageKeys messageKeys = new MessageKeys(strings(keys.get("status")), strings(keys.get("upstream")),
                strings(keys.get("pod")), strings(keys.get("reason")));
        List<FlagSeries> flagSeries = new ArrayList<>();
        for (Map<String, Object> m : maps(root.get("flag_series"), "flag_series")) {
            flagSeries.add(new FlagSeries(req(m, "name", "flag_series"), req(m, "flag_label", "flag_series"),
                    str(m.get("code_label")), str(m.get("reporter_label")), str(m.get("source_label")),
                    str(m.get("destination_label"))));
        }
        List<Mechanism> mechanisms = new ArrayList<>();
        for (Map<String, Object> m : maps(root.get("mechanisms"), "mechanisms")) {
            String id = req(m, "id", "mechanisms");
            mechanisms.add(new Mechanism(id, req(m, "failure_mode", id), str(m.get("description")),
                    Scope.parse(str(m.get("scope"))), strings(m.get("object_kinds")), strings(m.get("fields")),
                    str(m.get("distinguishing_metric")), str(m.get("early_signal"))));
        }
        List<HealthSignal> health = new ArrayList<>();
        for (Map<String, Object> m : maps(root.get("upstream_health"), "upstream_health")) {
            health.add(new HealthSignal(req(m, "metric", "upstream_health"), req(m, "label", "upstream_health")));
        }
        Canary canary = null;
        if (root.get("canary") != null) {
            Map<String, Object> c = map(root.get("canary"), "canary");
            Map<String, String> markers = new LinkedHashMap<>();
            map(c.get("markers"), "canary.markers").forEach((k, v) -> markers.put(k, String.valueOf(v)));
            canary = new Canary(num(c, "min_share", 0.9), (int) num(c, "min_failures", 1),
                    str(c.getOrDefault("context_key", "active_canary_routes")), Map.copyOf(markers),
                    strings(c.get("metrics")), strings(c.get("fields")));
        }
        Pod pod = null;
        if (root.get("pod") != null) {
            Map<String, Object> p = map(root.get("pod"), "pod");
            List<PodCondition> conds = new ArrayList<>();
            for (Map<String, Object> m : maps(p.get("unhealthy"), "pod.unhealthy")) {
                String when = req(m, "when", "pod.unhealthy");
                if (!List.of("eq", "gt", "lt").contains(when)) {
                    throw new IllegalArgumentException("pod.unhealthy 'when' must be eq, gt or lt, got '" + when + "'");
                }
                conds.add(new PodCondition(req(m, "metric", "pod.unhealthy"), req(m, "label", "pod.unhealthy"), when,
                        num(m, "value", 0)));
            }
            Deployment dep = null;
            if (p.get("deployment") != null) {
                Map<String, Object> d = map(p.get("deployment"), "pod.deployment");
                dep = new Deployment(str(d.get("label")), str(d.get("ready")), str(d.get("desired")));
            }
            pod = new Pod(strings(p.get("attribute_keys")), conds, dep);
        }
        StatsFallback fallback = null;
        if (root.get("stats_fallback") != null) {
            Map<String, Object> f = map(root.get("stats_fallback"), "stats_fallback");
            List<SymptomSeries> symptoms = new ArrayList<>();
            for (Map<String, Object> m : maps(f.get("symptom_series"), "stats_fallback.symptom_series")) {
                symptoms.add(new SymptomSeries(req(m, "name", "stats_fallback.symptom_series"),
                        req(m, "label", "stats_fallback.symptom_series")));
            }
            fallback = new StatsFallback(strings(f.get("object_log_keys")), symptoms);
        }
        UpstreamDown upstreamDown = null;
        if (root.get("upstream_down") != null) {
            Map<String, Object> u = map(root.get("upstream_down"), "upstream_down");
            upstreamDown = new UpstreamDown(strings(u.get("failure_modes")), req(u, "mechanism", "upstream_down"),
                    str(u.get("description")), strings(u.get("object_kinds")));
        }
        return new AttributionConfig(Durations.parse(str(root.getOrDefault("lookback", "24h"))),
                (int) num(root, "query_limit", 5_000), (int) num(root, "request_row_limit", 1_000_000), modes, hints, strings(root.get("failure_log_levels")),
                messageKeys, strings(root.get("span_upstream_keys")), strings(root.get("failure_outcomes")), flagSeries,
                mechanisms, health, canary, pod, fallback, upstreamDown);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object v, String where) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (v == null) {
            return out;
        }
        if (!(v instanceof List<?> l)) {
            throw new IllegalArgumentException("'" + where + "' must be a list");
        }
        for (Object o : l) {
            out.add(map(o, where + "[]"));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object v, String where) {
        if (v == null) {
            return Map.of();
        }
        if (v instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        throw new IllegalArgumentException("'" + where + "' must be a mapping");
    }

    private static String req(Map<String, Object> m, String key, String where) {
        Object v = m.get(key);
        if (v == null || v.toString().isBlank()) {
            throw new IllegalArgumentException(where + ": '" + key + "' is required");
        }
        return v.toString();
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private static double num(Map<String, Object> m, String key, double fallback) {
        Object v = m.get(key);
        if (v == null) {
            return fallback;
        }
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        throw new IllegalArgumentException("'" + key + "' must be a number");
    }

    private static List<String> strings(Object o) {
        if (o == null) {
            return List.of();
        }
        if (o instanceof List<?> l) {
            return l.stream().map(String::valueOf).toList();
        }
        return List.of(o.toString());
    }
}
