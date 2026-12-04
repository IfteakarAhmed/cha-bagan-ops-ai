package com.chabagan.ops.app.impact;

import com.chabagan.ops.core.impact.ImpactConfig;
import com.chabagan.ops.core.impact.ImpactConfig.Replicas;
import com.chabagan.ops.core.impact.ImpactConfig.Retry;
import com.chabagan.ops.core.impact.ImpactConfig.SeverityRules;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Reads config/impact.yaml into the pure {@link ImpactConfig}. Unknown keys are ignored; bad values fail. */
final class ImpactConfigLoader {

    private ImpactConfigLoader() {
    }

    @SuppressWarnings("unchecked")
    static ImpactConfig load(Path file) throws IOException {
        Object parsed;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            parsed = new Yaml(new SafeConstructor(new LoaderOptions())).load(r);
        }
        if (!(parsed instanceof Map<?, ?> doc)) {
            throw new IllegalArgumentException("top level must be a mapping");
        }
        Map<String, Object> root = (Map<String, Object>) doc;
        Retry retry = null;
        if (root.get("retry") != null) {
            Map<String, Object> m = map(root.get("retry"), "retry");
            retry = new Retry(req(m, "attempts", "retry"), req(m, "retries", "retry"), str(m.get("retry_success")));
        }
        Replicas replicas = null;
        if (root.get("replicas") != null) {
            Map<String, Object> m = map(root.get("replicas"), "replicas");
            replicas = new Replicas(req(m, "context_key", "replicas"), req(m, "label", "replicas"), str(m.get("ready")),
                    str(m.get("desired")));
        }
        SeverityRules severity = ImpactConfig.defaults().severity();
        if (root.get("severity") != null) {
            Map<String, Object> m = map(root.get("severity"), "severity");
            Set<String> actions = new HashSet<>();
            Object a = m.get("sev1_actions");
            if (a instanceof List<?> l) {
                l.forEach(x -> actions.add(String.valueOf(x)));
            } else if (a != null) {
                actions.add(a.toString());
            }
            if (actions.isEmpty()) {
                throw new IllegalArgumentException("severity.sev1_actions must list at least one ladder action");
            }
            Map<String, Object> rc = map(m.get("route_confinement"), "severity.route_confinement");
            severity = new SeverityRules(actions, num(rc, "min_share", 0.9), (long) num(rc, "min_failures", 1));
        }
        return new ImpactConfig(retry, replicas, severity);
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
}
