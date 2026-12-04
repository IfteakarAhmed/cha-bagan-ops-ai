package com.chabagan.ops.app.api;

import com.chabagan.ops.app.slo.IndicatorService;
import com.chabagan.ops.app.slo.SloConfigService;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.core.slo.SloConfig;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** R1 for one stored dataset, computed from its stored request rows and metric series. */
@RestController
public class IndicatorController {

    private final ScenarioResolver resolver;
    private final SloConfigService config;
    private final IndicatorService indicators;

    public IndicatorController(ScenarioResolver resolver, SloConfigService config, IndicatorService indicators) {
        this.resolver = resolver;
        this.config = config;
        this.indicators = indicators;
    }

    @GetMapping("/scenarios/{scenarioId}/indicator")
    public Map<String, Object> indicator(@PathVariable String scenarioId,
            @RequestParam(name = "service", required = false) String service,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        DatasetInfo d = resolver.resolve(scenarioId);
        SloConfig cfg = config.current();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dataset_id", d.context().datasetId());
        body.put("scenario", d.context().scenario());
        body.put("reading", d.context().reading());
        body.put("decision_time", d.context().now());
        body.put("window_start", d.context().windowStart());
        body.put("window_end", d.context().windowEnd());
        body.put("long_window_assumption", cfg.longWindowAssumption().text());
        body.put("services", indicators.indicators(d, cfg, service, Actor.of(actor, role),
                IndicatorService.TRIGGER_REQUEST, false));
        return body;
    }
}
