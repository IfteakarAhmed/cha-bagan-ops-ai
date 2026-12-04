package com.chabagan.ops.app.attribution;

import com.chabagan.ops.app.ingest.PathResolver;
import com.chabagan.ops.core.attribution.AttributionConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * The attribution configuration from a configurable file (ops.attribution.path), re-read when the file changes. A
 * broken edit keeps the last good configuration and logs the error; a missing or broken file at startup fails startup.
 */
@Service
public class AttributionConfigService {

    private static final Logger log = LoggerFactory.getLogger(AttributionConfigService.class);

    private final Path file;
    private AttributionConfig current;
    private long loadedModified = -1;
    private long loadedSize = -1;

    public AttributionConfigService(@Value("${ops.attribution.path}") String configuredPath) {
        this.file = PathResolver.resolve(configuredPath);
        try {
            load();
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Cannot load attribution configuration " + file + ": " + e.getMessage(), e);
        }
    }

    public Path file() {
        return file;
    }

    public synchronized AttributionConfig current() {
        try {
            if (Files.getLastModifiedTime(file).toMillis() != loadedModified || Files.size(file) != loadedSize) {
                load();
                log.info("Attribution configuration reloaded from {}", file);
            }
        } catch (IOException | RuntimeException e) {
            log.error("Attribution configuration {} not reloaded, keeping the last good one: {}", file, e.getMessage());
        }
        return current;
    }

    private void load() throws IOException {
        long modified = Files.getLastModifiedTime(file).toMillis();
        long size = Files.size(file);
        current = AttributionConfigLoader.load(file);
        loadedModified = modified;
        loadedSize = size;
    }
}
