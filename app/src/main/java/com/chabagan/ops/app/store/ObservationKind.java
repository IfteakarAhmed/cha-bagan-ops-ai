package com.chabagan.ops.app.store;

import java.util.Arrays;
import java.util.Optional;

/** The kinds of stored observation, as named in {@code GET /observations?kind=}. */
public enum ObservationKind {
    REQUEST("request", "request_observations"),
    METRIC("metric", "metric_samples"),
    LOG("log", "log_lines"),
    SPAN("span", "trace_spans"),
    REVISION("revision", "config_revisions"),
    CHANGE("change", "change_events");

    private final String param;
    private final String table;

    ObservationKind(String param, String table) {
        this.param = param;
        this.table = table;
    }

    public String param() {
        return param;
    }

    /** Table name; a fixed constant, never user input. */
    public String table() {
        return table;
    }

    public static Optional<ObservationKind> fromParam(String p) {
        return Arrays.stream(values()).filter(k -> k.param.equals(p)).findFirst();
    }
}
