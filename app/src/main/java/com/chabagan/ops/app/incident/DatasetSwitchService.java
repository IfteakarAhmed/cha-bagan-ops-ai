package com.chabagan.ops.app.incident;

import com.chabagan.ops.app.ingest.FixtureFiles;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;

/** POST /admin/dataset: validate a folder, then reset exactly like /admin/reset and switch the fixtures source. */
@Service
public class DatasetSwitchService {

    private final FixtureFiles files;
    private final AdminResetService reset;

    public DatasetSwitchService(FixtureFiles files, AdminResetService reset) {
        this.files = files;
        this.reset = reset;
    }

    /** Validation happens first: a bad folder leaves the dataset and all state untouched. */
    public synchronized Map<String, Object> load(String path) {
        Path dir = files.validateDataset(path);
        reset.reset();
        files.activate(dir);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("active_dataset", dir.toString());
        out.put("reset", true);
        return out;
    }
}
