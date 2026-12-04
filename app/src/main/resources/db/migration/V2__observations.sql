-- Observation store (P1). One dataset per replayed fixture file; every child row carries dataset_id and
-- cascades on dataset replacement. `events` (append-only) is not touched by replay.
CREATE TABLE datasets (
    dataset_id            text        PRIMARY KEY,
    path                  text        NOT NULL UNIQUE,
    scenario              text,
    title                 text,
    reading               text,
    format                text        NOT NULL,
    content_sha256        text        NOT NULL,
    directory_fingerprint text        NOT NULL,
    window_start          timestamptz,
    window_end            timestamptz,
    step_seconds          integer,
    decision_time         timestamptz,
    context               jsonb       NOT NULL DEFAULT '{}'::jsonb,
    counts                jsonb       NOT NULL DEFAULT '{}'::jsonb,
    duplicates_dropped    jsonb       NOT NULL DEFAULT '{}'::jsonb,
    flag_counts           jsonb       NOT NULL DEFAULT '{}'::jsonb,
    unknown_services      text[]      NOT NULL DEFAULT '{}',
    loaded_at             timestamptz NOT NULL,
    last_replayed_at      timestamptz NOT NULL
);

CREATE TABLE request_observations (
    dataset_id     text        NOT NULL REFERENCES datasets ON DELETE CASCADE,
    id             text        NOT NULL,
    ts             timestamptz NOT NULL,
    route          text,
    service        text,
    outcome        text,
    attempt_number integer     NOT NULL,
    is_canary      boolean     NOT NULL,
    mesh_rejected  boolean     NOT NULL,
    latency_ms     bigint      NOT NULL,
    flags          text[]      NOT NULL DEFAULT '{}',
    PRIMARY KEY (dataset_id, id)
);
CREATE INDEX request_observations_ts_idx ON request_observations (dataset_id, ts);

CREATE TABLE metric_series (
    dataset_id text   NOT NULL REFERENCES datasets ON DELETE CASCADE,
    series_id  text   NOT NULL,
    name       text   NOT NULL,
    labels     jsonb  NOT NULL DEFAULT '{}'::jsonb,
    kind       text   NOT NULL,
    flags      text[] NOT NULL DEFAULT '{}',
    PRIMARY KEY (dataset_id, series_id)
);
CREATE INDEX metric_series_name_idx ON metric_series (dataset_id, name);

-- value NULL = scrape gap (kept as a gap, not filled in).
CREATE TABLE metric_samples (
    dataset_id   text        NOT NULL,
    series_id    text        NOT NULL,
    window_start timestamptz NOT NULL,
    window_end   timestamptz NOT NULL,
    value        double precision,
    PRIMARY KEY (dataset_id, series_id, window_start),
    FOREIGN KEY (dataset_id, series_id) REFERENCES metric_series ON DELETE CASCADE
);

CREATE TABLE log_lines (
    dataset_id text        NOT NULL REFERENCES datasets ON DELETE CASCADE,
    id         text        NOT NULL,
    ts         timestamptz NOT NULL,
    service    text,
    level      text,
    message    text,
    trace_id   text,
    attributes jsonb       NOT NULL DEFAULT '{}'::jsonb,
    flags      text[]      NOT NULL DEFAULT '{}',
    PRIMARY KEY (dataset_id, id)
);
CREATE INDEX log_lines_ts_idx ON log_lines (dataset_id, ts);

CREATE TABLE trace_spans (
    dataset_id     text   NOT NULL REFERENCES datasets ON DELETE CASCADE,
    id             text   NOT NULL,
    trace_id       text   NOT NULL,
    span_id        text   NOT NULL,
    parent_span_id text,
    service        text,
    span_kind      text,
    status_code    text,
    name           text,
    start_ts       timestamptz,
    end_ts         timestamptz,
    attributes     jsonb  NOT NULL DEFAULT '{}'::jsonb,
    flags          text[] NOT NULL DEFAULT '{}',
    PRIMARY KEY (dataset_id, id)
);
CREATE INDEX trace_spans_trace_idx ON trace_spans (dataset_id, trace_id);

CREATE TABLE config_revisions (
    dataset_id     text        NOT NULL REFERENCES datasets ON DELETE CASCADE,
    id             text        NOT NULL,
    repository     text,
    path           text        NOT NULL,
    object_kind    text,
    object_name    text,
    field          text,
    previous_value text,
    current_value  text,
    commit_sha     text,
    author         text,
    committed_at   timestamptz NOT NULL,
    merged_at      timestamptz,
    synced_at      timestamptz,
    message        text,
    is_emergency   boolean     NOT NULL,
    flags          text[]      NOT NULL DEFAULT '{}',
    PRIMARY KEY (dataset_id, id)
);
CREATE INDEX config_revisions_path_idx ON config_revisions (path);

CREATE TABLE change_events (
    dataset_id text        NOT NULL REFERENCES datasets ON DELETE CASCADE,
    id         text        NOT NULL,
    source     text        NOT NULL,
    at         timestamptz NOT NULL,
    repository text,
    path       text,
    detail     jsonb       NOT NULL DEFAULT '{}'::jsonb,
    flags      text[]      NOT NULL DEFAULT '{}',
    PRIMARY KEY (dataset_id, id)
);
CREATE INDEX change_events_path_idx ON change_events (path);
CREATE INDEX change_events_at_idx ON change_events (dataset_id, at);
