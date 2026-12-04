package com.chabagan.ops.app.ingest;

import java.nio.file.Files;
import java.nio.file.Path;

/** Resolves a configured relative path against the working directory, then its parents (app/ vs repo root). */
public final class PathResolver {

    private PathResolver() {
    }

    public static Path resolve(String configured) {
        Path p = Path.of(configured);
        if (p.isAbsolute()) {
            return p;
        }
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 4 && dir != null; i++, dir = dir.getParent()) {
            Path candidate = dir.resolve(p);
            if (Files.exists(candidate)) {
                return candidate;
            }
        }
        return Path.of("").toAbsolutePath().resolve(p);
    }
}
