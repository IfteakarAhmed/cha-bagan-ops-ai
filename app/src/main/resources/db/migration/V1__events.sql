-- Append-only event store: the source of truth. Views are projections.
CREATE TABLE events (
    id          bigserial   PRIMARY KEY,
    stream_id   text        NOT NULL,
    stream_type text        NOT NULL,
    seq         bigint      NOT NULL,
    type        text        NOT NULL,
    payload     jsonb       NOT NULL DEFAULT '{}'::jsonb,
    actor       text        NOT NULL,
    role        text        NOT NULL,
    at          timestamptz NOT NULL,
    CONSTRAINT events_stream_seq_uq UNIQUE (stream_id, seq)
);

CREATE INDEX events_stream_type_at_idx ON events (stream_type, at);

-- Row-level trigger: UPDATE and DELETE are rejected. TRUNCATE is a statement-level
-- operation and is not blocked, so /admin/reset can still clear the store.
CREATE FUNCTION events_reject_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'events is append-only: % is not allowed', TG_OP
        USING ERRCODE = 'integrity_constraint_violation';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER events_append_only
    BEFORE UPDATE OR DELETE ON events
    FOR EACH ROW EXECUTE FUNCTION events_reject_mutation();
