package com.chabagan.ops.app.ingest;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.ingest.directory.Directory;
import com.chabagan.ops.app.ingest.directory.DirectoryService;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.app.store.DatasetRepository;
import com.chabagan.ops.app.store.ObservationStore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Loads a fixture file into the observation store.
 * Same file content and same directory: no-op ("unchanged"). Changed content or directory: the dataset is
 * replaced in one transaction ("replaced"). Otherwise "loaded". Nothing is stored when the file is rejected.
 */
@Service
public class ReplayService {

    /** What replay did and what the dataset holds. */
    public record Result(
            String datasetId,
            String file,
            String scenario,
            String title,
            String reading,
            String format,
            String status,
            String reason,
            Map<String, Integer> counts,
            Map<String, Integer> duplicatesDropped,
            Map<String, Integer> flags,
            List<String> unknownServices,
            String directorySource,
            Instant windowStart,
            Instant windowEnd,
            Instant now) {
    }

    private final FixtureFiles files;
    private final FixtureDecoder decoder;
    private final DirectoryService directory;
    private final ObservationStore store;
    private final DatasetRepository datasets;
    private final ActiveScenario active;
    private final ObjectMapper mapper;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public ReplayService(FixtureFiles files, FixtureDecoder decoder, DirectoryService directory, ObservationStore store,
            DatasetRepository datasets, ActiveScenario active, ObjectMapper mapper, JdbcTemplate jdbc,
            PlatformTransactionManager tm) {
        this.files = files;
        this.decoder = decoder;
        this.directory = directory;
        this.store = store;
        this.datasets = datasets;
        this.active = active;
        this.mapper = mapper;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(tm);
    }

    public Result replay(String file) {
        Path path = files.resolve(file);
        String rel = files.relative(path);
        String datasetId = DatasetId.fromPath(rel);

        byte[] bytes;
        try {
            bytes = Files.readAllBytes(path);
        } catch (IOException e) {
            throw new ApiException(HttpStatus.NOT_FOUND, "unknown_fixture", "The fixture file cannot be read",
                    Map.of("file", rel));
        }
        String sha = sha256(bytes);
        JsonNode root;
        try {
            root = mapper.readTree(bytes);
        } catch (IOException e) {
            String why = e instanceof JsonProcessingException jpe ? jpe.getOriginalMessage() : e.getMessage();
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_fixture",
                    "The file is not valid JSON", Map.of("file", rel, "reason", String.valueOf(why)));
        }
        Directory dir = decoder.effectiveDirectory(root, directory.current());

        String[] outcome = new String[2]; // status, reason
        DatasetInfo info = tx.execute(status -> {
            // one replay of a dataset at a time
            jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtext(?))", datasetId);
            var existing = datasets.state(datasetId);
            if (existing.isPresent() && !existing.get().path().equals(rel)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "dataset_id_conflict",
                        "Another fixture file already has this dataset id",
                        Map.of("dataset_id", datasetId, "loaded_path", existing.get().path(), "path", rel));
            }
            if (existing.isPresent() && existing.get().contentSha256().equals(sha)
                    && existing.get().directoryFingerprint().equals(dir.fingerprint())) {
                datasets.touch(datasetId);
                outcome[0] = "unchanged";
                return datasets.find(datasetId).orElseThrow();
            }
            FixtureDecoder.Decoded decoded;
            try {
                decoded = decoder.decode(datasetId, rel, root, dir);
            } catch (FixtureException e) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_fixture", e.getMessage(),
                        Map.of("file", rel));
            }
            store.replace(rel, sha, decoded);
            if (existing.isEmpty()) {
                outcome[0] = "loaded";
            } else {
                outcome[0] = "replaced";
                outcome[1] = existing.get().contentSha256().equals(sha) ? "directory_changed" : "content_changed";
            }
            return datasets.find(datasetId).orElseThrow();
        });

        active.set(info.context().now());
        var c = info.context();
        return new Result(c.datasetId(), c.path(), c.scenario(), c.title(), c.reading(), info.format(), outcome[0],
                outcome[1], info.counts(), info.duplicatesDropped(), info.flagCounts(), info.unknownServices(),
                info.directorySource(), c.windowStart(), c.windowEnd(), c.now());
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
