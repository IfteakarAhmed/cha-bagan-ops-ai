package com.chabagan.ops.app.ingest;

/**
 * Short stable dataset id from a fixture's path relative to the fixtures root:
 * {@code corrected/scenario-A.compact.json} becomes {@code corrected-scenario-A}.
 */
public final class DatasetId {

    private DatasetId() {
    }

    public static String fromPath(String relativePath) {
        String s = relativePath.replace('\\', '/');
        if (s.endsWith(".json")) {
            s = s.substring(0, s.length() - ".json".length());
        }
        if (s.endsWith(".compact")) {
            s = s.substring(0, s.length() - ".compact".length());
        }
        s = s.replaceAll("[^A-Za-z0-9._]+", "-").replaceAll("^-+|-+$", "");
        return s.isEmpty() ? "dataset" : s;
    }
}
