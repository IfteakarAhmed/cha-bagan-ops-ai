package com.chabagan.ops.core.attribution;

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
import com.chabagan.ops.core.observe.ChangeEvent;
import com.chabagan.ops.core.observe.ChangeEventSource;
import com.chabagan.ops.core.observe.ConfigRevision;
import com.chabagan.ops.core.observe.LogLine;
import com.chabagan.ops.core.observe.LogQuery;
import com.chabagan.ops.core.observe.MetricKind;
import com.chabagan.ops.core.observe.MetricSample;
import com.chabagan.ops.core.observe.MetricsQuery;
import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.observe.ScenarioContext;
import com.chabagan.ops.core.observe.ServiceInfo;
import com.chabagan.ops.core.observe.TraceQuery;
import com.chabagan.ops.core.observe.TraceSpan;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** In-memory ports and a small configuration for the R2 unit tests. Names are invented; nothing mirrors a fixture. */
final class Fakes implements MetricsQuery, LogQuery, TraceQuery, ChangeEventSource {

    static final Instant NOW = Instant.parse("2030-01-01T10:00:00Z");

    final List<MetricSample> samples = new ArrayList<>();
    final List<RequestObservation> rows = new ArrayList<>();
    final List<LogLine> logs = new ArrayList<>();
    final List<TraceSpan> spans = new ArrayList<>();
    final List<ConfigRevision> revisions = new ArrayList<>();
    final List<ServiceInfo> services = new ArrayList<>();
    final Map<String, Object> facts = new LinkedHashMap<>();
    final Map<String, String> appliesTo = new LinkedHashMap<>();

    boolean fallback;

    /** Turns the stats fallback on: object-naming logs read from "resource", failures counted by "errors_total". */
    Fakes withFallback() {
        this.fallback = true;
        return this;
    }

    static AttributionConfig config() {
        return config(false);
    }

    static AttributionConfig config(boolean fallback) {
        return new AttributionConfig(Duration.ofHours(24), 100_000, 1_000_000,
                List.of(rule("UO", Reporter.ANY, "5xx", "overflow", false),
                        rule("UH", Reporter.ANY, "5xx", "no_healthy", false),
                        rule("RL", Reporter.ANY, "429", "shed", false),
                        rule("URX", Reporter.ANY, "5xx", "retried_out", true),
                        rule("UC", Reporter.ANY, "5xx", "terminated", false),
                        rule("-", Reporter.BOTH, "5xx", "upstream_5xx", false)),
                List.of(new MessageHint("reset reason: overflow", "UO")),
                List.of("error", "fatal"),
                new MessageKeys(List.of("code"), List.of("upstream"), List.of("pod"), List.of("reason")),
                List.of("server.address", "upstream_cluster"),
                List.of("error"),
                List.of(new FlagSeries("flagged_total", "response_flags", "response_code", "reporter", "source_workload",
                        "destination_service")),
                List.of(new Mechanism("pool", "overflow", "pool limit", Scope.UPSTREAM, List.of("Rule"),
                                List.of("pool.max", "pool.pending"), "pending_overflow", "cx_overflow"),
                        new Mechanism("h2", "overflow", "h2 limit", Scope.UPSTREAM, List.of("Rule"), List.of("pool.h2"),
                                "active_overflow", null),
                        new Mechanism("eject", "no_healthy", "ejection", Scope.UPSTREAM, List.of("Rule"),
                                List.of("outlier.*"), "ejections", null),
                        new Mechanism("limiter", "shed", "limiter", Scope.REPORTER, List.of("Filter"),
                                List.of("bucket.*"), "rate_limited", null),
                        new Mechanism("retries", "retried_out", "retries", Scope.UPSTREAM, List.of("Route"),
                                List.of("retries.*"), "rq_retry", null)),
                List.of(new HealthSignal("ready", "deployment")),
                new Canary(0.9, 1, "canaries", Map.of("subset", "canary"), List.of("errors_total"), List.of("subsets.*")),
                new Pod(List.of("k8s.pod.name"), List.of(new PodCondition("pod_ready", "pod", "eq", 0)),
                        new Deployment("deployment", "ready", "desired")),
                fallback ? new StatsFallback(List.of("resource"), List.of(new SymptomSeries("errors_total", "service")))
                        : null);
    }

