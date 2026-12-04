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

    private final Path configuredRoot;
    private final ObjectMapper mapper;

    public FixtureFiles(@Value("${ops.fixtures.dir}") String dir, ObjectMapper mapper) {
        this.configuredRoot = PathResolver.resolve(dir);
        this.mapper = mapper;
    }

    public Path root() {
        try {
            return configuredRoot.toRealPath();
        } catch (IOException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "fixtures_unavailable",
                    "The fixtures folder is not readable", Map.of("dir", configuredRoot.toString()));
        }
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
