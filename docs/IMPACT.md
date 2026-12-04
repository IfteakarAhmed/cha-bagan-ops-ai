# R3 — blast radius, retry amplification and severity

Code: `core/impact` (pure), `app/impact` (config, severity writes), `app/api/IncidentController`. Config: `config/impact.yaml`
(retry counters, replica gauges, severity rules) and the ladder in `config/slo.yaml`.

## API
| Method | Path | What |
|---|---|---|
| GET | `/scenarios/{dataset}/attribution` | R2 attribution; also computes and records the incident's severity (`impact`, `severity` in the body) |
| GET | `/scenarios/{dataset}/impact` | The same `impact` object as a read: error rates, retry amplification, blast radius, severity. Opens no incident |
| PATCH | `/incidents/{id}` | `{severity: SEV-1\|SEV-2\|SEV-3, reason, actor}`. Validation order: fields, incident id (404 `UNKNOWN_REFERENCE`), idempotency, role (403 `FORBIDDEN_ROLE`), state. Also takes `status: NEEDS_REVIEW` (see docs/API-CONTRACT.md) |

Every set or change of severity is a `severity_changed` event in the incident stream (`before`, `after`, `reason`, `factors`,
actor `system` for the platform, the person's name for PATCH). The same submission twice is a 200 with `replayed: true`
and an `action_replayed` event. A person's severity is kept: later computations are shown as `computed_severity` beside it.
Columns on `incidents` (migration V5): `severity`, `severity_reason`, `severity_set_by`, `blast_radius` (jsonb).

## Blast radius
Built from `context.edge_path` (a list in a sequence is a set of parallel branches). Along the real call direction only: the
failing service and the services that call it, nearest first, each with its call path. Siblings, dependencies, services off
the edge path and look-alike names are never added; each directory service left out is listed in `not_affected` with the reason.
A canary stays the canary subset, a crashed pod stays that replica (`1 of 6; 5 of 6 ready`). When the cause is declined the
radius is where the failing evidence points (`failing_services`) and the scope says so. Routes are the user-visible routes
that failed, with request count, failures and error rate; healthy routes are named.

## Retry amplification and the budget
From the proxy counters (`config/impact.yaml: retry`), cross-checked against the request rows, formulas and counters shown:
failed attempts = user-visible failures + retries; attempts per failed request = failed attempts / user-visible failures;
failed-attempt rate = failed attempts / attempts sent; load amplification = attempts / (attempts - retries).
The error budget is charged on the user-visible failures only (`budget_charge` says how many were charged and how many
retried attempts were not).

## Severity (SeverityPolicy)
Rules in order, first match decides, all shown as `factors`; no log or report count is an input.
1. **UNATTRIBUTED** — the attribution was declined. The burn and every fired tier are still stated, and a real burn is "not downgraded".
2. **SEV-1** — a fired ladder tier whose action is in `sev1_actions` (page) under `long_window_assumption`. The reason lists every fired tier (page and ticket) and what the other assumption would say.
3. **SEV-2** — confined to a canary subset, one replica, an internal dependency off the edge path, or one route.
4. **SEV-3** — otherwise. If only ticket tiers fire: "burning above ticket threshold, below page threshold".

## Stand-in evidence (R2, stats fallback)
When the mesh stats that tell mechanisms apart are not collected, the mechanism may be inferred and the evidence gate is met
with weaker items. They carry `stand_in: true`, start with `STAND-IN (weaker evidence)`, and the summary, notes and the
`cause_attributed` history note say so. The missing stat is listed under `missing_evidence`.

## Known limitation
- **Known limitation: severity is not recomputed after a human correction of the attribution, or after `PUT /slo`.** It is computed when
  the attribution is generated and recorded. A person correcting the cause (`POST /incidents/{id}/attribution`) or changing the
  objective, ladder or assumption (`PUT /slo`) leaves the stored severity as it was; `GET /scenarios/{dataset}/attribution`
  (or `/impact`) recomputes it on demand and shows the result as `computed_severity`. Not recomputed by the P5 lifecycle either (see docs/API-CONTRACT.md §8).
- Journeys are the user-visible routes that fail; the data does not say which route calls which dependency, so the radius does not claim it.
