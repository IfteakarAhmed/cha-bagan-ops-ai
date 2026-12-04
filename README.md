# CHA-BAGAN OPS AI

Agentic incident commander for a service mesh. Team **Cosmic Quartet**, AI Builders Hackathon 2026 finale.

It takes telemetry from a failing service mesh, works out what failed and why, plans the least invasive fix, **refuses or holds
the fix when a safety rule says a person must decide**, applies it through a queue and a worker, re-measures whether the
indicator recovered, and only then lets a human close the incident. Every decision is an append-only history event.

> **Read this first.** The input is the organizers' fixtures replayed into Postgres, not live telemetry. Attribution is
> deterministic rules. The default reasoner is `rules`: **no language model answers in the default setup.** The fix is
> executed against a simulated cluster. Scenario A's "recovered" numbers are a labelled simulated profile, because the
> fixture has no data after the change. The operator console is a stub (a health badge). See [Known limitations](#known-limitations)
> and the claim-by-claim table in [docs/RULES-OF-EVIDENCE.md](docs/RULES-OF-EVIDENCE.md).

Pipeline: Collect → Observe → Correlate → Attribute → Decide → Remediate → Verify → Learn. Built here: replay, SLI/burn, attribution,
blast radius and severity, ladder and safety gate, queued execution, verification, closure, and a one-call agent with guardrails.
Not built: live telemetry adapters, GitOps/PR remediation, the operator UI, the Part II telemetry stack wiring, multi-instance (R17), Learn (R14).

## Architecture in six lines

1. `core/` is pure Java 21 (domain, ports, rules); `app/` is Spring Boot 3 (REST, JDBC, adapters). One jar, two profiles: `api` and `worker`. [ADR 0001](docs/adr/0001-hexagonal-architecture.md)
2. Postgres 16 holds an append-only `events` table (source of truth) plus projections, replayed fixture observations, an outbox and the simulated cluster. [ADR 0002](docs/adr/0002-event-sourcing.md)
3. Fixtures enter through an anti-corruption layer (`app/ingest`) and are read through the `MetricsQuery` / `LogQuery` / `TraceQuery` / `ChangeEventSource` ports (fixture adapters only).
4. Attribution, impact, ladder, gate and verification are pure functions of stored data plus `config/*.yaml`; nothing names a scenario or an ID.
5. `POST …/actions` only queues (event + outbox row + idempotency row in one transaction); the worker claims with `SKIP LOCKED` and applies. [ADR 0003](docs/adr/0003-outbox-worker-idempotency.md)
6. Eight guards run in a configured order before every plan and action ([ADR 0004](docs/adr/0004-safety-gate-chain.md)); recovery is re-measured, never assumed ([ADR 0005](docs/adr/0005-verification-by-remeasurement.md)).

## Prerequisites

- **JDK 21** (the machine default may be newer; Maven needs 21), Docker (for Postgres 16), Node 20+ (frontend stub only).
- No Maven install: use `./mvnw`.

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 21)   # macOS; on Linux point JAVA_HOME at a JDK 21
```

## Run

```bash
cp .env.example .env                                 # placeholders only; .env is never committed
docker compose up -d db                              # Postgres 16 on host port 5433 (DB_PORT overrides)
./mvnw -q package -DskipTests                        # builds app/target/app-0.1.0-SNAPSHOT.jar (use ./mvnw verify to run the tests; needs the DB)
```

Each of these in its own terminal:

```bash
java -jar app/target/app-0.1.0-SNAPSHOT.jar --spring.profiles.active=api       # API on :8001 (SERVER_PORT to change)
java -jar app/target/app-0.1.0-SNAPSHOT.jar --spring.profiles.active=worker    # worker health on :8003; executes queued actions
cd frontend && npm install && npm run dev                                       # stub on http://localhost:5173
```

- **The API listens on 8001, not 8080.** 8080 appears only in `stack/lb/nginx.conf`, a load-balancer template that is not part of the demo.
- Without the worker, `POST …/actions` still answers `202 QUEUED`; nothing is applied until a worker runs.
- Health: `GET /healthz` (process), `GET /readyz` (database and event store writable). OpenAPI JSON: `GET /v3/api-docs` (no Swagger UI is bundled).
- Roles are headers, not logins: `X-Actor: <name>` and `X-Role: sre_oncall | platform_engineer | service_owner | eng_manager | auto_agent` ([config/roles.yaml](config/roles.yaml)). There is no authentication.

## Demo path: scenario A, end to end

Full script with talk track: [docs/DEMO-SCRIPT.md](docs/DEMO-SCRIPT.md). The calls, as run against this build:

```bash
B=localhost:8001; J='Content-Type: application/json'
curl -s -XPOST $B/admin/reset -H 'X-Actor: demo' -H 'X-Role: platform_engineer'              # clears events, incidents and datasets
curl -s -XPOST "$B/scenarios/replay?file=corrected/scenario-A.compact.json"                   # load the fixture (30,000 request rows)
curl -s "$B/scenarios/corrected-scenario-A/attribution"                                       # opens INC-0001, attributes, sets severity
curl -s -XPOST $B/incidents/INC-0001/plans -H "$J" -H 'X-Actor: auto-agent' -H 'X-Role: auto_agent' -d '{}'   # gate: held_for_approval
curl -s -XPOST $B/incidents/INC-0001/approvals -H "$J" -H 'X-Actor: sre-demo' -H 'X-Role: sre_oncall' -d '{"plan_id":"PLAN-001","decision":"approve"}'
curl -s -XPOST $B/incidents/INC-0001/actions -H "$J" -H 'X-Actor: sre-demo' -H 'X-Role: sre_oncall' \
  -d '{"plan_id":"PLAN-001","action_id":"ACT-001","action":"roll_back","target":"DestinationRule/ledger-service","idempotency_key":"k1"}'   # 202 QUEUED
