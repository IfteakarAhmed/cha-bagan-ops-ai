package com.chabagan.ops.app.api;

import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.DatasetRepository;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Resolves the {@code scenario=} parameter of every endpoint to one loaded dataset. Accepts the dataset id, the
 * fixture path, or a scenario label that matches exactly one loaded dataset. A label that matches several is
 * ambiguous (400, candidates listed); an unmatched value is unknown (404). It never picks "the closest".
 */
@Component
public class ScenarioResolver {

    private final DatasetRepository datasets;

    public ScenarioResolver(DatasetRepository datasets) {
        this.datasets = datasets;
    }

    public DatasetInfo resolve(String param) {
        if (param == null || param.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "missing_parameter", "Parameter 'scenario' is required",
                    Map.of("parameter", "scenario"));
        }
        String key = param.trim();
        String asPath = key.startsWith("fixtures/") ? key.substring("fixtures/".length()) : key;
        List<DatasetInfo> all = datasets.all();

        for (DatasetInfo d : all) {
            if (d.context().datasetId().equals(key)) {
                return d;
            }
        }
        for (DatasetInfo d : all) {
            if (d.context().path().equals(asPath)) {
                return d;
            }
        }
        List<DatasetInfo> byLabel = all.stream().filter(d -> key.equals(d.context().scenario())).toList();
        if (byLabel.size() == 1) {
            return byLabel.get(0);
        }
        if (byLabel.size() > 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ambiguous_scenario",
                    "Scenario label '" + key + "' matches several loaded datasets; use a dataset_id or a path",
                    Map.of("scenario", key, "candidates", byLabel.stream()
                            .map(d -> Map.of("dataset_id", d.context().datasetId(), "path", d.context().path())).toList()));
        }
        throw new ApiException(HttpStatus.NOT_FOUND, "unknown_scenario",
                "No loaded dataset matches '" + key + "'; replay its fixture first",
                Map.of("scenario", key, "loaded", all.stream().map(d -> d.context().datasetId()).toList()));
    }
}
