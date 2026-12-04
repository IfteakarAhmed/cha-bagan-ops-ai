package com.chabagan.ops.app.api;

import com.chabagan.ops.app.ingest.directory.DirectoryService;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.DatasetRepository;
import com.chabagan.ops.core.observe.ChangeEvent;
import com.chabagan.ops.core.observe.ChangeEventSource;
import com.chabagan.ops.core.observe.ConfigRevision;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Configuration revisions and change events for one repository path. Path matching is exact. */
@RestController
public class RevisionController {

    private static final int LIMIT = 1000;

    private final ScenarioResolver resolver;
    private final DatasetRepository datasets;
    private final ChangeEventSource changes;
    private final DirectoryService directory;

    public RevisionController(ScenarioResolver resolver, DatasetRepository datasets, ChangeEventSource changes,
            DirectoryService directory) {
        this.resolver = resolver;
        this.datasets = datasets;
        this.changes = changes;
        this.directory = directory;
    }

    @GetMapping("/revisions")
    public Map<String, Object> revisions(@RequestParam("path") String path,
            @RequestParam(name = "scenario", required = false) String scenario) {
        if (path.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "missing_parameter", "Parameter 'path' is required",
                    Map.of("parameter", "path"));
        }
        List<DatasetInfo> scope = scenario == null || scenario.isBlank() ? datasets.all() : List.of(resolver.resolve(scenario));
        boolean explicit = scenario != null && !scenario.isBlank();
        List<Map<String, Object>> results = new ArrayList<>();
        for (DatasetInfo d : scope) {
            String id = d.context().datasetId();
            List<ConfigRevision> revisions = changes.configRevisions(id, path, LIMIT, 0);
            List<ChangeEvent> events = changes.changeEvents(id, path, null, null, LIMIT, 0);
            if (explicit || !revisions.isEmpty() || !events.isEmpty()) {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("dataset_id", id);
                r.put("revisions", revisions);
                r.put("change_events", events);
                results.add(r);
            }
        }
        boolean known = directory.current().knowsPath(path);
        boolean anyHit = results.stream().anyMatch(r -> !((List<?>) r.get("revisions")).isEmpty()
                || !((List<?>) r.get("change_events")).isEmpty());
        if (!known && !anyHit) {
            throw new ApiException(HttpStatus.NOT_FOUND, "unknown_path",
                    "No repository path '" + path + "' is known or has any revision; nothing is matched by similarity",
                    Map.of("path", path));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("path", path);
        body.put("known_object", known);
        body.put("results", results);
        return body;
    }
}
