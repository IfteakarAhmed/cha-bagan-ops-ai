package com.chabagan.ops.app.ingest.directory;

import com.chabagan.ops.app.ingest.PathResolver;
import com.chabagan.ops.core.observe.ServiceInfo;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Loads the service/object directory from a configurable file (ops.directory.path) and re-reads it whenever the
 * file changes, so edits apply without a restart. A broken edit keeps the last good directory and logs the error;
 * a missing or broken file at startup is a startup failure.
 */
@Component
public class DirectoryService {

    private static final Logger log = LoggerFactory.getLogger(DirectoryService.class);

    private final Path file;
    private Directory current;
    private long loadedModified = -1;
    private long loadedSize = -1;

    public DirectoryService(@Value("${ops.directory.path}") String configuredPath) {
        this.file = PathResolver.resolve(configuredPath);
        try {
            load();
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Cannot load service directory " + file + ": " + e.getMessage(), e);
        }
    }

    public Path file() {
        return file;
    }

    /** The current directory; picks up a changed file first. */
    public synchronized Directory current() {
        try {
            long modified = Files.getLastModifiedTime(file).toMillis();
            long size = Files.size(file);
            if (modified != loadedModified || size != loadedSize) {
                load();
                log.info("Service directory reloaded from {}", file);
            }
        } catch (IOException | RuntimeException e) {
            log.error("Service directory {} not reloaded, keeping the last good one: {}", file, e.getMessage());
        }
        return current;
    }

    @SuppressWarnings("unchecked")
    private void load() throws IOException {
        long modified = Files.getLastModifiedTime(file).toMillis();
        long size = Files.size(file);
        Map<String, Object> doc;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Object parsed = new Yaml(new SafeConstructor(new LoaderOptions())).load(r);
            if (!(parsed instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("top level must be a mapping with 'services' and 'objects'");
            }
            doc = (Map<String, Object>) m;
        }
        List<ServiceInfo> services = new ArrayList<>();
        for (Object o : list(doc, "services")) {
            Map<String, Object> m = (Map<String, Object>) o;
            String id = required(m, "id", "services");
            services.add(new ServiceInfo(id, str(m.get("name")), str(m.get("owner")),
                    m.get("edge_path") instanceof Boolean b ? b : null, true));
        }
        List<Directory.DirObject> objects = new ArrayList<>();
        for (Object o : list(doc, "objects")) {
            Map<String, Object> m = (Map<String, Object>) o;
            objects.add(new Directory.DirObject(required(m, "kind", "objects"), required(m, "name", "objects"),
                    required(m, "repository", "objects"), required(m, "path", "objects"), str(m.get("applies_to"))));
        }
        this.current = Directory.of(services, objects);
        this.loadedModified = modified;
        this.loadedSize = size;
    }

    private static List<?> list(Map<String, Object> doc, String key) {
        Object v = doc.get(key);
        if (v == null) {
            return List.of();
        }
        if (!(v instanceof List<?> l)) {
            throw new IllegalArgumentException("'" + key + "' must be a list");
        }
        return l;
    }

    private static String required(Map<String, Object> m, String key, String section) {
        Object v = m.get(key);
        if (v == null || v.toString().isBlank()) {
            throw new IllegalArgumentException("every entry in '" + section + "' needs '" + key + "'");
        }
        return v.toString();
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
