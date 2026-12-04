package com.chabagan.ops.app.slo;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.ingest.PathResolver;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.core.observe.Clock;
import com.chabagan.ops.core.slo.BudgetingMethod;
import com.chabagan.ops.core.slo.LongWindowAssumption;
import com.chabagan.ops.core.slo.SloConfig;
import com.chabagan.ops.core.slo.SloConfig.ExclusionRule;
import com.chabagan.ops.core.slo.SloConfig.ServiceSlo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * The live SLO configuration: config/slo.yaml (re-read when the file changes) with the changes made through
 * {@code PUT /slo} laid over it. Each change is an {@code slo_config_changed} event holding the cumulative overrides,
 * so the newest event is the whole override state: a restart, or a second API instance, sees the same configuration.
 */
@Service
public class SloConfigService {

    public static final String CHANGED = "slo_config_changed";
    static final String STREAM = "slo-config";
    private static final Logger log = LoggerFactory.getLogger(SloConfigService.class);

    private final Path file;
    private final EventLog events;
    private final Clock clock;
    private final ObjectMapper mapper;
    private SloConfig base;
    private long loadedModified = -1;
    private long loadedSize = -1;
    private long overridesEventId = 0;
    private Map<String, Object> overrides = new LinkedHashMap<>();

    public SloConfigService(@Value("${ops.slo.path}") String configuredPath, EventLog events, Clock clock,
            ObjectMapper mapper) {
        this.file = PathResolver.resolve(configuredPath);
        this.events = events;
        this.clock = clock;
        this.mapper = mapper;
        try {
            reloadBase();
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Cannot load SLO configuration " + file + ": " + e.getMessage(), e);
        }
    }

    public Path file() {
        return file;
    }

    /** The configuration in force: the file plus every change recorded so far. */
    public synchronized SloConfig current() {
        refreshBase();
        refreshOverrides();
        return apply(base, overrides);
    }

    /** Id of the newest {@code slo_config_changed} event, or 0 if the file is unchanged by the API. */
    public synchronized long changeEventId() {
        refreshOverrides();
        return overridesEventId;
    }

    /** What the caller asks to change; null fields are left alone. */
    public record Patch(String service, Double objective, Integer windowDays, String budgetingMethod,
            Map<String, Boolean> exclusions, String longWindowAssumption) {
    }

    /** Applies a validated patch and records it. Returns the new configuration. */
    public synchronized SloConfig update(Patch patch, Actor who) {
        SloConfig before = current();

        // identifier resolution: unknown ids are 404, never mapped to a similar one
        List<String> targets = new ArrayList<>();
        if (patch.service() != null) {
            if (!before.services().containsKey(patch.service())) {
                throw new ApiException(HttpStatus.NOT_FOUND, "unknown_service",
                        "Service '" + patch.service() + "' has no SLO configuration",
                        Map.of("service", patch.service(), "configured", before.services().keySet()));
            }
            targets.add(patch.service());
        } else {
            targets.addAll(before.services().keySet());
        }
        if (patch.exclusions() != null) {
            for (String id : patch.exclusions().keySet()) {
                if (before.exclusions().stream().noneMatch(r -> r.id().equals(id))) {
                    throw new ApiException(HttpStatus.NOT_FOUND, "unknown_exclusion",
                            "Exclusion rule '" + id + "' is not configured",
                            Map.of("exclusion", id, "configured", before.exclusions().stream().map(ExclusionRule::id).toList()));
                }
            }
        }

        Map<String, Object> next = deepCopy(overrides);
        SloConfig after = before;
        try {
            for (String s : targets) {
                ServiceSlo cur = after.services().get(s);
                ServiceSlo changed = new ServiceSlo(s, cur.edgePath(), cur.measuredAt(),
                        patch.objective() != null ? patch.objective() : cur.objective(),
                        patch.windowDays() != null ? patch.windowDays() : cur.windowDays(),
                        patch.budgetingMethod() != null ? BudgetingMethod.parse(patch.budgetingMethod()) : cur.budgetingMethod(),
                        cur.requestsMetric(), cur.errorsMetric(), cur.failureOutcomes());
                after = after.withService(changed);
                @SuppressWarnings("unchecked")
                Map<String, Object> perService = (Map<String, Object>) ((Map<String, Object>) next
                        .computeIfAbsent("services", k -> new LinkedHashMap<String, Object>()))
                        .computeIfAbsent(s, k -> new LinkedHashMap<String, Object>());
                perService.put("objective", changed.objective());
                perService.put("window_days", changed.windowDays());
                perService.put("budgeting_method", changed.budgetingMethod().text());
            }
            if (patch.exclusions() != null) {
                for (Map.Entry<String, Boolean> e : patch.exclusions().entrySet()) {
                    after = after.withExclusionEnabled(e.getKey(), e.getValue());
                    @SuppressWarnings("unchecked")
                    Map<String, Object> ex = (Map<String, Object>) next.computeIfAbsent("exclusions", k -> new LinkedHashMap<String, Object>());
                    ex.put(e.getKey(), e.getValue());
                }
            }
            if (patch.longWindowAssumption() != null) {
                LongWindowAssumption a = LongWindowAssumption.parse(patch.longWindowAssumption());
                after = after.withLongWindowAssumption(a);
                next.put("long_window_assumption", a.text());
            }
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_value", e.getMessage(), Map.of());
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("changes", changesText(patch));
        payload.put("before", SloView.summary(before));
        payload.put("after", SloView.summary(after));
        payload.put("overrides", next);
        EventLog.Stored stored = events.append(STREAM, "config", CHANGED, payload, who, clock.now());
        overrides = next;
        overridesEventId = stored.id();
        return after;
    }

    private static Map<String, Object> changesText(Patch p) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (p.service() != null) m.put("service", p.service());
        if (p.objective() != null) m.put("objective", p.objective());
        if (p.windowDays() != null) m.put("window_days", p.windowDays());
        if (p.budgetingMethod() != null) m.put("budgeting_method", p.budgetingMethod());
        if (p.exclusions() != null) m.put("exclusions", p.exclusions());
        if (p.longWindowAssumption() != null) m.put("long_window_assumption", p.longWindowAssumption());
        return m;
    }

