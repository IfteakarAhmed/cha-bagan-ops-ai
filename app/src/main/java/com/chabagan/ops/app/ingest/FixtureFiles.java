package com.chabagan.ops.app.ingest;

import com.chabagan.ops.app.api.ApiException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** The fixtures folder: path validation for replay and the list of available files. */
@Component
public class FixtureFiles {

    /** What an {@code index.json} says about a file: id, title and expected counts. */
    public record IndexEntry(String id, String title, List<String> requirements, Map<String, Object> counts) {
    }

    /** One fixture file. {@code replayable} is false for JSON files that are not telemetry fixtures. */
    public record FixtureFile(String path, String datasetId, boolean replayable, Optional<IndexEntry> index) {
    }

    private final AtomicReference<Path> configuredRoot;
    private final ObjectMapper mapper;

    public FixtureFiles(@Value("${ops.fixtures.dir}") String dir, ObjectMapper mapper) {
        this.configuredRoot = new AtomicReference<>(PathResolver.resolve(dir));
        this.mapper = mapper;
    }

    public Path root() {
        try {
            return configuredRoot.get().toRealPath();
        } catch (IOException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "fixtures_unavailable",
                    "The fixtures folder is not readable", Map.of("dir", configuredRoot.get().toString()));
        }
    }

    /**
     * Checks that a folder can replace the fixtures folder: absolute, readable, with an index.json whose listed files exist.
     * Throws a 400 {@code INVALID_INPUT} in plain words; changes nothing. Returns the real path.
     */
    public Path validateDataset(String path) {
        if (path == null || path.isBlank()) {
            throw badDataset("Enter the absolute path of the dataset folder.", path);
        }
        Path p;
        try {
            p = Path.of(path.trim());
        } catch (RuntimeException e) {
            throw badDataset("That is not a valid folder path.", path);
        }
        if (!p.isAbsolute()) {
            throw badDataset("Use an absolute path (starting with /), not a relative one.", path);
        }
        if (!Files.exists(p)) {
            throw badDataset("The folder does not exist: " + p, path);
        }
        if (!Files.isDirectory(p) || !Files.isReadable(p)) {
            throw badDataset("The path is not a readable folder: " + p, path);
        }
        Path dir;
        try {
            dir = p.toRealPath();
        } catch (IOException e) {
            throw badDataset("The folder cannot be read: " + p, path);
        }
        Path index = dir.resolve("index.json");
        if (!Files.isRegularFile(index) || !Files.isReadable(index)) {
            throw badDataset("The folder has no index.json. A dataset folder needs the same layout as fixtures/.", path);
        }
        JsonNode doc;
        try {
            doc = mapper.readTree(index.toFile());
        } catch (IOException e) {
            throw badDataset("index.json is not valid JSON.", path);
        }
        if (doc == null || !doc.isObject()) {
            throw badDataset("index.json must be a JSON object with a 'scenarios' list.", path);
        }
        int listed = 0;
        List<String> missing = new ArrayList<>();
        for (String section : List.of("scenarios", "variants")) {
            for (JsonNode e : doc.path(section)) {
                if (!e.hasNonNull("file")) {
                    throw badDataset("An entry in index.json '" + section + "' has no 'file'.", path);
                }
                listed++;
                Path f = dir.resolve(e.get("file").asText()).normalize();
                if (!f.startsWith(dir) || !Files.isRegularFile(f) || !Files.isReadable(f)) {
                    missing.add(e.get("file").asText());
                    continue;
                }
                try {
                    mapper.readTree(f.toFile());
                } catch (IOException ex) {
                    throw badDataset("The file '" + e.get("file").asText() + "' is not valid JSON.", path);
                }
            }
        }
        if (listed == 0) {
            throw badDataset("index.json lists no scenarios.", path);
        }
        if (!missing.isEmpty()) {
            throw badDataset("index.json lists files that are missing or unreadable: " + String.join(", ", missing), path);
        }
        return dir;
    }

    /** Makes a validated folder the one replay and the scenario list read from. */
    public void activate(Path dir) {
        configuredRoot.set(dir);
    }

    private static ApiException badDataset(String message, String path) {
        return new ApiException(HttpStatus.BAD_REQUEST, "invalid_dataset", message, Map.of("path", String.valueOf(path)));
    }

    /** Validates a path under the fixtures root; never follows {@code ..} or a symlink out of it. */
    public Path resolve(String file) {
        if (file == null || file.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "missing_parameter", "Parameter 'file' is required",
                    Map.of("parameter", "file"));
        }
        Path root = root();
        String rel = file.trim().replace('\\', '/');
        if (rel.startsWith("fixtures/")) {
            rel = rel.substring("fixtures/".length());
        }
        if (rel.indexOf('\0') >= 0 || !rel.endsWith(".json")) {
            throw invalid(file, "only .json files under fixtures/ can be replayed");
        }
        Path p = root.resolve(rel).normalize();
        if (!p.startsWith(root)) {
            throw invalid(file, "the path must stay under fixtures/");
        }
        if (!Files.isRegularFile(p)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "unknown_fixture", "No fixture file at that path",
                    Map.of("file", file));
        }
        try {
            Path real = p.toRealPath();
            if (!real.startsWith(root)) {
                throw invalid(file, "the path must stay under fixtures/");
            }
            return real;
        } catch (IOException e) {
            throw new ApiException(HttpStatus.NOT_FOUND, "unknown_fixture", "No fixture file at that path",
                    Map.of("file", file));
        }
    }

    public String relative(Path file) {
        return root().relativize(file).toString().replace('\\', '/');
    }

    /** Every {@code .json} under the root except index files, with index metadata where an index lists it. */
    public List<FixtureFile> list() {
        Path root = root();
        Map<String, IndexEntry> index = new HashMap<>();
        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(Files::isRegularFile).filter(p -> p.getFileName().toString().endsWith(".json")).sorted()
                    .forEach(p -> {
                        if (p.getFileName().toString().equals("index.json")) {
                            readIndex(root, p, index);
                        } else {
                            files.add(p);
                        }
                    });
        } catch (IOException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "fixtures_unavailable",
                    "The fixtures folder cannot be listed", Map.of("dir", root.toString()));
        }
        List<FixtureFile> out = new ArrayList<>();
        for (Path p : files) {
            String rel = relative(p);
            out.add(new FixtureFile(rel, DatasetId.fromPath(rel), isTelemetryFixture(p), Optional.ofNullable(index.get(rel))));
        }
        return out;
    }

    private void readIndex(Path root, Path indexFile, Map<String, IndexEntry> out) {
        try {
            JsonNode doc = mapper.readTree(indexFile.toFile());
            Path dir = indexFile.getParent();
            for (String section : List.of("scenarios", "variants")) {
                for (JsonNode e : doc.path(section)) {
                    if (!e.hasNonNull("file")) {
                        continue;
                    }
                    String rel = root.relativize(dir.resolve(e.get("file").asText()).normalize()).toString().replace('\\', '/');
                    List<String> reqs = new ArrayList<>();
                    e.path("requirements").forEach(r -> reqs.add(r.asText()));
                    if (e.hasNonNull("requirement")) {
                        reqs.add(e.get("requirement").asText());
                    }
                    Map<String, Object> counts = e.has("counts")
                            ? mapper.convertValue(e.get("counts"), new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
                            })
                            : Map.of();
                    out.put(rel, new IndexEntry(e.path("id").asText(null), e.path("title").asText(null), reqs, counts));
                }
            }
        } catch (IOException | RuntimeException e) {
            // an unreadable index only means less metadata
        }
    }

    /** Reads only the top-level keys (streaming), so listing stays cheap. */
    private boolean isTelemetryFixture(Path p) {
        try (JsonParser parser = mapper.getFactory().createParser(p.toFile())) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return false;
            }
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String name = parser.currentName();
                parser.nextToken();
                parser.skipChildren();
                if (FixtureDecoder.SECTIONS.contains(name)) {
                    return true;
                }
            }
            return false;
        } catch (IOException e) {
            return false;
        }
    }

    private static ApiException invalid(String file, String why) {
        return new ApiException(HttpStatus.BAD_REQUEST, "invalid_path", why, Map.of("file", file));
    }
}
