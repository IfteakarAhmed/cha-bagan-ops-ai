package com.chabagan.ops.core.observe;

import java.util.List;
import java.util.Optional;

/** The replayed datasets and what each says about itself. */
public interface ScenarioCatalog {
    Optional<ScenarioContext> context(String datasetId);

    List<ScenarioContext> loaded();
}
