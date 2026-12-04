-- Incidents (P3 opens them; P5's lifecycle state machine extends the same table and keeps the id sequence).
-- A projection: the incident's events in `events` (stream_id 'incident:<id>') are the source of truth.
-- No foreign key to datasets: replaying a fixture replaces its observations but never removes an incident.
CREATE SEQUENCE incident_seq;

CREATE TABLE incidents (
    incident_id text        PRIMARY KEY,
    dataset_id  text        NOT NULL,
    service     text        NOT NULL,
    status      text        NOT NULL,
    opened_at   timestamptz NOT NULL,
    opened_by   text        NOT NULL,
    updated_at  timestamptz NOT NULL
);
CREATE INDEX incidents_dataset_service_idx ON incidents (dataset_id, service, opened_at DESC);

-- Operator corrections (R2 attribution now; plans later). Each row points at the history event that recorded it.
CREATE TABLE corrections (
    id          bigserial   PRIMARY KEY,
    incident_id text        NOT NULL REFERENCES incidents,
    kind        text        NOT NULL,
    before      jsonb,
    after       jsonb       NOT NULL,
    actor       text        NOT NULL,
    role        text        NOT NULL,
    reason      text        NOT NULL,
    event_id    bigint      NOT NULL,   -- no FK: events must stay TRUNCATE-able for /admin/reset
    at          timestamptz NOT NULL
);
CREATE INDEX corrections_incident_idx ON corrections (incident_id, id);
