package com.chabagan.ops.app.api;

import com.chabagan.ops.app.slo.IndicatorService;
import com.chabagan.ops.app.slo.SloConfigService;
import com.chabagan.ops.app.slo.SloView;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.core.slo.BudgetingMethod;
import com.chabagan.ops.core.slo.LongWindowAssumption;
import com.chabagan.ops.core.slo.SloConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** The SLO configuration: read it, change it, and see every stored dataset recomputed without a re-ingest. */
@RestController
public class SloController {

    private static final Set<String> FIELDS = Set.of("service", "objective", "window_days", "budgeting_method",
            "exclusions", "long_window_assumption");

    private final SloConfigService config;
    private final IndicatorService indicators;

    public SloController(SloConfigService config, IndicatorService indicators) {
        this.config = config;
        this.indicators = indicators;
    }

    @GetMapping("/slo")
    public Map<String, Object> get() {
        Map<String, Object> body = SloView.full(config.current());
        body.put("config_file", config.file().toString());
        body.put("last_change_event_id", config.changeEventId() == 0 ? null : config.changeEventId());
        return body;
    }

    /**
     * Partial update. Optional {@code service} limits objective, window_days and budgeting_method to one service
     * (default: every configured service). Validation order: field presence and type, identifier resolution, then
     * the change itself. The response carries the stored datasets recomputed under the new configuration.
     */
    @PutMapping("/slo")
    public Map<String, Object> put(@RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        SloConfigService.Patch patch = parse(body);
        Actor who = Actor.of(actor, role);
        SloConfig updated = config.update(patch, who);
        Map<String, Object> out = SloView.full(updated);
        out.put("last_change_event_id", config.changeEventId());
        out.put("recomputed", indicators.recomputeAll(updated, who));
        return out;
    }

    private static SloConfigService.Patch parse(Map<String, Object> body) {
        if (body == null || body.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "empty_update", "Nothing to change: send at least one of "
                    + FIELDS.stream().sorted().toList(), Map.of("fields", FIELDS.stream().sorted().toList()));
        }
        for (String k : body.keySet()) {
            if (!FIELDS.contains(k)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "unknown_field", "Unknown field '" + k + "'",
                        Map.of("field", k, "allowed", FIELDS.stream().sorted().toList()));
            }
        }
        String service = text(body, "service");
        Double objective = null;
        if (body.containsKey("objective")) {
            if (!(body.get("objective") instanceof Number n)) {
                throw bad("objective", "must be a number between 0 and 1");
            }
            objective = n.doubleValue();
            if (!(objective > 0.0 && objective < 1.0)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_value",
                        "objective must be between 0 and 1 (exclusive), got " + objective, Map.of("field", "objective"));
            }
        }
        Integer windowDays = null;
        if (body.containsKey("window_days")) {
            if (!(body.get("window_days") instanceof Integer n) || n <= 0) {
                throw bad("window_days", "must be a positive integer");
            }
            windowDays = n;
        }
        String method = text(body, "budgeting_method");
        String assumption = text(body, "long_window_assumption");
        try {
            if (method != null) {
                BudgetingMethod.parse(method);
            }
            if (assumption != null) {
                LongWindowAssumption.parse(assumption);
            }
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_value", e.getMessage(), Map.of());
        }
        Map<String, Boolean> exclusions = null;
        if (body.containsKey("exclusions")) {
            if (!(body.get("exclusions") instanceof Map<?, ?> m)) {
                throw bad("exclusions", "must be an object of rule id to true/false");
            }
            exclusions = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!(e.getValue() instanceof Boolean b)) {
                    throw bad("exclusions." + e.getKey(), "must be true or false");
                }
                exclusions.put(String.valueOf(e.getKey()), b);
            }
        }
        return new SloConfigService.Patch(service, objective, windowDays, method, exclusions, assumption);
    }

    private static String text(Map<String, Object> body, String key) {
        if (!body.containsKey(key)) {
            return null;
        }
        if (!(body.get(key) instanceof String s) || s.isBlank()) {
            throw bad(key, "must be a non-empty string");
        }
        return s;
    }

    private static ApiException bad(String field, String why) {
        return new ApiException(HttpStatus.BAD_REQUEST, "invalid_field", "Field '" + field + "' " + why,
                Map.of("field", field));
    }
}
