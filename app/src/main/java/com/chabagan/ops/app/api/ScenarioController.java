package com.chabagan.ops.app.api;

import com.chabagan.ops.app.ingest.FixtureFiles;
import com.chabagan.ops.app.ingest.ReplayService;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.DatasetRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Scenario files: list what can be replayed, replay one. No scenario-specific logic: behaviour comes from data. */
@RestController
public class ScenarioController {

    private final FixtureFiles files;
    private final ReplayService replay;
    private final DatasetRepository datasets;

    public ScenarioController(FixtureFiles files, ReplayService replay, DatasetRepository datasets) {
        this.files = files;
        this.replay = replay;
        this.datasets = datasets;
    }

    /** Loads any fixture under fixtures/ (Part I compact, corrected, advanced, variants). */
    @PostMapping("/scenarios/replay")
    public ReplayService.Result replay(@RequestParam("file") String file) {
        return replay.replay(file);
    }

    @GetMapping("/scenarios")
    public Map<String, Object> scenarios() {
        Map<String, DatasetInfo> loaded = datasets.all().stream()
                .collect(Collectors.toMap(d -> d.context().path(), Function.identity()));
        List<Map<String, Object>> out = new ArrayList<>();
        for (FixtureFiles.FixtureFile f : files.list()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("path", f.path());
            m.put("dataset_id", f.datasetId());
            m.put("replayable", f.replayable());
            f.index().ifPresent(i -> {
                m.put("scenario", i.id());
                m.put("title", i.title());
                m.put("requirements", i.requirements());
                m.put("expected_counts", i.counts());
            });
            DatasetInfo d = loaded.get(f.path());
            m.put("loaded", d != null);
            if (d != null) {
                m.put("loaded_counts", d.counts());
                m.put("last_replayed_at", d.lastReplayedAt());
            }
            out.add(m);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("fixtures_dir", files.root().toString());
        body.put("active_dataset", files.root().toString());
        body.put("scenarios", out);
        return body;
    }
}
