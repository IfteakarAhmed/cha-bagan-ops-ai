package com.chabagan.ops.app.safety;

import com.chabagan.ops.app.ingest.PathResolver;
import com.chabagan.ops.core.safety.Level;
import com.chabagan.ops.core.safety.SafetyConfig;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * config/safety.yaml plus the autonomy and budget part of config/agent.yaml (read only), as a {@link SafetyConfig}.
 * Re-read when either file changes.
 */
@Service
public class SafetyConfigService {

    private final ReloadingConfig<SafetyConfig> config;

    public SafetyConfigService(@Value("${ops.safety.path}") String safetyPath, @Value("${ops.agent.path}") String agentPath) {
        this.config = new ReloadingConfig<>(List.of(PathResolver.resolve(safetyPath), PathResolver.resolve(agentPath)),
                f -> parse(Yaml.read(f.get(0)), Yaml.read(f.get(1))), "safety");
    }

    public SafetyConfig current() {
        return config.current();
    }

    static SafetyConfig parse(Map<String, Object> s, Map<String, Object> agent) {
        Map<String, Object> hr = Yaml.map(s.get("human_recency"), "human_recency");
        int minutes = Yaml.integer(hr.get("minutes"), -1, "human_recency.minutes");
        if (minutes < 0) {
            throw new IllegalArgumentException("human_recency.minutes is required");
        }
        var humanRecency = new SafetyConfig.HumanRecency(Duration.ofMinutes(minutes),
                Yaml.req(hr, "principals_context_key", "human_recency"), Yaml.strings(hr.get("bot_patterns"), "bot_patterns"),
                Yaml.str(hr.get("identity_pattern")), Yaml.strings(hr.get("intent_hints"), "intent_hints"));
        var emergency = new SafetyConfig.Emergency(Yaml.str(Yaml.map(s.get("emergency"), "emergency").get("fallback_pattern")));

        Map<String, Object> g = Yaml.map(s.get("gitops"), "gitops");
        Map<String, Object> ev = Yaml.map(g.get("evidence"), "gitops.evidence");
        List<SafetyConfig.LogMatch> logs = new ArrayList<>();
        for (Object o : Yaml.list(ev.get("logs"), "gitops.evidence.logs")) {
            logs.add(new SafetyConfig.LogMatch(Yaml.req(Yaml.map(o, "log"), "contains", "gitops.evidence.logs[]")));
        }
        List<SafetyConfig.MetricMatch> metrics = new ArrayList<>();
        for (Object o : Yaml.list(ev.get("metrics"), "gitops.evidence.metrics")) {
            Map<String, Object> m = Yaml.map(o, "metric");
            Map<String, String> labels = new LinkedHashMap<>();
            Yaml.map(m.get("labels"), "labels").forEach((k, v) -> labels.put(k, String.valueOf(v)));
            metrics.add(new SafetyConfig.MetricMatch(Yaml.req(m, "name", "gitops.evidence.metrics[]"), labels));
        }
        Map<String, Object> fl = Yaml.map(g.get("flap"), "gitops.flap");
        var gitops = new SafetyConfig.GitOps(Yaml.req(g, "controllers_context_key", "gitops"),
                Yaml.req(g, "sync_windows_context_key", "gitops"), logs, metrics,
                new SafetyConfig.Flap(Yaml.str(fl.get("requests_metric")), Yaml.str(fl.get("errors_metric")),
                        Yaml.str(fl.get("note_contains")), Yaml.str(fl.get("note_context_key"))));

        Map<String, Object> b = Yaml.map(s.get("blast_radius"), "blast_radius");
        var blast = new SafetyConfig.BlastRadiusLimit(Yaml.strings(b.get("scope_order"), "blast_radius.scope_order"),
                Yaml.req(b, "max_scope", "blast_radius"), Yaml.integer(b.get("max_services"), 0, "blast_radius.max_services"));
        if (!blast.scopeOrder().contains(blast.maxScope())) {
            throw new IllegalArgumentException("blast_radius.max_scope must be one of scope_order");
        }

        Map<String, Object> au = Yaml.map(agent.get("autonomy"), "autonomy");
        Map<String, Level> perAction = new LinkedHashMap<>();
        Yaml.map(au.get("per_action"), "autonomy.per_action").forEach((k, v) -> perAction.put(k, Level.parse(String.valueOf(v))));
        Map<String, Object> bu = Yaml.map(agent.get("budgets"), "budgets");
        var ag = new SafetyConfig.Agent(Level.parse(String.valueOf(au.getOrDefault("default", "L1"))),
                Yaml.bool(au.get("kill_switch"), false), perAction, Yaml.integer(bu.get("max_actions_per_hour"), 0, "budgets"),
                Yaml.integer(bu.get("max_identical_plans"), 0, "budgets"));
        return new SafetyConfig(Yaml.strings(s.get("chain"), "chain"), humanRecency, emergency, gitops, blast, ag);
    }
}
