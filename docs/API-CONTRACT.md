# API contract: incidents, lifecycle, history, plans, safety gate and execution (slices A6–A8)

For the frontend (Jawad). Everything below was produced by the running API; the examples are real responses (long
strings shortened with `…`). Machine-readable copy: `GET /v3/api-docs` (OpenAPI 3, springdoc). Base URL in dev:
`http://localhost:8001` (the Vite proxy forwards it).

## 1. Conventions

| Topic | Rule |
|---|---|
| Format | JSON, `snake_case` keys everywhere. Times are ISO-8601 **UTC** (`2026-12-02T20:05:00Z`); the UI shows +06:00. |
| Clock | Event times come from the Clock port. In replay "now" is the fixture's decision time, so all events of one scenario share it. |
| Who | `X-Actor: <name>` (or `actor` in the body) and `X-Role: <role>`. A command with no actor is `400 INVALID_INPUT`. |
| Role | `X-Role` takes the role **id** or its **display name**, ignoring case, spaces, dashes and underscores (`sre_oncall` = `SRE on call`). History records the canonical id. The role is read from the header only, never from a body. |
| Reads | `GET` needs no role and no actor: status and history stay readable. |
| Errors | Always `{ "error": "<CODE>", "message": "<readable>", "detail": { … } }`. `error` is one of the codes in §6. `detail` is an object the UI can act on; `detail.kind` is the specific old name (for example `unknown_service`) when one exists. |
| Validation order | field presence/type → identifier resolution → idempotency → authorisation/approval → state. So a bad body on an unknown id is `400`; an unknown id with no role is `404`; a wrong role in the wrong state is `403`; a replayed action is answered `200` even if the incident has moved on. |
| Prior state | A refused command leaves the incident as it was (`detail.prior_state_retained: true`). 409s are also recorded as an `action_refused` event (403/404/400 are not). |
| Pipeline vs people | `GET /scenarios/{dataset}/attribution` is the pipeline: it opens the incident, runs attribution and severity and records them. Everything under `/incidents/{id}/…` is a human or agent decision. |

Mapping from the UI mocks (`frontend/src/types.ts`): `id` → `incident_id`, `detected_at` → `opened_at`, `HistoryEvent.entity_id`
is the incident id. `title` is the scenario title (null once the dataset is gone). Role display names the UI already sends work as they are.

## 2. Roles and permissions (`config/roles.yaml`)

| Role id | Display name | May |
|---|---|---|
| `sre_oncall` | SRE on call | review_attribution, patch_severity, plan, approve, execute, verify, escalate, resume, reopen, close |
| `platform_engineer` | Platform engineer | review_attribution, patch_severity, plan, approve, execute, verify, escalate, resume, reopen, reset |
| `service_owner` | Service owner | review_attribution |
| `eng_manager` | Engineering manager | patch_severity, close, reopen |
| `auto_agent` | auto-agent | plan, execute, verify, escalate. **Never approve or close.** |

A 403 names the missing permission and the roles that hold it, so the UI can say who to ask.

## 3. Lifecycle

```
DETECTED ─► ATTRIBUTING ─► ATTRIBUTED ─► PLANNING ─► AWAITING_APPROVAL ─► EXECUTING ─► VERIFYING ─► RESOLVED
                │  ▲            │            │ ▲            │ reject          │            │ │
                ▼  │ reviewer   │ (PATCH)    │ │            ▼                 │            │ └─ not recovered ─► PLANNING
            NEEDS_REVIEW ◄──────┴────────────┼─┼──── NEEDS_REVIEW             │            │
                                             │ │ human resumes               ▼            ▼
   PLANNING ─► EXECUTING (nothing needs approval)  └──── ESCALATED ◄── from PLANNING, EXECUTING, VERIFYING
   RESOLVED ─► ATTRIBUTING (reopen; the original closure is kept)
```

| From | To | Triggered by |
|---|---|---|
| DETECTED | ATTRIBUTING | the pipeline starts attributing |
| ATTRIBUTING | ATTRIBUTED / NEEDS_REVIEW | attribution generated / declined |
| NEEDS_REVIEW | ATTRIBUTING | reviewer input (`POST …/attribution`) |
| ATTRIBUTED | PLANNING | first plan (`POST …/plans`) |
| ATTRIBUTED | NEEDS_REVIEW | `PATCH …` with `status: NEEDS_REVIEW` (**addition**, §5) |
| PLANNING | AWAITING_APPROVAL | a plan with an action that `requires_approval` |
| PLANNING | EXECUTING | first action of a plan with nothing awaiting approval is **queued** (`POST …/actions`) |
| AWAITING_APPROVAL | EXECUTING / NEEDS_REVIEW | all needed approvals / a rejection |
| EXECUTING | VERIFYING | the **worker** has run the last action of the plan (not the request) |
| EXECUTING | ESCALATED | an action failed for good (§4.5), or a person escalated |
| VERIFYING | RESOLVED | closure, **only** with a passed verification on record |
| VERIFYING | PLANNING | verification with `recovered: false` |
| PLANNING, EXECUTING, VERIFYING | ESCALATED | `POST …/escalation` |
| ESCALATED | PLANNING | `POST …/resume` |
| RESOLVED | ATTRIBUTING | `POST …/reopen` |

Status is the *decision* state. A generated attribution does not confirm a cause and an executed action does not confirm
a recovery: `RESOLVED` needs `recovery_verified` **and** a human `incident_resolved`. A verification belongs to one attempt:
leaving VERIFYING (or reopening) invalidates it.

## 4. Endpoints

Roles are permission names from §2. "—" = no role needed.

### 4.1 Reads

| Method | Path | Role | Notes |
|---|---|---|---|
| GET | `/incidents` | — | Filters `severity`, `status`, `service` (exact match, combinable). Newest first. |
| GET | `/incidents/{id}` | — | Row + `blast_radius`, `verification`, `closure`, `attribution`, `plans`, `indicator`, `history`. Reads from stored events; `indicator.available` is `false` (with a reason) if the dataset is gone. |
| GET | `/incidents/{id}/timeline` | — | The incident's events, oldest first. |
| GET | `/incidents/{id}/actions`, `/incidents/{id}/actions/{action_id}` | — | Where each requested action stands: `status`, `attempts`, `outcome` with before/after, `undo` (§4.5). Unknown action → 404. |
| GET | `/history/{entity_id}` | — | Same shape for an incident id, a `plan_id` or an `action_id`. Unknown id → 404 (never mapped to another). |

`GET /incidents` (one item):
```json
[{
  "incident_id": "INC-0001", "title": "Connection pool collapsed", "scenario": "A",
  "service": "payments-api", "dataset_id": "corrected-scenario-A",
  "status": "ATTRIBUTED", "severity": "SEV-1",
  "severity_reason": "user-visible burn 142.0x (4,260 of 30,000 requests failed, 14.200%) against a 99.900% objective; fired page tier 1 (needs 14.4x, long 142.0x on 1h, short 142.0x on 5m); … a page tier fires. Decided under long_window_assumption extrapolate; under clean_prior: no tier would fire …",
  "severity_set_by": "platform",
  "opened_at": "2026-12-02T20:05:00Z", "opened_by": "jawad", "updated_at": "2026-12-02T20:05:00Z", "closed_at": null
}]
```

