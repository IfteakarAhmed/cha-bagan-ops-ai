package com.chabagan.ops.app.safety;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A value read from one or more files and re-read when any of them changes (modified time or size). A broken edit
 * keeps the last good value and logs the error; a broken file at startup fails startup.
 */
final class ReloadingConfig<T> {

    interface Loader<T> {
        T load(List<Path> files) throws IOException;
    }

    private static final Logger log = LoggerFactory.getLogger(ReloadingConfig.class);

    private final List<Path> files;
    private final Loader<T> loader;
    private T current;
    private String stamp;

    ReloadingConfig(List<Path> files, Loader<T> loader, String what) {
        this.files = files;
        this.loader = loader;
        try {
            current = loader.load(files);
            stamp = stamp();
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Cannot load " + what + " configuration " + files + ": " + e.getMessage(), e);
        }
    }

    synchronized T current() {
        try {
            String now = stamp();
            if (!now.equals(stamp)) {
                current = loader.load(files);
                stamp = now;
                log.info("Configuration reloaded from {}", files);
            }
        } catch (IOException | RuntimeException e) {
            log.error("Configuration {} not reloaded, keeping the last good one: {}", files, e.getMessage());
        }
        return current;
    }

    private String stamp() throws IOException {
        StringBuilder sb = new StringBuilder();
        for (Path f : files) {
            sb.append(Files.getLastModifiedTime(f).toMillis()).append(':').append(Files.size(f)).append(';');
        }
        return sb.toString();
    }
}
