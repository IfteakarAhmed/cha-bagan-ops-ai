package com.chabagan.ops.app.slo;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.DatasetRepository;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.core.observe.Clock;
import com.chabagan.ops.core.observe.MetricSample;
import com.chabagan.ops.core.observe.MetricsQuery;
import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.observe.ServiceInfo;
import com.chabagan.ops.core.slo.SliCalculator;
import com.chabagan.ops.core.slo.SliResult;
import com.chabagan.ops.core.slo.SliResult.PathResult;
import com.chabagan.ops.core.slo.SloConfig;
import com.chabagan.ops.core.slo.SloConfig.ExclusionRule;
import com.chabagan.ops.core.slo.SloConfig.ServiceSlo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Computes the R1 indicator from stored observations (never from a re-ingest) and records {@code indicator_computed}
 * in the history: always on the first computation for a dataset and service, always after a configuration change,
 * and otherwise only when the result differs from the last one recorded.
 */
@Service
public class IndicatorService {

    public static final String COMPUTED = "indicator_computed";
    public static final String TRIGGER_REQUEST = "request";
    public static final String TRIGGER_CONFIG = SloConfigService.CHANGED;

    /** Whether this computation was written to the history, and why not if it was not. */
    public record EventRef(boolean recorded, Long eventId, String reason) {
    }

    /** One service's answer. {@code indicator} is null with a {@code reason} for a service that has none. */
    public record ServiceIndicator(String service, boolean edgePath, SliResult indicator, String reason,
            EventRef historyEvent) {
    }

    private final MetricsQuery metrics;
    private final EventLog events;
    private final DatasetRepository datasets;
    private final Clock clock;
    private final ObjectMapper mapper;

    public IndicatorService(MetricsQuery metrics, EventLog events, DatasetRepository datasets, Clock clock,
            ObjectMapper mapper) {
        this.metrics = metrics;
        this.events = events;
        this.datasets = datasets;
        this.clock = clock;
        this.mapper = mapper;
    }