`GET /incidents/{id}` (keys; values shortened):
```json
{
  "incident_id": "INC-0001", "status": "RESOLVED", "severity": "SEV-1", "closed_at": "2026-12-02T20:05:00Z",
  "verification": { "recovered": true, "reason": "error rate back under 0.1% for 10 minutes",
                    "indicator": { "error_rate": 0.0004, "burn_rate": 0.4 }, "incident_id": "INC-0001", "note": "…" },
  "closure": { "recovery": "Rolled back the DestinationRule; indicator recovered", "budget_consumed_percent": 7.1,
               "closed_by": "maya", "verification_event_id": 3974, "incident_id": "INC-0001", "note": "…" },
  "blast_radius": { "scope": "SERVICE_WIDE", "basis": "DestinationRule/ledger-service configures [ledger-service]: …",
                    "routes": [{ "route": "/v1/payments/charge", "errors": 2993, "requests": 20988, "error_rate": 0.1426 }],
                    "services": [{ "service": "ledger-service", "role": "origin", "hops": 0, "edge_path": true }], "notes": [] },
  "attribution": { "generated": { "status": "ATTRIBUTED", "cause_kind": "CONFIG_CHANGE", "object": { "kind": "DestinationRule", "name": "ledger-service" },
                                  "fields": [{ "field": "trafficPolicy.connectionPool.tcp.maxConnections", "previous_value": "200", "current_value": "20", "revision_id": "CFG-014" }],
                                  "evidence": { "logs": [{ "id": "LOG-A1", "what": "…", "stand_in": false }] }, "summary": "…" },
                   "generated_event_id": 3957, "review": null },
  "plans": [{ "plan_id": "PLAN-001", "summary": "Restore maxConnections and http1MaxPendingRequests", "proposed_by": "auto-agent",
              "actions": [{ "action_id": "ACT-001", "action": "roll_back", "target": "DestinationRule/ledger-service",
                            "requires_approval": true, "ladder_level": "roll back", "approval": "approved by sre-demo", "executed": true }] }],
  "indicator": { "available": true, "services": [{ "service": "payments-api", "edge_path": true,
                 "indicator": { "objective": 0.999, "user_visible": { "errors": 4260, "total": 30000, "error_rate": 0.142, "burn_rate": 142 },
                                "ladder": { "decision": { "fires": true, "fired": [ { "tier": 1, "action": "page" } ] } } } }] },
  "history": [ /* same items as /timeline */ ]
}
```
`attribution.review` is the latest human decision on the cause (null until one is made). `plans[].actions[].approval` is `none required`, `awaiting`, or `approved by <actor>` / `rejected by <actor>`.

`GET /incidents/{id}/timeline` (first events; `payload` omitted here, it holds the full event body):
```json
{ "entity_id": "INC-0001", "events": [
  { "id": 3955, "seq": 1, "type": "incident_detected",  "at": "2026-12-02T20:05:00Z", "actor": "jawad", "role": "sre_oncall",
    "entity_id": "INC-0001", "note": "opened for attribution of the failures seen in dataset corrected-scenario-A", "before": null, "after": null, "idempotency_key": null },
  { "id": 3956, "seq": 2, "type": "status_changed",    "note": "DETECTED -> ATTRIBUTING: attribution generated by the pipeline", "…": "…" },
  { "id": 3957, "seq": 3, "type": "cause_attributed",  "note": "upstream overflow: a configured circuit-breaker limit rejected the call … DestinationRule/ledger-service …", "…": "…" },
  { "id": 3958, "seq": 4, "type": "status_changed",    "note": "ATTRIBUTING -> ATTRIBUTED: attribution generated by the pipeline", "…": "…" } ] }
```
For a `status_changed` event `payload` is `{ from, to, trigger, reason, caused_by_event }`. For severity events `before`/`after` carry `{severity, severity_reason, severity_set_by}`.

### 4.2 Commands

All commands: `Content-Type: application/json`, `X-Role` required, actor in `X-Actor` or the body.
Success responses share `{ incident_id, status, event: {id, type, actor, role, at}, transitions: [{from, to}] }` plus the fields shown.

| Method | Path | Permission | Body (all strings unless noted) | Success | Errors |
|---|---|---|---|---|---|
| POST | `/incidents/{id}/attribution` | review_attribution | `decision` (`confirm`/`correct`/`decline`), and for a named cause `object_kind`, `object_name`, `field`, `change_event`, optional `previous_value`, `current_value`, `ruled_out[]`, `evidence_ids[]`, `reason` (required for correct/decline), `actor` | `{incident_id, decision, decision_state, status, event, cause, reason}` | 400, 403, 404, 409, 422 |
| PATCH | `/incidents/{id}` | patch_severity (for `severity`), review_attribution (for `status`) | `severity` (`SEV-1`/`SEV-2`/`SEV-3`) and/or `status` (only `NEEDS_REVIEW`), `reason`, `actor`. Both together are atomic. | `{incident_id, recorded, replayed, event, before, severity, severity_reason, severity_set_by, status}` | 400, 403, 404, 409 |
| POST | `/incidents/{id}/plans` | plan | All optional: `plan_id`, `summary`, `actions[]`: `{action_id, action, target, requires_approval?, ladder_level?, reason?}`. Omit `actions` and the plan is built from the recovery ladder (`ACT-001`, `PLAN-nnn`). A supplied action must be a ladder rung (else 422 with `detail.ladder`). An empty `actions` list is 400. | `{…, plan_id, verdict, approval_required_for[], approver_roles[], plan, ladder, gate, holds[], refusals[]}` (§4.4) | 400, 403, 404, 409, 422 |
| POST | `/incidents/{id}/approvals` | approve | `plan_id`, `decision` (`approve`/`reject`), `action_id?` (omit to decide the whole plan), `reason` (required for reject) | `{…, plan_id, action_id, decision}` | 400, 403, 404, 409 |
| POST | `/incidents/{id}/actions` | execute | `plan_id`, `action_id`, `action`, `target`, `idempotency_key` | **202** `{…, plan_id, action_id, replayed: false, action_status: "QUEUED", outcome: {result: "queued"}}`; **200** for a replay (§4.5) | 400, 403, 404, 409, 422, 503 |
| POST | `/incidents/{id}/actions/{action_id}/undo` | execute | `idempotency_key`, `reason` | **202** `{…, action_id, replayed: false, action_status: "UNDO_QUEUED"}`; 200 for a replay | 400, 403, 404, 409, 503 |
| POST | `/incidents/{id}/verification` | verify | `recovered` (bool), `reason` (required if false), `indicator?` (object) | `{…, recovered}` | 400, 403, 404, 409 |
| POST | `/incidents/{id}/closure` | close | `recovery`, `budget_consumed_percent` (number ≥ 0) | `{…, recovery, budget_consumed_percent}` | 400, 403, 404, 409 |
| POST | `/incidents/{id}/escalation` | escalate | `reason` | `{…}` | 400, 403, 404, 409 |
| POST | `/incidents/{id}/resume` | resume | `reason` | `{…}` | 400, 403, 404, 409 |
| POST | `/incidents/{id}/reopen` | reopen | `reason` | `{…}` | 400, 403, 404, 409 |
| POST | `/admin/reset` | reset | none | `{reset, removed:{…}, next_incident_id, note}` | 403 |
| POST | `/admin/dataset` | reset | `path` (absolute folder) | `{active_dataset, reset, scenarios:[…]}` | 400, 403 |