    static FailureModeRule rule(String flag, Reporter r, String status, String mode, boolean amplifier) {
        return new FailureModeRule(flag, r, List.of(status), mode, mode + " description", amplifier);
    }

    ScenarioContext context() {
        return new ScenarioContext("ds-1", "x.json", null, null, null, NOW.minusSeconds(300), NOW, null, null,
                List.copyOf(services), List.of(), null, facts);
    }

    Attribution run() {
        return new AttributionEngine(config(fallback), this, this, this, this).attribute(context(), appliesTo);
    }

    Fakes service(String id, boolean edge) {
        services.add(new ServiceInfo(id, id, "team", edge, true));
        return this;
    }

    Fakes metric(String id, String name, double v, String... labels) {
        Map<String, String> l = new LinkedHashMap<>();
        for (int i = 0; i + 1 < labels.length; i += 2) {
            l.put(labels[i], labels[i + 1]);
        }
        samples.add(new MetricSample(id, name, l, MetricKind.WINDOW_TOTAL, NOW.minusSeconds(300), NOW, v, Set.of()));
        return this;
    }

    Fakes log(String id, String trace, String service, String level, String message, String... attrs) {
        Map<String, String> a = new LinkedHashMap<>();
        for (int i = 0; i + 1 < attrs.length; i += 2) {
            a.put(attrs[i], attrs[i + 1]);
        }
        logs.add(new LogLine(id, NOW.minusSeconds(60), service, level, message, trace, a, Set.of()));
        return this;
    }

    Fakes span(String id, String trace, String spanId, String parent, String service, String kind, String status,
            Object... attrs) {
        Map<String, Object> a = new LinkedHashMap<>();
        for (int i = 0; i + 1 < attrs.length; i += 2) {
            a.put(String.valueOf(attrs[i]), attrs[i + 1]);
        }
        spans.add(new TraceSpan(id, trace, spanId, parent, service, kind, status, null, null, null, a, Set.of()));
        return this;
    }

    Fakes revision(String id, String kind, String name, String field, String prev, String cur, String sha,
            Instant committed, Instant synced) {
        revisions.add(new ConfigRevision(id, "repo", kind.toLowerCase() + "s/" + name + ".yaml", kind, name, field, prev,
                cur, sha, "someone@example", committed, null, synced, "change " + field, false, Set.of()));
        return this;
    }

    Fakes rows(int ok, int failing, boolean canary) {
        for (int i = 0; i < ok; i++) {
            rows.add(new RequestObservation("r", NOW, "/x", "front", "success", 1, false, false, 10, Set.of()));
        }
        for (int i = 0; i < failing; i++) {
            rows.add(new RequestObservation("r", NOW, "/x", "front", "error", 1, canary, false, 10, Set.of()));
        }
        return this;
    }

    // ---------------------------------------------------------------------------------------------------- ports

    @Override
    public List<MetricSample> samples(String datasetId, String name, Instant from, Instant to, int limit, int offset) {
        return samples.stream().filter(s -> name == null || s.name().equals(name)).toList();
    }

    @Override
    public List<RequestObservation> requests(String datasetId, Instant from, Instant to, int limit, int offset) {
        return rows;
    }

    @Override
    public List<LogLine> logs(String datasetId, String service, Instant from, Instant to, int limit, int offset) {
        return logs;
    }

    @Override
    public List<TraceSpan> spans(String datasetId, String traceId, String service, int limit, int offset) {
        return spans;
    }

    @Override
    public List<ChangeEvent> changeEvents(String datasetId, String path, Instant from, Instant to, int limit, int offset) {
        return List.of();
    }

    @Override
    public List<ConfigRevision> configRevisions(String datasetId, String path, int limit, int offset) {
        return revisions;
    }
}