    /** The services to answer for: the one asked for, or every configured service. Unknown ones are 404. */
    public List<ServiceIndicator> indicators(DatasetInfo d, SloConfig cfg, String service, Actor who, String trigger,
            boolean force) {
        List<ServiceIndicator> out = new ArrayList<>();
        if (service == null || service.isBlank()) {
            for (String s : cfg.services().keySet()) {
                out.add(one(d, cfg, s, who, trigger, force));
            }
            return out;
        }
        if (cfg.services().containsKey(service)) {
            out.add(one(d, cfg, service, who, trigger, force));
            return out;
        }
        Optional<ServiceInfo> listed = d.context().services().stream().filter(s -> s.id().equals(service)).findFirst();
        if (listed.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "unknown_service",
                    "Service '" + service + "' is not in the directory of this dataset and has no SLO configuration",
                    Map.of("service", service, "dataset_id", d.context().datasetId()));
        }
        boolean edge = Boolean.TRUE.equals(listed.get().edgePath());
        out.add(new ServiceIndicator(service, edge, null, edge
                ? "no SLO is configured for this edge-path service"
                : "not on the edge request path: no user-visible indicator; it is reported on internal metrics instead",
                new EventRef(false, null, "nothing computed")));
        return out;
    }

    /** Recomputes every dataset's indicator for every configured edge service after a configuration change. */
    public List<Map<String, Object>> recomputeAll(SloConfig cfg, Actor who) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (DatasetInfo d : datasets.all()) {
            for (ServiceIndicator si : indicators(d, cfg, null, who, TRIGGER_CONFIG, true)) {
                if (si.indicator() == null || "none".equals(si.indicator().primaryPath())) {
                    continue;
                }
                SliResult r = si.indicator();
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("dataset_id", d.context().datasetId());
                m.put("scenario", d.context().scenario());
                m.put("service", si.service());
                m.put("objective", r.objective());
                m.put("user_visible", r.userVisible());
                m.put("budget_remaining_fraction", r.budget() == null ? null : r.budget().remainingFraction());
                m.put("decision", r.ladder() == null ? null : r.ladder().decision());
                m.put("history_event_id", si.historyEvent().eventId());
                out.add(m);
            }
        }
        return out;
    }

    private ServiceIndicator one(DatasetInfo d, SloConfig cfg, String service, Actor who, String trigger, boolean force) {
        ServiceSlo slo = cfg.services().get(service);
        if (!slo.edgePath()) {
            return new ServiceIndicator(service, false, null,
                    "not on the edge request path: no user-visible indicator; it is reported on internal metrics instead",
                    new EventRef(false, null, "nothing computed"));
        }
        SliResult result = compute(d, cfg, service);
        if ("none".equals(result.primaryPath())) {
            return new ServiceIndicator(service, true, result, String.join("; ", result.notes()),
                    new EventRef(false, null, "no data to record"));
        }
        return new ServiceIndicator(service, true, result, null, record(d, service, result, who, trigger, force));
    }

    /** Pure read of stored observations through the metrics port. */
    SliResult compute(DatasetInfo d, SloConfig cfg, String service) {
        String id = d.context().datasetId();
        ServiceSlo slo = cfg.services().get(service);
        List<RequestObservation> rows = metrics.requests(id, null, null, Integer.MAX_VALUE, 0);
        Set<String> names = new LinkedHashSet<>(List.of(slo.requestsMetric(), slo.errorsMetric()));
        for (ExclusionRule r : cfg.exclusions()) {
            if (r.metrics() != null) {
                for (var sel : new Object[] { r.metrics().requests(), r.metrics().errors(), r.metrics().successes() }) {
                    if (sel instanceof com.chabagan.ops.core.slo.SloConfig.SeriesSelector s) {
                        names.add(s.name());
                    }
                }
            }
        }
        List<MetricSample> samples = new ArrayList<>();
        for (String n : names) {
            samples.addAll(metrics.samples(id, n, null, null, Integer.MAX_VALUE, 0));
        }
        return SliCalculator.compute(cfg, service, window(d).span(), rows, samples);
    }

    private record Window(Instant start, Instant end, Duration span) {
    }

    private static Window window(DatasetInfo d) {
        Instant s = d.context().windowStart();
        Instant e = d.context().windowEnd();
        return new Window(s, e, s != null && e != null ? Duration.between(s, e) : Duration.ZERO);
    }

    private EventRef record(DatasetInfo d, String service, SliResult result, Actor who, String trigger, boolean force) {
        String streamId = "indicator:" + d.context().datasetId() + ":" + service;
        JsonNode now = canonical(result);
        Optional<EventLog.Stored> previous = events.latest(streamId, COMPUTED);
        if (!force && previous.isPresent() && now.equals(previous.get().payload().get("result"))) {
            return new EventRef(false, previous.get().id(), "unchanged since event " + previous.get().id());
        }
        Window w = window(d);
        PathResult primary = "requests".equals(result.primaryPath()) ? result.requests() : result.metrics();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("dataset_id", d.context().datasetId());
        payload.put("scenario", d.context().scenario());
        payload.put("reading", d.context().reading());
        payload.put("service", service);
        payload.put("trigger", trigger);
        payload.put("decision_time", d.context().now());
        payload.put("window", Map.of("start", String.valueOf(w.start()), "end", String.valueOf(w.end()),
                "seconds", w.span().toSeconds()));
        payload.put("summary", summary(result));
        // The history view alone tells the story: rules, what each removed and why, the indicator without each rule,
        // both long-window assumptions, the decision and which assumption drove it.
        List<Map<String, Object>> table = new ArrayList<>();
        for (var r : primary.rules()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rule", r.rule());
            row.put("applied", r.applied());
            row.put("removed", r.removed());
            row.put("removed_errors", r.removedErrors());
            row.put("explanation", r.explanation());
            row.put("indicator_without_rule", r.withoutRule());
            table.add(row);
        }
        payload.put("exclusion_table", table);
        Map<String, Object> longWindow = new LinkedHashMap<>();
        if (result.ladder() != null) {
            longWindow.put("assumption_used", result.ladder().decision().assumptionUsed());
            longWindow.put("extrapolate", result.ladder().extrapolate());
            longWindow.put("clean_prior", result.ladder().cleanPrior());
            longWindow.put("single_window", result.ladder().singleWindow());
        }
        payload.put("long_window", longWindow);
        payload.put("decision", result.ladder() == null ? null : result.ladder().decision());
        payload.put("result", result);
        EventLog.Stored stored = events.append(streamId, "indicator", COMPUTED, payload, who, clock.now());
        return new EventRef(true, stored.id(), force ? "recorded: " + trigger : "recorded: first computation or result changed");
    }

    /** The result as it reads back from the store (numbers typed by their text), so equal results compare equal. */
    private JsonNode canonical(Object value) {
        try {
            return mapper.readTree(mapper.writeValueAsString(value));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String summary(SliResult r) {
        var v = r.userVisible();
        PathResult p = "requests".equals(r.primaryPath()) ? r.requests() : r.metrics();
        StringBuilder sb = new StringBuilder(String.format(Locale.US,
                "%s: %,d of %,d user-visible requests failed (%.3f%%), burn %.2fx against a %.3f%% objective; excluded %,d of %,d raw requests",
                r.service(), v.errors(), v.total(), v.errorRate() * 100, v.burnRate(), r.objective() * 100,
                p.removedTotal(), p.raw().total()));
        if (r.budget() != null && r.budget().supported()) {
            sb.append(String.format(Locale.US, "; %.2f%% of the %d-day budget consumed", r.budget().consumedFraction() * 100,
                    r.windowDays()));
        }
        if (r.ladder() != null) {
            sb.append("; ").append(r.ladder().decision().explanation());
            var other = "extrapolate".equals(r.ladder().decision().assumptionUsed())
                    ? r.ladder().cleanPrior() : r.ladder().extrapolate();
            sb.append(String.format(Locale.US, "; under %s tiers %s would fire", other.assumption(), other.firingTiers()));
        }
        if (r.crossCheck().comparable() && !r.crossCheck().match()) {
            sb.append("; WARNING request rows and metric series disagree");
        }
        return sb.toString();
    }
}