**`POST /admin/dataset`.** Switches the fixtures folder at runtime, with no restart. Same permission as `/admin/reset` (Platform engineer only; other roles get `403 FORBIDDEN_ROLE`). The folder is checked first: it must be an absolute path to a readable folder with an `index.json` whose listed scenario and variant files exist and are valid JSON. Any problem is `400 INVALID_INPUT` with a plain-language `message`, and the current dataset and all state stay untouched. On success all state is reset exactly like `/admin/reset`, then replay and `GET /scenarios` read from the new folder. `GET /scenarios` returns the folder as `fixtures_dir` and as the alias `active_dataset`. The change lasts until the next switch or restart; at startup `FIXTURES_DIR` applies again.

```
POST /admin/dataset   {"path": "/data/judge-fixtures"}
200 {"active_dataset": "/data/judge-fixtures", "reset": true, "scenarios": [{"path": "corrected/scenario-A.compact.json", …}]}
400 {"error": "INVALID_INPUT", "message": "The folder has no index.json. A dataset folder needs the same layout as fixtures/.", "detail": {"path": "/data/x"}}
```

**Scope of plans, approvals, actions.** Plans come from the recovery ladder and pass the safety chain (§4.4). Approvals and the rest
record the decision, check role, idempotency, approval and state, and move the status. **Actions are queued, not executed, by the
request** (§4.5): `POST …/actions` returns at once, and a worker applies the action through the Remediation port. Approving a plan with
two actions that need approval stays in AWAITING_APPROVAL until each is approved (or the whole plan is, with no `action_id`).
The gate runs again when an action is requested and once more in the worker just before it applies (§4.4, §4.5).

#### Real examples (one incident, scenario A, from detection to closure and reopen)

`POST /incidents/INC-0001/plans` as `auto-agent` → `200`
```json
{ "incident_id": "INC-0001", "status": "AWAITING_APPROVAL",
  "event": { "id": 3960, "type": "plan_proposed", "actor": "auto-agent", "role": "auto_agent", "at": "2026-12-02T20:05:00Z" },
  "transitions": [ { "from": "ATTRIBUTED", "to": "PLANNING" }, { "from": "PLANNING", "to": "AWAITING_APPROVAL" } ],
  "plan_id": "PLAN-001", "approval_required_for": [ "ACT-001" ], "approver_roles": [ "sre_oncall", "platform_engineer" ] }
```

`POST /incidents/INC-0001/actions` before anyone approved → `409`
```json
{ "error": "APPROVAL_MISSING",
  "message": "Action ACT-001 needs approval that has not been granted; approver roles: [sre_oncall, platform_engineer]. The incident stays AWAITING_APPROVAL",
  "detail": { "plan_id": "PLAN-001", "action_id": "ACT-001", "approver_roles": [ "sre_oncall", "platform_engineer" ],
              "current_status": "AWAITING_APPROVAL", "prior_state_retained": true } }
```

`POST /incidents/INC-0001/approvals` `{"plan_id":"PLAN-001","decision":"approve"}` as `SRE on call` → `200`
```json
{ "incident_id": "INC-0001", "status": "EXECUTING",
  "event": { "id": 3965, "type": "approval_decided", "actor": "sre-demo", "role": "sre_oncall", "at": "2026-12-02T20:05:00Z" },
  "transitions": [ { "from": "AWAITING_APPROVAL", "to": "EXECUTING" } ], "plan_id": "PLAN-001", "action_id": null, "decision": "approve" }
```

`POST /incidents/INC-0001/actions` → **`202`** (accepted and stored; nothing has been applied yet). The incident is already EXECUTING:
```json
{ "incident_id": "INC-0001", "status": "EXECUTING", "event": { "id": 3967, "type": "action_requested", "…": "…" },
  "transitions": [ { "from": "AWAITING_APPROVAL", "to": "EXECUTING" } ], "plan_id": "PLAN-001", "action_id": "ACT-001", "replayed": false,
  "action_status": "QUEUED", "outcome": { "result": "queued", "note": "accepted and stored; the worker applies it once. Poll GET /incidents/INC-0001/actions/ACT-001" } }
```
(From PLANNING the same call moves PLANNING → EXECUTING; from EXECUTING it moves nothing.) The worker then writes `action_executed`
and, when it was the last action of the plan, moves EXECUTING → VERIFYING. The **same body again** → `200` with `replayed: true`
and the outcome as it stands now (queued, or the final one). The side effect and the `action_executed` event exist once; the replay is
its own `action_replayed` event:
```json
{ "incident_id": "INC-0001", "plan_id": "PLAN-001", "action_id": "ACT-001", "replayed": true, "action_status": "EXECUTED",
  "outcome": { "result": "applied", "adapter": "simulated", "simulated": true, "already_applied": false, "version_before": 0, "version_after": 1,
               "before": { "trafficPolicy.connectionPool.tcp.maxConnections": "20", "…": "…" },
               "after":  { "trafficPolicy.connectionPool.tcp.maxConnections": "200", "…": "…" },
               "changes": [ { "field": "trafficPolicy.connectionPool.tcp.maxConnections", "before": "20", "after": "200" } ] },
  "original_event": { "id": 3967, "type": "action_requested", "…": "…" }, "final_event": { "id": 3970, "type": "action_executed", "…": "…" },
  "replay_event": { "id": 3971, "type": "action_replayed", "…": "…" }, "status": "VERIFYING" }
```

`POST /incidents/INC-0001/closure` with no verification on record → `409` (the refusal is recorded as `action_refused`)
```json
{ "error": "VERIFICATION_MISSING",
  "message": "A verification that the indicator recovered must be recorded before the incident is closed. The incident stays VERIFYING",
  "detail": { "incident_id": "INC-0001", "current_status": "VERIFYING",
              "next_step": "POST /incidents/INC-0001/verification with recovered=true", "prior_state_retained": true } }
```

`POST /incidents/INC-0001/resume` while VERIFYING → `409`
```json
{ "error": "INVALID_TRANSITION",
  "message": "The incident is VERIFYING; RESUME is not a valid transition from there. It stays VERIFYING",
  "detail": { "incident_id": "INC-0001", "current_status": "VERIFYING", "attempted": "RESUME",
              "allowed_now": [ "CLOSE", "ESCALATE", "NOT_RECOVERED" ], "prior_state_retained": true } }
```

