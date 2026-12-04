package com.chabagan.ops.app.store;

import com.chabagan.ops.core.observe.ScenarioCatalog;
import com.chabagan.ops.core.observe.ScenarioContext;
import com.chabagan.ops.core.observe.ServiceInfo;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Reads dataset metadata. Also the {@link ScenarioCatalog} the pipeline uses. */
@Repository
public class DatasetRepository implements ScenarioCatalog {

    /** What replay needs to decide between no-op and replace. */
    public record State(String path, String contentSha256, String directoryFingerprint) {
    }

    private static final String COLUMNS = """
            dataset_id, path, scenario, title, reading, format, window_start, window_end, step_seconds,
            decision_time, context, counts, duplicates_dropped, flag_counts, unknown_services,
            loaded_at, last_replayed_at""";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public DatasetRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public Optional<State> state(String datasetId) {
        return jdbc.query("SELECT path, content_sha256, directory_fingerprint FROM datasets WHERE dataset_id = ?",
                (rs, n) -> new State(rs.getString(1), rs.getString(2), rs.getString(3)), datasetId).stream().findFirst();
    }

    public void touch(String datasetId) {
        jdbc.update("UPDATE datasets SET last_replayed_at = clock_timestamp() WHERE dataset_id = ?", datasetId);
    }

    public Optional<DatasetInfo> find(String datasetId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM datasets WHERE dataset_id = ?", this::info, datasetId)
                .stream().findFirst();
    }

    public List<DatasetInfo> all() {
        return jdbc.query("SELECT " + COLUMNS + " FROM datasets ORDER BY loaded_at, dataset_id", this::info);
    }

    /** "Now" of the most recently replayed dataset: its decision time, else its window end. */
    public Optional<Instant> latestNow() {
        return jdbc.query("""
                SELECT COALESCE(decision_time, window_end) FROM datasets
                ORDER BY last_replayed_at DESC LIMIT 1""", (rs, n) -> Rows.instant(rs, "coalesce")).stream()
                .filter(java.util.Objects::nonNull).findFirst();
    }

    public long count(ObservationKind kind, String datasetId) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM " + kind.table() + " WHERE dataset_id = ?", Long.class, datasetId);
        return n == null ? 0 : n;
    }

    @Override
    public Optional<ScenarioContext> context(String datasetId) {
        return find(datasetId).map(DatasetInfo::context);
    }

    @Override
    public List<ScenarioContext> loaded() {
        return all().stream().map(DatasetInfo::context).toList();
    }

    @SuppressWarnings("unchecked")
    private DatasetInfo info(ResultSet rs, int n) throws SQLException {
        Map<String, Object> ctx = Rows.map(mapper, rs, "context");
        List<ServiceInfo> services = new ArrayList<>();
        for (Object o : (List<Object>) ctx.getOrDefault("services", List.of())) {
            Map<String, Object> m = (Map<String, Object>) o;
            services.add(new ServiceInfo((String) m.get("id"), (String) m.get("name"), (String) m.get("owner"),
                    (Boolean) m.get("edge_path"), true));
        }
        ScenarioContext sc = new ScenarioContext(rs.getString("dataset_id"), rs.getString("path"),
                rs.getString("scenario"), rs.getString("title"), rs.getString("reading"),
                Rows.instant(rs, "window_start"), Rows.instant(rs, "window_end"),
                rs.getObject("step_seconds", Integer.class), Rows.instant(rs, "decision_time"), services,
                (List<Object>) ctx.getOrDefault("edge_path", List.of()), (String) ctx.get("declared_emergency_pattern"),
                (Map<String, Object>) ctx.getOrDefault("facts", Map.of()));
        return new DatasetInfo(sc, rs.getString("format"), (String) ctx.get("directory_source"),
                Rows.intMap(mapper, rs, "counts"), Rows.intMap(mapper, rs, "duplicates_dropped"),
                Rows.intMap(mapper, rs, "flag_counts"), Rows.stringList(rs, "unknown_services"),
                Rows.instant(rs, "loaded_at"), Rows.instant(rs, "last_replayed_at"));
    }
}
