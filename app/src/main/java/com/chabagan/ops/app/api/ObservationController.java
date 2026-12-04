package com.chabagan.ops.app.api;

import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.DatasetRepository;
import com.chabagan.ops.app.store.ObservationKind;
import com.chabagan.ops.core.observe.ChangeEventSource;
import com.chabagan.ops.core.observe.LogQuery;
import com.chabagan.ops.core.observe.MetricsQuery;
import com.chabagan.ops.core.observe.TraceQuery;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Stored observations of one dataset, by kind. Reads through the telemetry ports. */
@RestController
public class ObservationController {

    private static final int MAX_LIMIT = 1000;

    private final ScenarioResolver resolver;
    private final DatasetRepository datasets;
    private final MetricsQuery metrics;
    private final LogQuery logs;
    private final TraceQuery traces;
    private final ChangeEventSource changes;

    public ObservationController(ScenarioResolver resolver, DatasetRepository datasets, MetricsQuery metrics,
            LogQuery logs, TraceQuery traces, ChangeEventSource changes) {
        this.resolver = resolver;
        this.datasets = datasets;
        this.metrics = metrics;
        this.logs = logs;
        this.traces = traces;
        this.changes = changes;
    }

    @GetMapping("/observations")
    public Map<String, Object> observations(@RequestParam("scenario") String scenario, @RequestParam("kind") String kindParam,
            @RequestParam(name = "limit", defaultValue = "100") int limit,
            @RequestParam(name = "offset", defaultValue = "0") int offset) {
        // validation order: presence/type, then identifier resolution
        ObservationKind kind = ObservationKind.fromParam(kindParam).orElseThrow(() -> new ApiException(
                HttpStatus.BAD_REQUEST, "invalid_parameter", "Unknown kind '" + kindParam + "'",
                Map.of("parameter", "kind", "allowed", Arrays.stream(ObservationKind.values()).map(ObservationKind::param).toList())));
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_parameter",
                    "limit must be between 1 and " + MAX_LIMIT, Map.of("parameter", "limit"));
        }
        if (offset < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_parameter", "offset must not be negative",
                    Map.of("parameter", "offset"));
        }
        DatasetInfo d = resolver.resolve(scenario);
        String id = d.context().datasetId();
        List<?> items = switch (kind) {
            case REQUEST -> metrics.requests(id, null, null, limit, offset);
            case METRIC -> metrics.samples(id, null, null, null, limit, offset);
            case LOG -> logs.logs(id, null, null, null, limit, offset);
            case SPAN -> traces.spans(id, null, null, limit, offset);
            case REVISION -> changes.configRevisions(id, null, limit, offset);
            case CHANGE -> changes.changeEvents(id, null, null, null, limit, offset);
        };
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dataset_id", id);
        body.put("kind", kind.param());
        body.put("total", datasets.count(kind, id));
        body.put("limit", limit);
        body.put("offset", offset);
        body.put("items", items);
        return body;
    }
}
