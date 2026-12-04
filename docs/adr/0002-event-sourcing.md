# ADR 0002: Append-only event log as the source of truth; incident views are projections

Status: accepted for incidents, actions and configuration changes. Partial: see Consequences.

## Context
Every decision must be recorded with who, when, role, entity and before/after (statement Section 9), refusals must be history too, and "a generated attribution is not a confirmed one,
an executed action is not a recovery" must be checkable afterwards. A mutable status column cannot show how the incident got there.

## Decision
- `events` is append-only: `app/src/main/resources/db/migration/V1__events.sql` creates it with `UNIQUE (stream_id, seq)` and a row trigger that raises on UPDATE or DELETE.
  TRUNCATE is allowed on purpose so `POST /admin/reset` works (`app/.../incident/AdminResetService.java`).
- `V6__events_incident_and_idempotency.sql` adds a generated `incident_id` and a unique index on `(stream_id, idempotency_key)` for effects.
- The incident status is the fold of its events: `core/src/main/java/com/chabagan/ops/core/incident/IncidentProjection.java` (`fold`), with the state machine in `core/.../incident/` (`States`, `Transition`, `IncidentStatus`).
  The `incidents` table (`V4`, `V5`, `V7`) is a cache written by `app/.../store/IncidentProjector.java` in the same transaction as the event.
- Each status change is its own `status_changed` event with from, to, trigger and reason (`docs/API-CONTRACT.md` §5, §7).
- Configuration changes from `PUT /slo` are events too (`slo_config_changed`, `app/.../slo/SloConfigService.java`).

## Consequences
- The history of an incident (`GET /incidents/{id}/timeline`, `GET /history/{id}`) is read from stored events and survives a dataset being replayed away.
- Invalid transitions are impossible by construction and refusals appear as `action_refused` events, so 409s are auditable.
- There is **no command to rebuild all projections**; `IncidentProjectionTest` tests the fold, but I found no rebuild job. `blast_radius` is a refreshed view, not part of the fold.
- Read models are not separated from the write path beyond the projector; this is event sourcing with one synchronous projection, not full CQRS with independent read stores.
- Observations (replayed fixture rows) are ordinary tables, not events.

## Alternatives considered
- **CRUD status column plus an audit table.** Simpler, but the audit can drift from the state and cannot prove a transition was legal.
- **Kafka or EventStoreDB.** Another system to run for a 24-hour build; Postgres gives transactions with the outbox for free (ADR 0003).
- **Asynchronous projections.** Cleaner CQRS, but the UI and the API would read stale state right after a command, which is bad for an approval flow.
