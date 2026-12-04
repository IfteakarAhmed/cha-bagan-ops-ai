-- A6: the incident view (the same `incidents` table, same INC sequence) keeps what the lifecycle projects from events.
-- `verification` is the latest verification record, `closure` the latest closure (kept after a reopen, which preserves
-- the original closure), `closed_at` is set only while the incident is RESOLVED, `last_event_id` is the newest event folded.
ALTER TABLE incidents
    ADD COLUMN verification  jsonb,
    ADD COLUMN closure       jsonb,
    ADD COLUMN closed_at     timestamptz,
    ADD COLUMN last_event_id bigint;