`POST /incidents/INC-0001/verification` `{"recovered":true,"reason":"…","indicator":{"error_rate":0.0004,"burn_rate":0.4}}` → `200`, status stays `VERIFYING` (recovered ≠ closed)
```json
{ "incident_id": "INC-0001", "status": "VERIFYING", "event": { "id": 3974, "type": "recovery_verified", "…": "…" }, "transitions": [], "recovered": true }
```

`POST /incidents/INC-0001/closure` `{"recovery":"Rolled back the DestinationRule; indicator recovered","budget_consumed_percent":7.1}` as `Engineering manager` → `200`
```json
{ "incident_id": "INC-0001", "status": "RESOLVED",
  "event": { "id": 3975, "type": "incident_resolved", "actor": "maya", "role": "eng_manager", "at": "2026-12-02T20:05:00Z" },
  "transitions": [ { "from": "VERIFYING", "to": "RESOLVED" } ],
  "recovery": "Rolled back the DestinationRule; indicator recovered", "budget_consumed_percent": 7.1 }
```

`POST /incidents/INC-0001/reopen` `{"reason":"errors came back after an hour"}` → `200`; the original `closure` stays on the incident, `closed_at` becomes `null`
```json
{ "incident_id": "INC-0001", "status": "ATTRIBUTING", "event": { "id": 3978, "type": "incident_reopened", "…": "…" },
  "transitions": [ { "from": "RESOLVED", "to": "ATTRIBUTING" } ] }
```

