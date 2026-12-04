-- R5 (A8): the transactional outbox and the idempotency record.
-- POST /incidents/{id}/actions writes the action_requested event, one outbox row and one idempotency row in ONE
-- transaction and returns; a worker claims the outbox row (FOR UPDATE SKIP LOCKED), executes it through the
-- Remediation port and records the outcome. No foreign keys: /admin/reset truncates these tables explicitly.
CREATE TABLE outbox (
    id               bigserial   PRIMARY KEY,
    kind             text        NOT NULL CHECK (kind IN ('apply', 'undo', 'notification')),
    incident_id      text        NOT NULL,
    action_id        text,
    idempotency_key  text        NOT NULL,
    request_event_id bigint      NOT NULL,           -- the action_requested / action_undo_requested event; no FK (events is TRUNCATE-able)
    payload          jsonb       NOT NULL DEFAULT '{}'::jsonb,
    status           text        NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED', 'CLAIMED', 'DONE', 'FAILED')),
    attempts         integer     NOT NULL DEFAULT 0,
    available_at     timestamptz NOT NULL DEFAULT now(),
    locked_by        text,
    locked_until     timestamptz,                     -- lease: a CLAIMED row whose lease ran out is claimed again
    last_error       text,
    created_at       timestamptz NOT NULL DEFAULT now(),
    finished_at      timestamptz,
    CONSTRAINT outbox_request_uq UNIQUE (incident_id, kind, idempotency_key)
);
CREATE INDEX outbox_open_idx ON outbox (id) WHERE status IN ('QUEUED', 'CLAIMED');
CREATE INDEX outbox_action_idx ON outbox (incident_id, action_id);

-- One row per key and incident: what the key was first used for (a hash of plan, action, action name and target).
CREATE TABLE idempotency_keys (
    incident_id      text        NOT NULL,
    idempotency_key  text        NOT NULL,
    kind             text        NOT NULL,
    request_hash     text        NOT NULL,
    request_event_id bigint      NOT NULL,
    created_at       timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (incident_id, idempotency_key)
);
