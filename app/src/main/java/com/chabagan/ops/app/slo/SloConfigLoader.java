package com.chabagan.ops.app.slo;

import com.chabagan.ops.core.slo.BudgetingMethod;
import com.chabagan.ops.core.slo.Durations;
import com.chabagan.ops.core.slo.LongWindowAssumption;
import com.chabagan.ops.core.slo.SloConfig;
import com.chabagan.ops.core.slo.SloConfig.ExclusionRule;
import com.chabagan.ops.core.slo.SloConfig.LadderTier;
import com.chabagan.ops.core.slo.SloConfig.MetricSelector;
import com.chabagan.ops.core.slo.SloConfig.SeriesSelector;
import com.chabagan.ops.core.slo.SloConfig.ServiceSlo;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Reads the SLO section of config/slo.yaml into the pure {@link SloConfig}. Other sections belong to other slices. */
final class SloConfigLoader {

    private SloConfigLoader() {
    }

    @SuppressWarnings("unchecked")
    static SloConfig load(Path file) throws IOException {
        Object parsed;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            parsed = new Yaml(new SafeConstructor(new LoaderOptions())).load(r);
        }
        if (!(parsed instanceof Map<?, ?> doc)) {
            throw new IllegalArgumentException("top level must be a mapping");
        }
        Map<String, Object> root = (Map<String, Object>) doc;

        Map<String, ServiceSlo> services = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : map(root, "services").entrySet()) {
            Map<String, Object> s = asMap(e.getValue(), "services." + e.getKey());
            Map<String, Object> metrics = s.get("metrics") == null ? Map.of() : asMap(s.get("metrics"), "metrics");
            services.put(e.getKey(), new ServiceSlo(e.getKey(), !Boolean.FALSE.equals(s.get("edge_path")),
                    required(s, "measured_at", e.getKey()), number(s, "objective", e.getKey()).doubleValue(),
                    number(s, "window_days", e.getKey()).intValue(),
                    BudgetingMethod.parse(str(s.get("budgeting_method"), "occurrences")),
                    required(metrics, "requests", e.getKey() + ".metrics"),
                    required(metrics, "errors", e.getKey() + ".metrics"),
                    new LinkedHashSet<>(strings(s.get("failure_outcomes"), List.of("error")))));
        }
        if (services.isEmpty()) {
            throw new IllegalArgumentException("'services' must list at least one service");
        }

        List<ExclusionRule> rules = new ArrayList<>();
        for (Object o : list(root, "exclusions")) {
            Map<String, Object> m = asMap(o, "exclusions[]");
            String id = str(m.get("id"), null);
            if (id == null) {
                throw new IllegalArgumentException("every exclusion needs an 'id'");
            }
            rules.add(new ExclusionRule(id, !Boolean.FALSE.equals(m.get("enabled")),
                    m.get("match") == null ? Map.of() : Map.copyOf(asMap(m.get("match"), id + ".match")),
                    str(m.get("description"), null), selector(id, m.get("metrics"))));
        }

        List<LadderTier> ladder = new ArrayList<>();
        for (Object o : list(root, "burn_rate_ladder")) {
            Map<String, Object> m = asMap(o, "burn_rate_ladder[]");
            String l = str(m.get("long"), null);
            String s = str(m.get("short"), null);
            if (l == null || s == null) {
                throw new IllegalArgumentException("every ladder tier needs 'long' and 'short'");
            }
            ladder.add(new LadderTier(number(m, "tier", "ladder").intValue(), l, s, Durations.parse(l),
                    Durations.parse(s), number(m, "factor", "ladder").doubleValue(), str(m.get("action"), "page")));
        }
        if (ladder.isEmpty()) {
            throw new IllegalArgumentException("'burn_rate_ladder' must list at least one tier");
        }
        LongWindowAssumption assumption = LongWindowAssumption.parse(str(root.get("long_window_assumption"), "extrapolate"));
        return new SloConfig(services, rules, ladder, assumption);
    }

    @SuppressWarnings("unchecked")
    private static MetricSelector selector(String rule, Object raw) {
        if (raw == null) {
            return null;
        }
        Map<String, Object> m = asMap(raw, rule + ".metrics");
        return new MetricSelector(series(rule, m.get("requests")), series(rule, m.get("errors")),
                series(rule, m.get("successes")), Boolean.TRUE.equals(m.get("outside_edge")));
    }

    @SuppressWarnings("unchecked")
    private static SeriesSelector series(String rule, Object raw) {
        if (raw == null) {
            return null;
        }
        Map<String, Object> m = asMap(raw, rule + ".metrics series");
        String name = str(m.get("name"), null);
        if (name == null) {
            throw new IllegalArgumentException(rule + ": a metric selector needs a 'name'");
        }
        Map<String, String> labels = new LinkedHashMap<>();
        if (m.get("labels") != null) {
            asMap(m.get("labels"), rule + ".labels").forEach((k, v) -> labels.put(k, String.valueOf(v)));
        }
        return new SeriesSelector(name, Map.copyOf(labels));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> root, String key) {
        Object v = root.get(key);
        return v == null ? Map.of() : asMap(v, key);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object v, String where) {
        if (v instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        throw new IllegalArgumentException("'" + where + "' must be a mapping");
    }

    private static List<?> list(Map<String, Object> root, String key) {
        Object v = root.get(key);
        if (v == null) {
            return List.of();
        }
        if (v instanceof List<?> l) {
            return l;
        }
        throw new IllegalArgumentException("'" + key + "' must be a list");
    }

    private static Number number(Map<String, Object> m, String key, String where) {
        if (m.get(key) instanceof Number n) {
            return n;
        }
        throw new IllegalArgumentException(where + ": '" + key + "' must be a number");
    }

    /** A value the configuration must state: no default names a service or a series of one dataset. */
    private static String required(Map<String, Object> m, String key, String where) {
        Object v = m.get(key);
        if (v == null || v.toString().isBlank()) {
            throw new IllegalArgumentException("services." + where + ": '" + key + "' is required (no default is assumed)");
        }
        return v.toString();
    }

    private static String str(Object o, String fallback) {
        return o == null ? fallback : o.toString();
    }

    private static List<String> strings(Object o, List<String> fallback) {
        if (o instanceof List<?> l) {
            return l.stream().map(String::valueOf).toList();
        }
        return fallback;
    }
}