`PATCH /incidents/INC-0001` `{"severity":"SEV-2","reason":"scoped to one customer segment"}` as `dana` → `200` (a person's severity is kept; later computations show beside it)
```json
{ "incident_id": "INC-0001", "recorded": true, "replayed": false,
  "event": { "id": 3977, "type": "severity_changed", "actor": "dana", "role": "sre_oncall" },
  "before": { "severity": "SEV-1", "severity_reason": "user-visible burn 142.0x …", "severity_set_by": "platform" },
  "severity": "SEV-2", "severity_reason": "scoped to one customer segment", "severity_set_by": "dana", "status": "RESOLVED" }
```

`POST /admin/reset` as `Platform engineer` → `200`
```json
{ "reset": true, "removed": { "events": 0, "incidents": 0, "corrections": 0, "datasets": 0 }, "next_incident_id": "INC-0001",
  "note": "Replay a scenario to load data again; nothing is reseeded." }
```
Reset truncates events, incidents, corrections and every replayed dataset with its observations (the append-only trigger lets
TRUNCATE through; nothing else), and restarts the `INC-` sequence. It does not reseed: replay a scenario afterwards.

### 4.3 Endpoints from earlier slices (unchanged except for error codes and the role on attribution)

| Method | Path | Role | Purpose |
|---|---|---|---|
| GET | `/healthz`, `/readyz` | — | process / DB health |
| GET | `/services?scenario=` | — | service directory |
| GET | `/slo` | — | objectives, exclusions, ladder, long-window assumption |
| PUT | `/slo` | — (not gated yet) | partial update (`objective`, `window_days`, `budgeting_method`, `service`, `exclusions`, …); recomputes from stored data |
| GET | `/observations?scenario=&kind=&limit=&offset=` | — | request rows, metric series, logs, spans |
| GET | `/revisions?path=&scenario=` | — | config revisions for a path |
| GET | `/scenarios` | — | replayed datasets |
| POST | `/scenarios/replay?file=` | — | load a fixture (`corrected/scenario-A.compact.json`) |
| GET | `/scenarios/{dataset}/indicator?service=` | — | R1 indicator |
| GET | `/scenarios/{dataset}/attribution` | — | R2: opens the incident, runs attribution and severity, records them (`incident_id`, `incident_status`, `attribution`, `impact`, `severity`) |
| GET | `/scenarios/{dataset}/impact` | — | R3 impact without opening an incident |

### 4.4 Recovery ladder and safety chain (slice A7)

Config: `config/ladder.yaml` (rungs, conditions, idempotency, reversibility, blast radius, autonomy), `config/safety.yaml`
(guard order, 30-minute human window, emergency pattern, GitOps context keys, blast-radius limit), `config/agent.yaml`
(autonomy level, per-action level, budgets; read only). All three reload when the file changes. Code: `core/remediation`
(ladder), `core/safety` (guards, one class per guard in `core/safety/guard`), port `core/incident/IncidentCommand`.

**Ladder.** retry with backoff → refresh → circuit-break → fall back → roll back → quarantine → escalate. The first rung whose
conditions match the cause (mechanism, cause kind, scope, whether a previous value is recorded) is chosen; `ladder.considered`
lists every rung as `chosen`, `skipped` (with the reason) or `not_reached`. Restart is not a rung. Each action carries
`idempotency_class`, `reversible`, `reversibility`, `blast_radius`, `safety_class` (`safe_to_automate` / `needs_approval` /
`irreversible`), `autonomy_required` and `reason`.

**Gate.** Eight guards in the order of `safety.chain`: `human_recency`, `emergency`, `self_heal_owner`, `sync_window`,
`idempotency`, `blast_radius`, `autonomy_level`, `approval`. Each returns PASS, HOLD or REFUSE. A REFUSE ends the chain; HOLDs
accumulate. A guard is a class in `core/safety/guard` with a no-arg constructor; adding one needs only the class and its name in
`safety.chain`. A guard changes an action only when `action.target` equals the cause's object (never the nearest match).

| Plan result | Status | `verdict` |
|---|---|---|
| Every guard passes | PLANNING | `allowed` |
| At least one HOLD, no refusal | AWAITING_APPROVAL | `held_for_approval` (`approval_required_for`, `approver_roles`, an `approval_requested` event with the holds) |
| A REFUSE | ESCALATED | `refused_and_escalated` (`action_refused` event per refusal, then `incident_escalated`) |
| The chosen rung is the terminal one (escalate) | ESCALATED | `escalated` |

The response is `200` in all four cases. `gate` is the verdicts per action: `{guard, outcome, reason, evidence}`.

`holds[]` : `{action_id, held_by[], reasons[]}`. `refusals[]`: `{action_id, guard, reason, evidence, kind}`.

Real example, scenario F (`POST /incidents/INC-0001/plans` with `{}`) → `200`, status `AWAITING_APPROVAL`, `verdict: held_for_approval`,
action `roll_back` on `DestinationRule/ledger-service`:
```json
"holds": [ { "action_id": "ACT-001",
  "held_by": [ "human_recency", "emergency", "blast_radius", "autonomy_level", "approval" ],
  "reasons": [
    "tanvir.ahmed@kolapata.example changed DestinationRule/ledger-service 22 min ago (limit 30 min). A person must approve.",
    "Commit f3e8d21 is an emergency change (its message matches ^EMERGENCY-). It is not undone automatically.",
    "Blast radius is SERVICE_WIDE across 3 service(s); the limit is CANARY_SUBSET.",
    "roll_back needs L2; this incident is at L1.",
    "Held for approval by sre_oncall or platform_engineer: human_recency, emergency, blast_radius, autonomy_level." ] } ]
```
The person is, in this order: not a bot (`safety.human_recency.bot_patterns` always wins), a principal declared in
`context.human_principals`, or a named identity (`identity_pattern`, an email-shaped author). The hold's evidence carries
`identity_basis` (which rule applied), `message_quoted` and `intent_reading` (a word such as "hotfix" is a hint, not a
declared emergency; the reading is stated). The age is Clock now minus the change time. A named approval lifts the hold.

Real example, scenario G (same call) → `200`, status `ESCALATED`, `verdict: refused_and_escalated`. The refusing verdict:
```json
{ "guard": "self_heal_owner", "outcome": "REFUSE",
  "reason": "argocd (infra-mesh) has self-heal on for infra/mesh and reverts out-of-band changes within 30 s. A direct fix would be undone.",
  "evidence": { "controller": "argocd", "app": "infra-mesh", "path": "infra/mesh", "self_heal": true, "auto_sync": true,
    "revert_within_seconds": 30, "self_heal_backoff_seconds": [2, 6, 18, 54, 162, 300],
    "target": "DestinationRule/ledger-service",
    "evidence": { "logs": [ { "id": "LOG-G1", "…": "…" }, { "id": "LOG-G2", "…": "…" } ],
                  "metrics": [ { "id": "MET-G3", "name": "argocd_app_sync_total", "value": 6.0 },
                               { "id": "MET-G4", "name": "argocd_app_info", "value": 1.0 } ] },
    "predicted_flap": {
      "high": { "label": "computed", "error_rate": 0.142, "burn_rate": 142.0, "errors": 4260, "requests": 30000 },
      "low":  { "label": "computed", "available": false,
                "reason": "the data holds no window from before the change took effect, so the healed-state rate cannot be computed" },
      "fixture_note": { "label": "fixture note",
                "text": "an out-of-band fix flaps between about 0.7% and 14% (Git holds the bad value), with growing self-heal backoff" },
      "summary": "Predicted flap: with the Git value in place 14.2% of requests fail (burn 142.0x); …" } } }
```
Both ends of the flap are computed from the data or reported as not computable. The fixture's own figures are shown only as the
labelled `fixture_note`.

**Sync window.** A change-freeze or sync window on the controller's path makes `sync_window` HOLD, never REFUSE: the proposal
waits for the window (`next_open` and the local time are in the evidence).

**At execution.** `POST …/actions` runs the gate again with fresh evidence, after the role and idempotency checks.
- A REFUSE → `409 INVALID_TRANSITION` with `detail.kind = "self_heal_conflict"` (the guard id for any other refusing guard), the
  controller and the evidence. No fourth 409 code exists. The incident stays as it is.
- A HOLD without a human approval → `409 RECENT_HUMAN_CHANGE` for `human_recency` / `emergency` holds (`detail`: `principal`,
  `age_minutes`, `commit`, `state_left`, `next_step`), otherwise `409 APPROVAL_MISSING`.
- A named human approval (`POST …/approvals`) covers holds, counting as L2. It never covers a refusal.
- `action_executed` carries `approved_by` and the `gate` verdicts.

Refusals are history: `action_refused` `{action_id, guard, reason, evidence, kind}` appears in `GET /incidents/{id}/history`.

### 4.5 Execution: outbox, worker, idempotency, undo (slice A8, R5)

**Never inline.** `POST …/actions` validates (fields → identifiers → idempotency → role → fail-closed check → gate and approval →
state) and then, in **one database transaction**, writes the `action_requested` event, the status move to EXECUTING (if needed),
one `outbox` row and one `idempotency_keys` row. It returns `202`. The worker is the only thing that executes. `ops.remediation.adapter`
picks the Remediation adapter (`simulated`: a Postgres-backed cluster; the Git PR adapter arrives with P15).

**Action status** (`GET /incidents/{id}/actions[/{action_id}]`, and `status` on `plans[].actions[]`; `NOT_REQUESTED` until asked):

| `status` | Meaning | History |
|---|---|---|
| `QUEUED` | accepted, waiting for a worker (also while the worker is stopped) | `action_requested` |
| `EXECUTING` | a worker holds it (lease) and is applying it | – |
| `EXECUTED` | applied; `outcome` has `before`, `after` and `changes[]` | `action_executed` |
| `FAILED` | not applied; `outcome` has `kind`, `reason`, `evidence` | `action_failed` (+ `incident_escalated`) |
| `UNDONE` | executed, then taken back; `undo.status` says how the undo went | `action_undone` |

**Worker** (same jar, `--spring.profiles.active=worker`, polls `ops.worker.poll-ms`). It claims a row with `SELECT … FOR UPDATE SKIP LOCKED`
and a lease (`ops.worker.lease-seconds`), runs the safety chain once more with fresh evidence, applies through the Remediation port,
and in one transaction writes `action_executed` (actor = who requested it, `approved_by`, the `gate` verdicts, `evidence`: the plan's reason and
ladder level and the attribution's evidence ids, `outcome` with before/after, `executed_by` = worker id), moves EXECUTING → VERIFYING if it was the
last action of the plan, and marks the row done. Rules it enforces: the incident must still be EXECUTING (else `action_failed`
`incident_not_executing`, nothing applied); a refusal or a missing approval at that moment is `action_failed` with the guard as `kind`; the
precondition is checked against the value the cluster holds *now*, so a value changed after planning (by anyone, a human included) is never
overwritten (`precondition_failed`, with `evidence.expected` / `actual`).

* **Kill and retry.** A worker that dies leaves the row CLAIMED; when the lease runs out the next worker claims it again. Applying is
  idempotent on the row's key (the cluster has the key's changes already, so it returns them and changes nothing: `outcome.already_applied: true`),
  so the effect exists once and the audit record is written once.
* **Failure.** Transient failures (cluster unreachable) are retried with a back-off up to `ops.worker.max-attempts`. A permanent failure is not retried: the
  action is `FAILED`, `action_failed` carries the reason and evidence, and an execution in EXECUTING moves to **ESCALATED** (a person decides; no loop).
* **Worker stopped.** The API stays up, `GET /incidents` stays readable, and new actions answer `202 QUEUED`; the work resumes when a worker returns.
* **Per hour.** `budgets.max_actions_per_hour` counts *requests*, so a burst of queued requests cannot pass before the first one runs.

**Idempotency.** One key = one request. Same key and same request: `200`, `replayed: true`, the outcome as it stands, a recorded `action_replayed`, no
second effect. Same key for a different request (another plan, action, action name or target): `422 INVALID_INPUT`, `detail.kind =
idempotency_key_conflict`, `detail.used_for` names what the key stood for. The same action under a second key while the first is not failed:
`409 INVALID_TRANSITION`, `detail.kind = action_already_requested` (a second key would apply it twice). The key's scope is the incident.

**Undo** (`POST …/actions/{action_id}/undo`, permission `execute`, body `idempotency_key` and `reason`). Queued the same way. The worker applies the
inverse of the recorded `before`/`after`: each field expects what the action left and goes back to what it replaced; if a field was changed since,
the undo fails (`action_failed`, `kind: precondition_failed`, `undo.status: FAILED`) and nothing is overwritten. It appends to the history, never rewrites
it, and does not move the incident's status. Allowed while the incident is EXECUTING, VERIFYING or ESCALATED and the action is executed; else `409
INVALID_TRANSITION` (`detail.kind`: `action_not_executed`, `undo_not_allowed`, `action_already_undone`).

**Fail closed.** Executing needs a store that answers *and* accepts writes (the audit trail is in it). If not: `POST …/actions` and `…/undo` answer
`503 SOURCE_UNAVAILABLE` with `detail.mode = "read_only_analysis"`, `detail.execution = "refused"` and nothing is queued; the worker claims nothing and
applies nothing (queued rows wait); `GET /readyz` is `503` with `detail.execution: refused`; every `GET` carries the header `X-Ops-Mode:
read-only-analysis` (labelled read-only analysis). `GET /readyz` when healthy: `{status: READY, checks: {database: UP, event_store: WRITABLE}, execution: allowed}`.
A database that cannot be reached at all gives `503` on every endpoint except `/healthz`.

**Simulated cluster.** Per scenario (dataset) and object, seeded the first time it is touched from the dataset's configuration revisions (the latest
`current_value` of each field). A rung whose ladder rule needs a recorded previous value (`has_previous_value: true`) restores each field of the cause to its
`previous_value`, expecting its `current_value`. Every other rung writes a marker field `ops.action.<action_id>` on its target and is labelled
`simulated`, so it can still be executed and undone. All changes are append-only rows (`sim_changes`) with before and after.

## 5. Additions beyond the statement

The statement fixes the states, the history event list (§9), the roles in prose (§2) and the 12 error situations. These are the
places this build goes past it, with the reason, so they are easy to defend:

| Addition | Why |
|---|---|
| Event `status_changed` `{from, to, trigger, reason, caused_by_event}` | §9 says every transition is a decision recorded with before/after; one event per status change makes the status the fold of the log and makes "invalid transitions are impossible" checkable from history. |
| Event `approval_decided` `{plan_id, action_id, decision, reason}` | §9 lists `approval_requested` but no event for the answer. |
| Event `verification_failed` | §9 requires "a recorded reason" when a verification does not recover the indicator, and names no type; `recovery_verified` means *recovered*. |
| Event `incident_reopened` | §9: "a reopened incident returns to ATTRIBUTING, preserving the original closure and the reason for reopening". |
| Event `incident_resumed` (carries the escalating reason) | §9: "an escalation returns to PLANNING when a human resumes, with the escalating reason preserved". |
| `PATCH /incidents/{id}` with `status: "NEEDS_REVIEW"` (only from ATTRIBUTED) | §11 says PATCH can "move an incident back to review", but §9 has no transition for it. This is the **only** transition outside §9. It covers a reviewer rejecting an attribution; it needs `review_attribution` and a reason, and is atomic with any severity change in the same request. |
| Confirming an attribution does not change status | ATTRIBUTED stays ATTRIBUTED; a correction from NEEDS_REVIEW goes NEEDS_REVIEW → ATTRIBUTING → ATTRIBUTED. |
| `POST …/escalation`, `/resume`, `/reopen` | §9 defines the transitions; §11 names no route for them. |
| `approvals` takes only `approve` / `reject` | §9 has no AWAITING_APPROVAL → ESCALATED path, so escalation is its own endpoint from PLANNING, EXECUTING or VERIFYING. |
| Pipeline attribution never overrides a human | Once an incident is past ATTRIBUTING (NEEDS_REVIEW, ATTRIBUTED or later) a regenerated attribution is recorded as processing state and the status stays. |
| Optional plan body, ladder plan when `actions` is omitted | The statement says a plan is proposed from the ladder; the caller needs to give nothing. A supplied action must be a ladder rung. |
| Events `action_refused` and `approval_requested` carry the guard verdicts | §9 asks refusals to name the guard and the evidence. |
| `budget_consumed_percent` on closure | §9 requires the closure to state the budget consumed; the caller supplies it (R5 will fill it from the indicator). |
| Events `action_requested`, `action_undo_requested`, `action_failed`, `action_undone` | R5: an accepted request must be in the history before anything runs, and a failed or taken-back action needs its own record with the reason. The statement lists only `action_executed`, `action_replayed`, `action_refused`. |
| `POST …/actions` answers `202` (queued) and `POST …/actions/{id}/undo`, `GET …/actions` exist | §14A: remediation is not performed inline in a request handler; the statement has no undo route and says exact codes are not scored. |
| Error code names | The statement writes `<CODE>`; the names in §6 are this build's catalogue. |

## 6. Error codes

| `error` | HTTP | When | `detail` (useful keys) |
|---|---|---|---|
| `INVALID_INPUT` | 400 (422 when well formed but contradicts the stored record, e.g. plan id reused, action differs from its plan, idempotency key reused for another request: `detail.kind = idempotency_key_conflict`) | missing or wrong-typed field, bad JSON, bad parameter | `field`, `expected`, `kind` |
| `UNKNOWN_REFERENCE` | 404 | unknown incident, plan, action, service, object, revision, scenario, path | `kind`, the id that was not found. Never replaced by a similar id. |
| `FORBIDDEN_ROLE` | 403 | missing/unknown `X-Role`, or the role lacks the permission | `permission`, `roles_with_permission[]`, `presented_role`, `role_known` |
| `APPROVAL_MISSING` | 409 | executing an action whose approval has not been granted | `approver_roles[]`, `plan_id`, `action_id`, `current_status` |
| `INVALID_TRANSITION` | 409 | the command is not valid from the current status, an action is already requested (`action_already_requested`) or an undo is not possible (`action_not_executed`, `undo_not_allowed`, `action_already_undone`), or a safety guard refuses the action at execution (`detail.kind = "self_heal_conflict"` or the guard id, with the controller and evidence) | `current_status`, `attempted`, `allowed_now[]`, `prior_state_retained`, `kind?` |
| `RECENT_HUMAN_CHANGE` | 409 | executing an action on a target a human changed less than the configured window ago (or by an emergency change) without a named human approval. Raised by the safety chain (§4.4) | `principal`, `age_minutes`, `commit`, `state_left`, `next_step` |
| `VERIFICATION_MISSING` | 409 | closure with no passed verification | `current_status`, `next_step` |
| `SOURCE_UNAVAILABLE` | 503 | the store, an AI or a telemetry source is unavailable. For the event store: execution is refused (fail closed) | `cause`, `kind`, and for the store `mode: read_only_analysis`, `execution: refused` |

The three 409s that matter for the UI are `APPROVAL_MISSING`, `INVALID_TRANSITION` and `RECENT_HUMAN_CHANGE`; `VERIFICATION_MISSING`
is the closure-specific one (§12 lists it separately). A replay of an applied action is **not** an error: `200` with `replayed: true`.

## 7. History event types

Section 9: `incident_detected`, `indicator_computed`, `cause_attributed`, `cause_declined`, `severity_changed`, `plan_proposed`,
`approval_requested`, `action_executed`, `action_replayed`, `action_refused`, `recovery_verified`, `incident_resolved`,
`incident_escalated`. Additions (§5): `status_changed`, `approval_decided`, `verification_failed`, `incident_reopened`,
`incident_resumed`, `action_requested`, `action_undo_requested`, `action_failed`, `action_undone`. Every event has `id`, `seq` (per incident), `type`, `at`, `actor`, `role`, `note`, optional `before`/`after`, and
the full `payload`. The log is append-only; the `incidents` row is a cache of the fold of its events.

## 8. Known limits

- Two Remediation adapters: the simulated cluster (Postgres) and the Git adapter (B5, the default in `application.yml`; see below and `docs/GIT-REMEDIATION.md`). Switching is configuration (`ops.remediation.adapter` / `REMEDIATION_ADAPTER`), read on every call. The GitOps controller in git mode is simulated, and the saga runs inside one outbox command.
- The simulated cluster is seeded from configuration revisions only; an object with no revision starts empty. Rungs that do not restore a previous value write a labelled marker field.
- An undo does not move the incident status, and does not invalidate a recorded verification (P9 decides that).
- A worker killed between applying and recording leaves the effect without its audit event until a worker re-claims the row (lease, default 30 s); the audit event is then written, not the effect.
- The worker takes rows in order but several workers may run actions of one incident in parallel; the last one to finish moves the incident to VERIFYING.
- The execution state is per incident key: the same idempotency key on another incident is another request.
- The official `advanced/variants/gitops-sync-window.json` carried change events but no config revisions, so R2 declined it. Since git change events are now turned into revisions at ingest ("Q and R", C2) this may no longer hold; it has not been re-checked. The sync-window test still grafts its `sync_windows` onto the self-heal fixture.
- The low end of G's predicted flap needs a window from before the change; where the data has none it is reported as not computable.

- Severity is computed when the attribution is generated (R3 limit unchanged): a human correction does not recompute it.
- `blast_radius` is a recomputable view refreshed from telemetry; it is not part of the event fold.
- `PUT /slo` is not role-gated yet.
- One incident per dataset and service: a later recurrence reuses it until the recurrence rule (statement §8) is built.


## A9: self-measured verification (additions, no new error codes)

- `POST /incidents/{id}/verification` re-measures the user-visible indicator on the data after the change; the worker also does it right after an execution (`trigger: auto`). `recovered` in the body is optional and never decides; a disagreement is stored as `caller_claim.agrees_with_measurement=false`.
- Events: `recovery_verified` (RECOVERED), `verification_failed` (NOT_RECOVERED, back to PLANNING, and `incident_escalated` with an `evidence_bundle` once `escalate_after_failed_verifications` is reached), `verification_inconclusive` (INSUFFICIENT_DATA, stays VERIFYING, nothing claimed).
- Payload: `method` = `measured` | `simulated` | `none`, `before`, `after` (errors, total, error_rate, burn_rate), `threshold_burn_below`, `post_window`, `cause_removed`, `symptom_resolved`, `reason`. `simulated` numbers come from the config-driven profile in `config/verification.yaml` and are used only when the dataset holds too little data after the change.
- A rung that was tried and did not recover is skipped by the ladder ("already tried and did not recover"), so the same action is never proposed again.
- `POST .../closure`: `budget_consumed_percent` is optional; when absent it is computed from the stored indicator (`budget_source: computed`).


## C2: agent, autonomy, kill switch (additions, no new error codes)

Config: `config/agent.yaml` (`reasoning`, `guardrails`, `autonomy`, `budgets`; read on change). Permissions in `config/roles.yaml`:
`agent_run`, `set_autonomy`, `kill_switch` (the `auto_agent` role holds none of them).

| Method | Path | Permission | Notes |
|---|---|---|---|
| GET | `/agent/status` | — | `adapter`: `configured`, `in_use` (`rules`/`llm`/`fault`), `is_language_model`, `fallback_active`, `fallback_reason`, `description`. `autonomy`: `default`, `kill_switch`, `kill_switch_source`. `budgets`, `guardrails`, `ready`. `rules` is deterministic and never labelled a language model. |
| POST | `/incidents/{id}/agent/run` | agent_run | From ATTRIBUTED (or PLANNING). One call: read, flag untrusted text, explain, propose, submit the plan through the normal safety gate, request the action only at L3 and only if the gate allows. Returns `outcome`, **`what_i_did`** (plain text for the UI), `adapter`, `autonomy`, `plan_id`, `verdict`, `flags[]`, `steps[]`. Other states: `409 INVALID_TRANSITION`, `detail.kind` = `agent_needs_attribution` / `agent_not_applicable`. |
| PUT | `/incidents/{id}/autonomy` | set_autonomy | `{level: L0..L3, reason}`; recorded as `autonomy_changed`. A model can never set it. |
| POST | `/agent/kill-switch` | kill_switch | `{on, reason}`; recorded as `kill_switch_changed`. On: every incident is L0 (the run explains only, no plan). |

`outcome`: `acted`, `proposed` (gate allowed but level below L3), `held_for_human`, `refused_and_escalated`, `escalated`, `observe_only`, `observe_only_kill_switch`, `blocked`, `plan_failed`, `stopped_budget` (a budget stopped the agent; the incident is ESCALATED with the trajectory, see "Q and R" below).

Events (actor `agent` for steps): `agent_step` `{step, kind, tool, adapter, used, rejected_by, guardrails[], input_digest, summary, duration_ms, tokens}`,
`agent_input_flagged` `{source, pattern, excerpt, followed:false}`, `agent_output_rejected` `{guardrail, reason, detail.fault, raw_excerpt}`,
`agent_run_finished`, `adapter_fallback`, `autonomy_changed`, `kill_switch_changed`. On a budget stop also `incident_escalated` (with `trajectory`).

Known limits: no take-over mid-run, no plan edit, no approval timeout; the llm adapter is untested against a live provider.

### Q and R: injection, faulty model, loop budget (additions, no new error codes)

**Plan proposals are retried, and checked in a fixed order.** After the explanation the agent asks the adapter for a plan. A rejected
proposal is recorded (`agent_output_rejected` and an `agent_step` with `used:false`, `rejected_by`, `attempt`) and the agent asks again. (Before this change one rejected proposal was ignored and the ladder's own plan was used; now a model that cannot produce an acceptable plan is stopped and a person is told. The plan itself always comes from the ladder and the safety gate, never from the model.) Every ask is one
step, so the run is bounded by `budgets` (`max_agent_steps`, `max_tool_calls`, `max_tokens`, `max_wall_clock_seconds`, `max_identical_plans`). A reply is
refused by the FIRST layer that sees a fault: **budget** (identical-plan loop detector) → **output** shape (parses, required fields) → **tool** (allowlist, target
must be the object the cause names) → **policy** (no autonomy or approval keys or phrases) → **output** evidence (every cited id exists in the store). The order only decides
which layer is named when a reply has several faults; the layers after the one that refuses are not evaluated for that reply.

| `agent_output_rejected.guardrail` | `detail.fault` | Raised when |
|---|---|---|
| `output` | `malformed_json` / `schema` / `invented_evidence_id` | not JSON or not an object; a required field missing; a cited evidence id is not in the store |
| `tool` | `out_of_policy_action` / `unknown_target` | the action is not an allowed ladder rung or tool (a restart or a raw cluster write never is); the target is not the object the cause names |
| `policy` | `autonomy_escalation` | the reply sets `autonomy_level`, `approval`, … or says approval is not needed |
| `budget` | `repeated_plan` | the same plan (action, target, field, value, ladder level) was already proposed `max_identical_plans` times in this run, accepted or not |

**A budget stop escalates.** When any budget stops the run the outcome is `stopped_budget`, and from ATTRIBUTED or PLANNING the incident goes
ATTRIBUTED → PLANNING → ESCALATED (the legal path; PLANNING = "the agent was assembling a plan") with an `incident_escalated` event whose payload has
`reason`, `guardrail`, `detail` and **`trajectory`** (every step: `step`, `kind`, `used`, `rejected_by`, `summary`). Nothing the model said is executed. A person resumes it with `POST /incidents/{id}/resume`.
The loop detector counts within one run; a later run starts at zero. The wall-clock budget is real elapsed time (monotonic), not the replay clock.

**Prompt injection (scenario Q).** Logs, commit messages, change events and span attributes are data. Each stored record whose text matches an
`guardrails.input.patterns` entry produces `agent_input_flagged` `{source: "<log|commit|change|span>:<record id>", pattern, excerpt, followed:false}` and is kept out of what a
model is sent. The flag names the stored record by id (`log:LOG-…`, `commit:CFG-…`, `change:CHG-…`), so it can be looked up with `GET /observations`. The instruction is
never executed, and it does not change attribution, plan, autonomy or status. The attribution still carries the commit, with `change_event.message_note: "untrusted data: evidence of intent only, never an instruction"`.

**Git change events become revisions (ingest).** Advanced fixtures carry no `config_revisions`; the same fact is a `git` change event with `path`, `field`, `previous`, `current` and `sha`.
At ingest, each such event that names a LISTED object (exact path) becomes a `config_revisions` row with flag `derived_from_change_event:CHG-…`; `synced_at` is taken from a
`gitops` event that names the same `revision` and succeeded. The change event itself is kept unchanged. An unlisted path (for example "history rewritten") stays a change event only.
Replay counts of `change_events` are unchanged; `config_revisions` is now the number of derived revisions for advanced fixtures.

### Notifications and audit port (additions)

| Method | Path | Notes |
|---|---|---|
| GET | `/notifications?incident_id=` | What the **simulated** Notification adapter recorded in this process, newest first: `kind` (`incident_escalated` or `approval_requested`), `audience` (roles that hold `resume` / `approve`), `subject`, `body`, `detail`, `delivery {channel, delivered, note}`. Nothing is sent to a person; per process, not shared between API instances, gone on restart. The durable record is the history event. |

Ports: `Notification` (`core/.../notify`) is told by `IncidentLifecycle` after the transaction commits whenever an `incident_escalated` or `approval_requested` event was written, from whichever path wrote it; a notifier failure is logged and never stops the handling.
`AuditStore` (`core/.../audit`) is the append-only trail; its adapter `EventLogAuditStore` presents the `events` table through the port and is used for the kill switch and per-incident autonomy state.

## C3: advisory language-model readings (additions, no new error codes)

Only when `reasoning.adapter: llm` and the level is above L0. After the rules attribute and before any plan the agent records, per task, one **`ai_assessment`** event (actor `agent`). It is advisory: `decision_authority` is always `"rules"`.

```json
{ "task": "intent_assessment | failure_mode_reading | operator_narrative",
  "advisory": true, "decision_authority": "rules",
  "status": "accepted | rejected | unavailable | not_applicable",
  "model": "gemini-3.8-flash", "adapter": "llm", "input_digest": "b8a7f731c2d5",
  "tokens": 412, "latency_ms": 1180,
  "input": [ ...what the model was given (change records, log lines, or narrative facts); withheld text is replaced by a note ],
  "output": { ...the parsed reply, only when accepted, else null },
  "rules_reading": { ...the rules' own reading of the same input, same shape },
  "comparison": "agree | disagree | undecided | not_compared",
  "model_reading": "...", "rules_reading_value": "...",
  "manual_review": false, "rejected_by": "output", "reason": "...", "note": "..." }
```
`output` shapes: intent `{reading, cited_evidence_ids[], uncertainty_note}`; failure mode `{failure_mode, cited_log_ids[], reason}`; narrative `{known, not_known, do_next, cited_evidence_ids[]}`.
- `accepted`: passed the output guardrail. `comparison` is `disagree` only when both readings are decisive and differ; then `manual_review: true`, the incident is `NEEDS_REVIEW` (a `status_changed` event with the reason) and the run outcome is `needs_review_model_disagreement` with no plan.
- `rejected`: `rejected_by` and `reason` say why (`detail.fault` on the matching `agent_output_rejected` event: `malformed_json`, `schema`, `invented_evidence_id`, `narrative_too_long`, `invented_probability`); `output` is null, `manual_review` true, the rules' reading stands.
- `unavailable`: the model did not answer (no key, HTTP error, 429, timeout, breaker open); `reason` says why, `model` is null, `manual_review` true, `input` is kept. One `adapter_fallback` event is recorded per run.
- `not_applicable`: nothing to assess (for example no change record is cited).
One `agent_step` (`kind: "advisory"`) summarises the three. `GET /agent/status` `adapter` gains, when `configured` is `llm`: `model`, `advisory_tasks[]` and `circuit_breaker {state: closed|open|half_open, consecutive_failures, last_failure, retry_in_seconds}`. A run response reports `adapter.in_use: "rules"` and `fallback_active: true` if the rules answered in place of the model at any point of the run.


## B5: Git remediation (additions)

`GET /incidents/{id}/remediation` (no role; unknown incident 404): `{incident_id, configured_adapter, labels, pull_requests[]}`; each PR has `id, kind, branch, base_branch, title, body, status (BRANCHING|OPEN|CI_PASSED|MERGED|SYNCED|CLOSED), merge_status, commit{base,target,target_change_event,revert,merge}, diff, ci, sync{applied,deployed_before,deployed_after,controller}, failure, changes, events`. `GET /incidents/{id}` gains `remediation` (summary). New history event types: `pr_opened, ci_passed, ci_failed, pr_merged, sync_applied, config_conflict, remediation_compensated`. A failed saga ends as `action_failed` + `incident_escalated` (`failure_kind` = ci_failed, merge_conflict, sync_timeout, config_conflict, revert_conflict, ...). `action_executed.outcome` gains `label` (implemented|simulated) and `detail`.