curl -s $B/incidents/INC-0001                                                                  # worker applied it; VERIFYING with a verification record
curl -s -XPOST $B/incidents/INC-0001/closure -H "$J" -H 'X-Actor: maya' -H 'X-Role: eng_manager' -d '{"recovery":"Rolled back the DestinationRule"}'
```

What you will see: 4,260 of 30,000 requests failed (14.2%, burn 142× against a 99.9% objective); cause = `DestinationRule/ledger-service`,
`maxConnections` 200→20 and `http1MaxPendingRequests` 1024→10 in one commit; ruled-out alternatives listed; plan `roll_back` held by the blast-radius and
autonomy guards; an execution before approval answers `409 APPROVAL_MISSING`; after approval the worker applies it to the **simulated** cluster; verification
says `method: "simulated"`; closure only by a role that may close.

Other scenarios that run through the same API (observed or covered by tests): B–E attribution and impact, **F** (plan held: a person changed the object 22 min earlier and the commit is an emergency change),
**G** (plan refused and escalated: Argo CD self-heal would revert the change). See limitations for H and the advanced scenarios.

## Ingest and replay

`POST /scenarios/replay?file=<path under fixtures/>` loads a fixture and returns a stable `dataset_id` (`corrected/scenario-A.compact.json` becomes `corrected-scenario-A`).
Same content and directory: `unchanged`; changed content: replaced in one transaction. Unknown services and objects are kept verbatim and flagged, never mapped to a similar name.
`scenario=` on read endpoints accepts a `dataset_id`, a path, or a label matching exactly one dataset (several: `400 ambiguous_scenario`).
Config: `FIXTURES_DIR`, `DIRECTORY_PATH` (`config/directory.yaml`, re-read on change), `CLOCK_MODE` (`fixture` | `system`; the fixture clock returns `context.decision_time`, else `window.end`).
All endpoints, error codes and event types: [docs/API-CONTRACT.md](docs/API-CONTRACT.md).

## Layout

| Path | What |
|---|---|
| `core/` | Pure domain: `slo`, `attribution`, `impact`, `incident` (state machine, roles, projection fold), `remediation` (ladder), `safety` (guards), `verify`, `agent` (guardrails, reasoner port), `observe` (ports) |
| `app/` | Spring: `api` (controllers, error catalogue), `ingest` (fixture ACL, clock), `store` (event log, outbox, fixture query adapters), `worker`, `agent`, `remediation` (simulated cluster), `incident`, `safety`, `slo`, `attribution`, `impact` |
| `app/src/main/resources/db/migration/` | Flyway `V1`–`V9` |
| `config/` | `slo`, `attribution`, `impact`, `ladder`, `safety`, `verification`, `agent`, `roles`, `directory` YAML; re-read when the file changes |
| `fixtures/`, `tests/acceptance/` | Organizer scenarios and expected numbers (`fixtures/corrected/` is the reading we use) |
| `frontend/` | React + Vite + Tailwind **stub**: polls `/readyz` and shows a badge |
| `stack/`, `tools/` | Organizer-provided telemetry stack, nginx template and fixture scripts; not wired into the app |
| `docs/` | `API-CONTRACT.md` (endpoints, errors, events), `IMPACT.md`, `statement.md`, ADRs, evidence table, demo script |

Reading used: the **corrected** fixtures (`fixtures/corrected/`, statement Section 17). The default `long_window_assumption` in `config/slo.yaml` is `extrapolate`
(A burns 142× on the 1 h window); the other assumption, `clean_prior` (11.8×), is always computed and returned beside it.

## Tests

`./mvnw verify` (needs the DB up) runs unit tests in `core/` and Spring tests in `app/`, including `ArchitectureTest`, golden tests for the SLI numbers (`SliGoldenTest`),
attribution, impact and the gate, and execution tests (replay, parallel keys, killed worker, fail-closed). I did not re-run the suite while writing these docs; run it before relying on a pass.
Not written: a chaos test of Collector/LLM outages, a regenerated-seed run (`tools/make_fixtures.py --seed 7`), contract tests per port.

## Known limitations

- **No operator UI.** `frontend/` shows API readiness only. The demo is `curl` plus JSON. `PLAN.md` slices P6 and P12 are open.
- **Fixtures only.** Every telemetry port has a fixture adapter and nothing else. No Prometheus, Loki or Tempo adapter; `stack/` is not connected to the app.
- **Attribution is rules** (`config/attribution.yaml`), and the operator wording is templates. Where the evidence is thin it declines (`NEEDS_REVIEW`) rather than guesses. Scenario **H** and **Q** are declined by attribution in this build (observed for H), so the no-loop and injection-end-to-end demos cannot run from the fixtures; injection handling is tested on a planted attributed dataset.
- **Remediation is simulated** (`app/.../remediation/SimulatedClusterRemediation.java`, Postgres tables `sim_objects`, `sim_changes`). No GitOps, no git-PR adapter, no saga compensation.
- **Verification in scenario A is simulated**: the fixture holds no requests after the change, so the labelled profile in `config/verification.yaml` supplies burn 0.2×. The measured path exists and is unit-tested in `core/`, but no fixture in the demo path exercises it end to end.
- **Default reasoner is `rules`.** The `llm` adapter (OpenAI-compatible HTTP) exists in `ReasonerSelector` but has **never been run against a live provider**; with no key it falls back to `rules` and says so on `GET /agent/status`. Only `LLM_API_KEY` from `.env.example` is read; the other `LLM_*` variables there are unused (provider, model and URL come from `config/agent.yaml`).
- **Single API instance, single worker.** Multi-instance (R17), two API instances behind nginx, and killing one mid-incident are not done. `SKIP LOCKED` and leases are implemented and tested with simulated workers inside one JVM, not shown across processes.
- **Not built:** R7 (own telemetry), R8 (72 h evaluator, OpenSLO export), R9–R10 live correlation and the advanced scenarios I–P, R11–R12 saga and git remediation, R13, R14 (calibration, learning), approval timeout, plan editing, mid-run take-over, wall-clock agent budget (see `docs/API-CONTRACT.md` §8 and "C2").
- **Gaps in the contract:** `PUT /slo` is not role-gated; there is no authentication (roles come from a header); severity is not recomputed after a human correction; one incident per dataset and service.
- **`PLAN.md` checklist is partly stale** (several slices done in code are still unticked). The commits and this README are the better guide.
- `POST /admin/reset` truncates the event store, incidents, datasets, outbox and simulated cluster. It is for local demos.
