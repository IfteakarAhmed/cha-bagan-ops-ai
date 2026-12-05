-- B5: the Git remediation adapter's pull requests. The repository content lives in git (managed-config/); this table is
-- the pull request RECORD: its state machine (BRANCHING -> OPEN -> CI_PASSED -> MERGED -> SYNCED, or CLOSED after a
-- compensation), the CI result, the facts it produced (the events the worker records) and the idempotency key, so a
-- second run with the same key resumes or returns the first and never opens a second pull request.
CREATE SEQUENCE git_pr_seq;

CREATE TABLE git_prs (
    id              text        PRIMARY KEY,
    dataset_id      text        NOT NULL,
    incident_id     text,
    idempotency_key text        NOT NULL,
    kind            text        NOT NULL CHECK (kind IN ('apply', 'undo')),
    action_id       text,
    object_ref      text,
    title           text,
    body            text,
    branch          text,
    base_branch     text,
    base_commit     text,
    target_commit   text,
    fixture_ref     text,
    revert_commit   text,
    merge_commit    text,
    deployed_before text,
    deployed_after  text,
    status          text        NOT NULL CHECK (status IN ('BRANCHING', 'OPEN', 'CI_PASSED', 'MERGED', 'SYNCED', 'CLOSED')),
    diff            text,
    ci              jsonb,
    failure         jsonb,
    events          jsonb       NOT NULL DEFAULT '[]'::jsonb,
    changes         jsonb       NOT NULL DEFAULT '[]'::jsonb,
    version_before  bigint,
    version_after   bigint,
    opened_at       timestamptz,
    merged_at       timestamptz,
    synced_at       timestamptz,
    closed_at       timestamptz,
    CONSTRAINT git_prs_key_uq UNIQUE (dataset_id, idempotency_key, kind)
);
CREATE INDEX git_prs_incident_idx ON git_prs (incident_id);
CREATE INDEX git_prs_action_idx ON git_prs (dataset_id, action_id, kind);
