package com.chabagan.ops.app.store;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Checks that evidence ids name stored records of one dataset: metric series, log lines, trace spans. */
@Repository
public class EvidenceLookup {

    private final JdbcTemplate jdbc;

    public EvidenceLookup(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The ids that are not a stored metric series, log line or span of the dataset. */
    public List<String> unresolved(String datasetId, Collection<String> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        String[] arr = ids.toArray(String[]::new);
        Set<String> found = new HashSet<>(jdbc.queryForList("""
                SELECT series_id FROM metric_series WHERE dataset_id = ? AND series_id = ANY (?)
                UNION SELECT id FROM log_lines WHERE dataset_id = ? AND id = ANY (?)
                UNION SELECT id FROM trace_spans WHERE dataset_id = ? AND id = ANY (?)""", String.class,
                datasetId, arr, datasetId, arr, datasetId, arr));
        List<String> out = new ArrayList<>();
        for (String id : ids) {
            if (!found.contains(id)) {
                out.add(id);
            }
        }
        return out;
    }
}
