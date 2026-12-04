-- A6: the events table gains the incident it belongs to and the idempotency key it carries. `occurred_at` is the
-- existing `at` column (taken from the Clock port); nothing is renamed, so earlier writers keep working.
-- incident_id is generated from the stream id, so it needs no backfill and the append-only trigger is not involved.
ALTER TABLE events
    ADD COLUMN incident_id text GENERATED ALWAYS AS (
        CASE WHEN stream_type = 'incident' THEN substr(stream_id, length('incident:') + 1) END) STORED,
    ADD COLUMN idempotency_key text;

CREATE INDEX events_incident_idx ON events (incident_id, seq) WHERE incident_id IS NOT NULL;

-- One effect per key and incident. Replays and refusals carry the key too but are not the effect.
CREATE UNIQUE INDEX events_effect_idempotency_uq ON events (stream_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL AND type NOT IN ('action_replayed', 'action_refused');
