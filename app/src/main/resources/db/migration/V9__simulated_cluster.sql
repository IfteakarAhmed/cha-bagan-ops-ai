-- R5 (A8): the simulated cluster behind the Remediation port. State per scenario (dataset) and object, seeded the
-- first time an object is touched from the dataset's configuration revisions. Changes are append-only: the prior
-- value of every field is kept in sim_changes, and an undo appends rows instead of rewriting any.
CREATE TABLE sim_objects (
    dataset_id  text   NOT NULL,
    object_ref  text   NOT NULL,
    version     bigint NOT NULL DEFAULT 0,
    fields      jsonb  NOT NULL DEFAULT '{}'::jsonb,
    seeded_from text   NOT NULL,
    PRIMARY KEY (dataset_id, object_ref)
);

CREATE TABLE sim_changes (
    id              bigserial   PRIMARY KEY,
    dataset_id      text        NOT NULL,
    object_ref      text        NOT NULL,
    field           text        NOT NULL,
    before          text,
    after           text,
    kind            text        NOT NULL CHECK (kind IN ('apply', 'undo')),
    idempotency_key text        NOT NULL,
    action_id       text        NOT NULL,
    applied_by      text        NOT NULL,
    at              timestamptz NOT NULL,
    version_before  bigint      NOT NULL,
    version_after   bigint      NOT NULL,
    marker          boolean     NOT NULL DEFAULT false,
    -- the same key never changes the same field twice: the last line of defence for "one effect per key"
    CONSTRAINT sim_changes_key_uq UNIQUE (dataset_id, idempotency_key, kind, field)
);
CREATE INDEX sim_changes_object_idx ON sim_changes (dataset_id, object_ref, id);

CREATE FUNCTION sim_changes_reject_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'sim_changes is append-only: % is not allowed', TG_OP
        USING ERRCODE = 'integrity_constraint_violation';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER sim_changes_append_only
    BEFORE UPDATE OR DELETE ON sim_changes
    FOR EACH ROW EXECUTE FUNCTION sim_changes_reject_mutation();