    private void refreshBase() {
        try {
            if (Files.getLastModifiedTime(file).toMillis() != loadedModified || Files.size(file) != loadedSize) {
                reloadBase();
                log.info("SLO configuration reloaded from {}", file);
            }
        } catch (IOException | RuntimeException e) {
            log.error("SLO configuration {} not reloaded, keeping the last good one: {}", file, e.getMessage());
        }
    }

    private void reloadBase() throws IOException {
        long modified = Files.getLastModifiedTime(file).toMillis();
        long size = Files.size(file);
        this.base = SloConfigLoader.load(file);
        this.loadedModified = modified;
        this.loadedSize = size;
    }

    @SuppressWarnings("unchecked")
    private void refreshOverrides() {
        Optional<EventLog.Stored> latest = events.latestOfType(CHANGED);
        long id = latest.map(EventLog.Stored::id).orElse(0L);
        if (id == overridesEventId) {
            return;
        }
        JsonNode o = latest.map(e -> e.payload().get("overrides")).orElse(null);
        overrides = o == null ? new LinkedHashMap<>() : mapper.convertValue(o, LinkedHashMap.class);
        overridesEventId = id;
    }

    @SuppressWarnings("unchecked")
    private static SloConfig apply(SloConfig base, Map<String, Object> o) {
        SloConfig out = base;
        Object services = o.get("services");
        if (services instanceof Map<?, ?> sm) {
            for (Map.Entry<String, Object> e : ((Map<String, Object>) sm).entrySet()) {
                ServiceSlo cur = out.services().get(e.getKey());
                if (cur == null || !(e.getValue() instanceof Map<?, ?> v)) {
                    continue;   // a service removed from the file since the change was made
                }
                Map<String, Object> m = (Map<String, Object>) v;
                out = out.withService(new ServiceSlo(cur.service(), cur.edgePath(), cur.measuredAt(),
                        m.get("objective") instanceof Number n ? n.doubleValue() : cur.objective(),
                        m.get("window_days") instanceof Number n ? n.intValue() : cur.windowDays(),
                        m.get("budgeting_method") instanceof String s ? BudgetingMethod.parse(s) : cur.budgetingMethod(),
                        cur.requestsMetric(), cur.errorsMetric(), cur.failureOutcomes()));
            }
        }
        if (o.get("exclusions") instanceof Map<?, ?> em) {
            for (Map.Entry<String, Object> e : ((Map<String, Object>) em).entrySet()) {
                if (e.getValue() instanceof Boolean b) {
                    String id = e.getKey();
                    if (out.exclusions().stream().anyMatch(r -> r.id().equals(id))) {
                        out = out.withExclusionEnabled(id, b);
                    }
                }
            }
        }
        if (o.get("long_window_assumption") instanceof String s) {
            out = out.withLongWindowAssumption(LongWindowAssumption.parse(s));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> deepCopy(Map<String, Object> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        m.forEach((k, v) -> out.put(k, v instanceof Map<?, ?> inner ? deepCopy((Map<String, Object>) inner) : v));
        return out;
    }
}
