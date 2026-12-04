package com.chabagan.ops.app.api;

import com.chabagan.ops.app.ingest.directory.DirectoryService;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.DatasetRepository;
import com.chabagan.ops.core.observe.ServiceInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The service directory (owning team, edge-path membership), plus services seen in loaded telemetry that the
 * directory does not list. Those are reported as unknown, with no owner or edge-path claim.
 */
@RestController
public class ServiceController {

    /** One entry in the response; {@code observedIn} lists dataset ids and is set for unknown services. */
    public record ServiceEntry(String id, String name, String owner, Boolean edgePath, boolean known,
            List<String> observedIn) {
    }

    private final ScenarioResolver resolver;
    private final DatasetRepository datasets;
    private final DirectoryService directory;

    public ServiceController(ScenarioResolver resolver, DatasetRepository datasets, DirectoryService directory) {
        this.resolver = resolver;
        this.datasets = datasets;
        this.directory = directory;
    }

    @GetMapping("/services")
    public Map<String, Object> services(@RequestParam(name = "scenario", required = false) String scenario) {
        List<ServiceEntry> out = new ArrayList<>();
        Map<String, List<String>> unknown = new TreeMap<>();
        String source;
        String datasetId = null;
        if (scenario == null || scenario.isBlank()) {
            source = "config";
            for (ServiceInfo s : directory.current().services()) {
                out.add(new ServiceEntry(s.id(), s.name(), s.owner(), s.edgePath(), true, null));
            }
            for (DatasetInfo d : datasets.all()) {
                d.unknownServices().forEach(u -> unknown.computeIfAbsent(u, k -> new ArrayList<>()).add(d.context().datasetId()));
            }
        } else {
            DatasetInfo d = resolver.resolve(scenario);
            datasetId = d.context().datasetId();
            String id = datasetId;
            source = d.directorySource();
            for (ServiceInfo s : d.context().services()) {
                out.add(new ServiceEntry(s.id(), s.name(), s.owner(), s.edgePath(), true, null));
            }
            d.unknownServices().forEach(u -> unknown.computeIfAbsent(u, k -> new ArrayList<>()).add(id));
        }
        unknown.forEach((id, in) -> out.add(new ServiceEntry(id, null, null, null, false, in)));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dataset_id", datasetId);
        body.put("directory_source", source);
        body.put("services", out);
        return body;
    }
}
