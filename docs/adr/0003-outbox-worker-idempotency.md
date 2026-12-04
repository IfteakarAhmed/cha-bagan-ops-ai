# ADR 0003: Transactional outbox, a separate worker using SKIP LOCKED, and idempotency keys

Status: accepted. Demonstrated with one worker.

## Context
Remediation must never run inside a request handler (a crash would leave a half-applied change with no record), a retried request must not apply twice, and a dead worker must not lose a job.
The system must keep answering reads when execution is unavailable.

## Decision
- `POST /incidents/{id}/actions` validates, runs the gate, then in **one** database transaction writes the `action_requested` event, the move to EXECUTING, one `outbox` row and one `idempotency_keys` row, and returns `202`
  (`app/.../incident/ActionService.java`). Tables: `app/src/main/resources/db/migration/V8__outbox_and_idempotency.sql` (`outbox_request_uq`, primary key on `(incident_id, idempotency_key)`).
- The worker is the same jar under `--spring.profiles.active=worker` (`app/src/main/resources/application-worker.yml`, `app/.../worker/OutboxWorker.java`, `ActionExecutor.java`).
  It claims with `FOR UPDATE SKIP LOCKED` and a lease (`app/.../store/OutboxRepository.java`), re-runs the safety chain with fresh evidence, applies through the `Remediation` port, writes `action_executed`, and moves EXECUTING → VERIFYING when the plan's last action is done.
- Applying is idempotent on the key: `sim_changes` has `UNIQUE (dataset_id, idempotency_key, kind, field)` (`V9__simulated_cluster.sql`) and `V6` has a partial unique index on effect events.
  A replay answers `200` with the original outcome and writes `action_replayed`.
- Transient failure retries with back-off up to `ops.worker.max-attempts`; permanent failure is `action_failed` and the incident goes to ESCALATED. If the store cannot take the audit write, execution is refused (`app/.../store/StoreHealth.java`).

## Consequences
- Tests cover one key submitted in parallel, a worker killed mid-job, the worker being stopped, and the store being unwritable (`app/src/test/.../incident/ExecutionTest.java`). These run inside one JVM with simulated workers, **not** as separate OS processes or instances.
- Delivery is at-least-once with an idempotent effect. A worker killed between applying and recording leaves the effect without its audit event until the lease (default 30 s) expires; the audit event is then written, not the effect (`docs/API-CONTRACT.md` §8).
- Polling (`ops.worker.poll-ms`, default 500 ms) adds latency; there is no LISTEN/NOTIFY.
- The key's scope is the incident: the same key on another incident is a different request.
- The `outbox.kind` check allows `'notification'` but no notifier consumes it. Multi-instance API behind nginx (R17) is **not** done.

## Alternatives considered
- **Execute inline in the handler.** Fewer parts, but unsafe on crash and impossible to explain after a failure.
- **A message broker.** More infrastructure; the outbox in the same Postgres gives atomicity with the event for free.
- **Optimistic locking only, no lease.** A crashed worker would hold a job forever; the lease makes recovery automatic.
