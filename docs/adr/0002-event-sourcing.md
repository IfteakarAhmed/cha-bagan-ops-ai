# ADR 0002: Event sourcing with projections (and a transactional outbox for execution)

Status: accepted for incidents, actions and configuration changes. Partial: see Consequences.

## Context
Every decision must be recorded with who, when, role, entity and before/after (statement Section 9). Refusals must be history too, and "a generated attribution is not a confirmed one,
an executed action is not a recovery" must be checkable afterwards. A mutable status column cannot show how an incident got there. Remediation must also never run inside a request handler:
a crash would leave a half-applied change with no record.

## Decision
- **Append-only log.** `events` (`app/src/main/resources/db/migration/V1__events.sql`) has `UNIQUE (stream_id, seq)` and a row trigger that raises on UPDATE or DELETE.
  TRUNCATE is allowed on purpose so `POST /admin/reset` works (`app/.../incident/AdminResetService.java`). `V6` adds a generated `incident_id` and a unique index on `(stream_id, idempotency_key)` for effects.
- **Projections.** The incident status is the fold of its events: `core/.../incident/IncidentProjection.java` (`fold`), with the state machine in `core/.../incident/` (`States`, `Transition`, `IncidentStatus`).
  The `incidents` table (`V4`, `V5`, `V7`) is a cache written by `app/.../store/IncidentProjector.java` in the same transaction as the event.
  Each status change is its own `status_changed` event. `PUT /slo` writes `slo_config_changed`.
- **Transactional outbox.** `POST /incidents/{id}/actions` validates, runs the gate, then in **one** transaction writes the `action_requested` event, the move to EXECUTING, one `outbox` row and one `idempotency_keys` row, and answers `202`
  (`app/.../incident/ActionService.java`, `V8__outbox_and_idempotency.sql`). The worker (same jar, profile `worker`) claims rows with `FOR UPDATE SKIP LOCKED` and a lease (`app/.../store/OutboxRepository.java`),
  re-runs the safety chain, applies through the `Remediation` port and writes `action_executed`. Applying is idempotent on the key (`sim_changes` unique key, `V9`). A replay answers `200` with the original outcome and writes `action_replayed`.
- **Recovery is re-measured, not assumed.** `core/.../verify/Verifier.java` re-runs the SLI engine on requests after the change and compares burn with `config/verification.yaml`. Too little data gives `INSUFFICIENT_DATA`.
  Only when the dataset has too little data after the change is a configured profile used, and the record says `method: "simulated"`. `RESOLVED` is reachable only from VERIFYING with a verification record, by a role that may close.

## Consequences
- The history (`GET /incidents/{id}/timeline`, `GET /history/{id}`) is read from stored events and survives a dataset being replayed away. Invalid transitions are impossible by construction; refusals are `action_refused` events.
- There is **no command that rebuilds all projections**; `IncidentProjectionTest` tests the fold, but no rebuild job exists. This is event sourcing with one synchronous projection, not CQRS with independent read stores.
- Observations (replayed fixture rows) are ordinary tables, not events.
- Delivery is at-least-once with an idempotent effect. Tests (`ExecutionTest`) cover one key submitted in parallel, a worker killed mid-job, a stopped worker and an unwritable store, **inside one JVM**, not as separate processes. Multi-instance API (R17) is not done.
- Polling (`ops.worker.poll-ms`) adds latency; there is no LISTEN/NOTIFY. The `outbox.kind` check allows `'notification'` but no consumer reads it.
- On scenario A the verification is `simulated` because the fixture has no rows after the change.

## Alternatives
- **CRUD status column plus an audit table.** Simpler, but the audit can drift from the state and cannot prove a transition was legal.
- **Kafka or EventStoreDB.** Another system to run; Postgres gives the transaction with the outbox for free.
- **Asynchronous projections.** Cleaner CQRS, but the console would read stale state right after a command, which is bad for an approval flow.
- **Execute inline in the handler.** Fewer parts, but unsafe on crash and impossible to explain afterwards.
- **Trust the executor's success code as recovery.** Exactly the failure mode the statement warns about.
