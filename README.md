# CHA-BAGAN OPS AI

Agentic incident commander for a service mesh. Team **Cosmic Quartet**, AI Builders Hackathon 2026 finale.

It takes telemetry from a failing service mesh, works out what failed and why, plans the least invasive fix, **refuses or holds
the fix when a safety rule says a person must decide**, applies it through a queue and a worker, re-measures whether the
indicator recovered, and only then lets a human close the incident. Every decision is an append-only history event.

> **Read this first.** The input is the organizers' fixtures replayed into Postgres, not live telemetry. Attribution is
> deterministic rules. The default reasoner is `rules`: **no language model answers in the default setup.** A local model
> (`qwen2.5:7b-instruct` via Ollama) can be switched on with `adapter: llm` for three advisory readings that never decide; see [AI approach](#ai-approach).
> The default adapter (`application.yml`, `REMEDIATION_ADAPTER`) is `git`: the fix is a real revert, pull request, CI check and merge in a local sandbox git repository, and the GitOps controller that syncs it is **simulated**. `REMEDIATION_ADAPTER=simulated` applies it to a simulated cluster (Postgres tables) instead (see [Git remediation](#git-remediation)). Scenario A's "recovered" numbers are a labelled
> simulated profile, because the fixture has no data after the change. The operator console (`frontend/`) covers the incident flow only. See [Known limitations](#known-limitations)
> and the claim-by-claim table in [docs/RULES-OF-EVIDENCE.md](docs/RULES-OF-EVIDENCE.md).

Pipeline: Collect → Observe → Correlate → Attribute → Decide → Remediate → Verify → Learn. Built here: replay, SLI/burn, attribution,
blast radius and severity, ladder and safety gate, queued execution, verification, closure, and a one-call agent with guardrails.
Not built: live telemetry adapters, a hosted Git service or real GitOps controller, the Part II telemetry stack wiring, multi-instance (R17) and Learn (R14).

### Status labels used in this repo

| Label | Meaning |
|---|---|
| **implemented** | The code exists and runs here. It says nothing about whether the data is real. Git remediation is *implemented (git)* with the controller *simulated*. |
| **simulated** | The effect or number comes from a stand-in (simulated cluster, labelled verification profile, long-window assumption). |
| **measured** | Computed from stored observations (replayed fixture rows), not assumed. |
| **proposed** | Designed but not built, or built but never run the way the claim implies. |

## Architecture in six lines (all ADRs in [docs/adr/](docs/adr/))

1. `core/` is pure Java 21 (domain, ports, rules); `app/` is Spring Boot 3 (REST, JDBC, adapters). One jar, two profiles: `api` and `worker`. [ADR 0001](docs/adr/0001-hexagonal-architecture.md)
2. Postgres 16 holds an append-only `events` table (source of truth) plus projections, replayed fixture observations, an outbox and the simulated cluster. [ADR 0002](docs/adr/0002-event-sourcing.md)
3. Fixtures enter through an anti-corruption layer (`app/ingest`) and are read through the `MetricsQuery` / `LogQuery` / `TraceQuery` / `ChangeEventSource` ports (fixture adapters only).
4. Attribution, impact, ladder, gate and verification are pure functions of stored data plus `config/*.yaml`; nothing names a scenario or an ID.
5. `POST …/actions` only queues (event + outbox row + idempotency row in one transaction); the worker claims with `SKIP LOCKED` and applies. [ADR 0002](docs/adr/0002-event-sourcing.md)
6. Eight guards run in a configured order before every plan and action ([ADR 0003](docs/adr/0003-safety-gate-chain.md)); recovery is re-measured, never assumed ([ADR 0002](docs/adr/0002-event-sourcing.md)). Remediation avoids fighting GitOps ([ADR 0004](docs/adr/0004-remediation-avoids-fighting-gitops.md)); guardrails live outside the model ([ADR 0005](docs/adr/0005-guardrails-outside-the-model.md)). Diagrams: [docs/C4.md](docs/C4.md).

## Prerequisites

- **JDK 21** (the machine default may be newer; Maven needs 21), Docker (for Postgres 16), and **Node 20.19+ or 22.12+** with npm (for the operator console; Vite 8 requires it).
- No Maven install: use `./mvnw`.

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 21)   # macOS; on Linux point JAVA_HOME at a JDK 21
```

## Quick start: five commands

Repository root, JDK 21 and Docker (see Prerequisites). Commands 3-5 each need their own terminal.

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 21) && cp .env.example .env && docker compose up -d db   # 1. Postgres 16 on :5433
./mvnw -q package -DskipTests                                                                       # 2. builds app/target/app-0.1.0-SNAPSHOT.jar
java -jar app/target/app-0.1.0-SNAPSHOT.jar --spring.profiles.active=api                            # 3. API on :8001
java -jar app/target/app-0.1.0-SNAPSHOT.jar --spring.profiles.active=worker                         # 4. worker (applies queued actions)
cd frontend && npm ci && VITE_USE_MOCKS=false VITE_API_BASE=http://localhost:8001 npm run dev       # 5. console on :5173
```

Open http://localhost:5173, then *Scenario Runner → Run scenario A end to end* (demo path below). The two `java -jar` commands need the `export JAVA_HOME` from command 1 in their shell.
I wrote these five from the existing Run section and the Maven/compose files; I did not execute them while writing this README.

## Reset

```bash
curl -s -XPOST localhost:8001/admin/reset -H 'X-Actor: demo' -H 'X-Role: platform_engineer'
```

Truncates events, incidents, datasets, outbox and the simulated cluster (role `platform_engineer` holds the `reset` permission). It is for local demos; reload the console afterwards so no old `INC-0001` is shown.
`docker compose down -v` additionally drops the database volume.

## Scenarios A-H: results

Readings from `fixtures/corrected/` (statement Section 17), recorded by `scripts/sweep.sh` on 2026-12-05 (145 passed, 0 failed, in both `simulated` and `git` mode) and written up in [docs/RULES-OF-EVIDENCE.md](docs/RULES-OF-EVIDENCE.md) ("Measured results").
**I did not re-run the sweep while writing this README**; numbers below are copied from that record and the expected values in `tests/acceptance/cases-part1.json`. Re-run `scripts/sweep.sh` against a live API to reproduce.

| Scenario | What the platform reports | Label |
|---|---|---|
| **A** Connection pool collapsed | 4,260 of 30,000 failed (14.2%), burn 142× on 5 m. Cause: `DestinationRule/ledger-service` `maxConnections` 200→20 (and `http1MaxPendingRequests`), commit `a41f9c2`, 7 alternatives ruled out. Plan `roll_back` **held** for approval; execution without approval = `409`. Verification is `simulated` (burn 0.2×) because the fixture has no rows after the change. | SLI and attribution: measured; the fix and its verification: simulated |
| **B** Canary failing | 4,242 canary failures removed; 18 of 25,758 user-visible, burn 0.7×, no page. Attributed to the canary route, not the service. | measured |
| **C** Mesh shedding | 9,000 requests excluded by the local-rate-limit rule; user-visible rate 0.5% shown apart from the raw 30.35%. | measured |
| **D** Retries amplified | 3,600 of 32,400 attempts failed (11.1%); 3 attempts per failed request; amplification 1.08× from the proxy counters; budget charged on the 1,200 user-visible failures. Attribution is **declined** (no cause named). | measured |
| **E** One pod crashed | SEV-2, the crashed pod is named, the service is listed as not the cause, burn 0.4×, no tier fires. | measured |
| **F** Human just changed it | Plan **held** (human changed it 22 min earlier, declared emergency commit); execution without approval = `409 RECENT_HUMAN_CHANGE`; nothing executed. | implemented |
| **G** Two controllers fight | Plan **refused and escalated** by `self_heal_owner` (Argo CD self-heal would revert it). Flap high end 14.2% computed; the low end is reported as not computable. | implemented |
| **H** Remediation fails | Attributed (`DestinationRule/ledger-service`, `maxConnections` 0→20). Rollback applied (real revert and merge with the default git adapter; simulated cluster with `REMEDIATION_ADAPTER=simulated`), verification **measured**: 18,000 of 18,000 still failing, `NOT_RECOVERED`; one plan, one action, one escalation with evidence bundle; no retry loop. | verification: measured; the fix: simulated |

Advanced scenarios I-R: Q (prompt injection in a commit and a log line) is covered end to end by a test and flagged, not followed; R replays recorded model faults. I-P attributions were not reviewed against expected outcomes. See [docs/RULES-OF-EVIDENCE.md](docs/RULES-OF-EVIDENCE.md).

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
cd frontend && npm ci
VITE_USE_MOCKS=false VITE_API_BASE=http://localhost:8001 npm run dev            # operator console on http://localhost:5173, talking to the real API
```

**Operator console (`frontend/`).** Open http://localhost:5173, keep the role selector on *SRE on call*, and use *Scenario Runner → Run scenario A end to end*, then follow the Guided view (next section).

- **Real API vs mock mode.** The two variables above are required for the real API. The committed defaults (`frontend/.env.development`, `.env.production`) are `VITE_USE_MOCKS=true` and `VITE_API_BASE=http://localhost:8080`:
  a plain `npm run dev` runs the UI against built-in **mock data with no backend at all** (fallback for when Docker or Java is unavailable; mock panels are badged). It does not show real results.
- **API port.** The API defaults to **8001** (`SERVER_PORT`), so `VITE_API_BASE` must say 8001 unless you started the API on another port. To use **8080** (the nginx load-balancer template in `stack/lb/nginx.conf`, not part of the demo), start the API with `SERVER_PORT=8080` and set `VITE_API_BASE=http://localhost:8080`.
- **Console port and CORS.** The API allows the origins `http://localhost:5173`, `http://127.0.0.1:5173` and `http://localhost:5174`. If another process holds 5173 Vite moves to 5174 (still allowed); for any other origin set `CORS_ALLOWED_ORIGINS`.
- **Personal overrides** go in `frontend/.env.development.local` (git-ignored; never commit it). Production build: `cd frontend && npm run build` (output `frontend/dist/`, also ignored).

- **The API listens on 8001, not 8080.** 8080 appears only in `stack/lb/nginx.conf`, a load-balancer template that is not part of the demo.
- Without the worker, `POST …/actions` still answers `202 QUEUED`; nothing is applied until a worker runs.
- Health: `GET /healthz` (process), `GET /readyz` (database and event store writable). OpenAPI JSON: `GET /v3/api-docs` (no Swagger UI is bundled).
- Roles are headers, not logins: `X-Actor: <name>` and `X-Role: sre_oncall | platform_engineer | service_owner | eng_manager | auto_agent` ([config/roles.yaml](config/roles.yaml)). There is no authentication.

## Demo path: scenario A, end to end

Full script with talk track: [docs/DEMO-SCRIPT.md](docs/DEMO-SCRIPT.md).

**In the console** (verified against the real API): *Scenario Runner → Run scenario A end to end* replays the fixture, attributes the cause and opens `INC-0001` in the **Guided view** (Found → Cause → Plan → Approve → Fix → Verified).
Click **Propose plan** (the safety gate **holds** it: blast radius and autonomy level), **Approve fix**, **Run fix** (queued; the worker applies it), then **Close incident** once it shows *Fixed and verified*, labelled `simulated`.
*Show details* under each step opens the attribution with evidence and ruled-out alternatives, the recovery ladder, the eight-guard gate table, the blast radius and the history. The *Expert view* toggle shows the same incident with every panel open.

**The same flow with curl** (backup; also what the console calls):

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

## Git remediation

Label: **implemented (git)**, controller **simulated**. Default adapter is `git` (`REMEDIATION_ADAPTER`, property `ops.remediation.adapter`, read on every call; the test suite pins `simulated`); `REMEDIATION_ADAPTER=simulated` switches to the simulated cluster. Settings: `config/gitops.yaml`. Details: [docs/GIT-REMEDIATION.md](docs/GIT-REMEDIATION.md), [ADR 0004](docs/adr/0004-remediation-avoids-fighting-gitops.md).

An approved `roll_back` becomes: sandbox repository `managed-config/<dataset>/` (git-ignored) → branch `revert/<incident>-<short-hash>` + `git revert` → pull request record (`git_prs`) → CI (`scripts/managed-config-ci.py`: schema, bounds, secrets) → merge → simulated controller sync → verification. Any failure after the branch exists compensates (revert the merge, close the PR, delete the branch) and escalates the incident. Read it with `GET /incidents/{id}/remediation`.

```bash
./mvnw -q package -DskipTests                  # the demo needs the jar and Postgres up (docker compose up -d db)
scripts/git-remediation-demo.sh                # happy path: prints the PR (id, branch, diff), CI result, sync event
scripts/git-remediation-demo.sh --fail-ci      # CI fails -> compensation -> incident ESCALATED
```

The script **wipes the database** (`POST /admin/reset`) and the `managed-config/` sandbox, starts its own API on 8021 and worker on 8023 with `REMEDIATION_ADAPTER=git`, and stops them on exit. It also needs `jq`, `curl`, `git`, `python3` and JDK 21. Git is already the default in the normal setup; set `REMEDIATION_ADAPTER=simulated` in the API and worker environment to use the simulated cluster.

Recorded in `docs/GIT-REMEDIATION.md` (not re-run by me for this README): `./mvnw verify` green with 117 core and 238 app tests, and the A-H sweep (`scripts/sweep.sh`, run 2026-12-05) at **145 passed, 0 failed in both `simulated` and `git` mode**. In git mode A still reports verification `simulated: RECOVERED` (no post-fix data in the fixture) and H `measured: NOT_RECOVERED`.

## Before a live demo

Tick these in order; each one catches a failure that has already happened in rehearsal.

- [ ] `docker compose up -d db` is up (`docker ps` shows `chabagan-db`); `GET http://localhost:8001/readyz` says `READY`, `database: UP`, `event_store: WRITABLE`.
- [ ] The **worker** is running (`GET http://localhost:8003/readyz`). Without it *Run fix* only queues and the incident never reaches VERIFYING.
- [ ] The console was started with `VITE_USE_MOCKS=false VITE_API_BASE=http://localhost:8001` (a plain `npm run dev` is mock mode). The header shows **api** in green and the Dashboard shows `database UP`, `event_store WRITABLE`. In real mode only the Dashboard's worker/queue/action strip carries a `mock` badge; any other `mock` badge means mock mode is on.
- [ ] The console URL is `http://localhost:5173` or `:5174` (other origins need `CORS_ALLOWED_ORIGINS`). If 5173 was taken, use the port Vite printed.
- [ ] Reset the data so no old `INC-0001` is reused: `curl -s -XPOST localhost:8001/admin/reset -H 'X-Actor: demo' -H 'X-Role: platform_engineer'`, then reload the page.
- [ ] Role selector on **SRE on call**. Browser at a size where the guided card and the *Show details* panels are visible.
- [ ] Rehearse once end to end (*Run scenario A end to end* → Propose plan → Approve fix → Run fix → Close), then reset again.
- [ ] `scripts/demo-prepare.sh` ends GREEN (Postgres, API :8080, worker :8003, adapter rules, kill switch off, reset, scenario A, one agent run). Optional AI segment on the local Ollama: set `adapter: llm`, restart the API with `LLM_API_KEY=local-no-key`, `scripts/demo-prepare.sh --ai`. Click path and AI segment: [docs/DEMO-SCRIPT.md](docs/DEMO-SCRIPT.md).
- [ ] Git remediation is the default adapter in `application.yml` (`REMEDIATION_ADAPTER`, default `git`; tests pin `simulated`). See [docs/GIT-REMEDIATION.md](docs/GIT-REMEDIATION.md); `scripts/git-remediation-demo.sh` shows the pull request, CI and sync.
- [ ] If the judges bring their own data: [docs/NEW-DATA.md](docs/NEW-DATA.md) (`FIXTURES_DIR`, restart the API, reset, replay; the console's Scenario Runner header shows the folder in use).
- [ ] Have the curl backup in [docs/DEMO-SCRIPT.md](docs/DEMO-SCRIPT.md) open in a terminal, and be ready to say: replayed fixtures, rules not a model, a local git sandbox with a simulated controller (or a simulated cluster with `REMEDIATION_ADAPTER=simulated`), simulated verification for A.

## Ingest and replay

`POST /scenarios/replay?file=<path under fixtures/>` loads a fixture and returns a stable `dataset_id` (`corrected/scenario-A.compact.json` becomes `corrected-scenario-A`).
Same content and directory: `unchanged`; changed content: replaced in one transaction. Unknown services and objects are kept verbatim and flagged, never mapped to a similar name.
`scenario=` on read endpoints accepts a `dataset_id`, a path, or a label matching exactly one dataset (several: `400 ambiguous_scenario`).
**Judge-supplied dataset:** set `FIXTURES_DIR` to the folder, restart the API, reset, replay. Folder layout, console steps and the labels shown when post-fix telemetry is missing: [docs/NEW-DATA.md](docs/NEW-DATA.md).
Config: `FIXTURES_DIR`, `DIRECTORY_PATH` (`config/directory.yaml`, re-read on change), `CLOCK_MODE` (`fixture` | `system`; the fixture clock returns `context.decision_time`, else `window.end`).
All endpoints, error codes and event types: [docs/API-CONTRACT.md](docs/API-CONTRACT.md).

## Layout

| Path | What |
|---|---|
| `core/` | Pure domain: `slo`, `attribution`, `impact`, `incident` (state machine, roles, projection fold), `remediation` (ladder), `safety` (guards), `verify`, `agent` (guardrails, reasoner port), `observe` (ports) |
| `app/` | Spring: `api` (controllers, error catalogue), `ingest` (fixture ACL, clock), `store` (event log, outbox, fixture query adapters), `worker`, `agent`, `remediation` (simulated cluster; `git/` adapter), `incident`, `safety`, `slo`, `attribution`, `impact` |
| `app/src/main/resources/db/migration/` | Flyway `V1`–`V9` |
| `config/` | `slo`, `attribution`, `impact`, `ladder`, `safety`, `verification`, `agent`, `roles`, `directory` YAML; re-read when the file changes |
| `fixtures/`, `tests/acceptance/` | Organizer scenarios and expected numbers (`fixtures/corrected/` is the reading we use) |
| `frontend/` | React + Vite + Tailwind operator console: Dashboard, Scenario Runner, Services, Incidents (Guided and Expert views, plan and safety gate, history), SLO config. `src/api.ts` is the only code that talks to the backend; `src/mocks/` is the mock transport |
| `app/.../remediation/` | `SimulatedClusterRemediation` and `git/` (default) (`GitRemediationAdapter`, CI runner, simulated `GitOpsController`, PR store); `config/gitops.yaml` |
| `stack/`, `tools/` | Organizer-provided telemetry stack, nginx template and fixture scripts; not wired into the app |
| `docs/` | `API-CONTRACT.md` (endpoints, errors, events), `IMPACT.md`, `statement.md`, ADRs, evidence table, demo script |

Reading used: the **corrected** fixtures (`fixtures/corrected/`, statement Section 17). The default `long_window_assumption` in `config/slo.yaml` is `extrapolate`
(A burns 142× on the 1 h window); the other assumption, `clean_prior` (11.8×), is always computed and returned beside it.

## Tests

`./mvnw verify` (needs the DB up) runs unit tests in `core/` and Spring tests in `app/`, including `ArchitectureTest`, golden tests for the SLI numbers (`SliGoldenTest`),
attribution, impact and the gate, and execution tests (replay, parallel keys, killed worker, fail-closed). I did not re-run the suite while writing these docs; run it before relying on a pass.
Not written: a chaos test of Collector/LLM outages, contract tests per port. A regenerated-seed run (`tools/make_fixtures.py --seed 7`) was done by hand on 2026-12-05 and is documented in [docs/NEW-DATA.md](docs/NEW-DATA.md) (sweep A-H: 145 passed, 0 failed); it is not part of `./mvnw verify`.

## AI approach

**Model.** Any OpenAI-compatible chat-completions endpoint. `config/agent.yaml` points at a **local `qwen2.5:7b-instruct` served by Ollama** (`base_url http://localhost:11434/v1`, temperature 0, 90 s timeout because a 7B model on a laptop is slow). The key variable is `LLM_API_KEY` (read from the environment only; a local Ollama needs none). Default is `adapter: rules`: no model, no network. To try the model, pull it (`ollama pull qwen2.5:7b-instruct`) and set `reasoning.adapter: llm`. Status: **implemented and tested against a stub HTTP server; no live run against the model is recorded in this repository** (`scripts/live-llm-run.sh` makes one; see [docs/RULES-OF-EVIDENCE.md](docs/RULES-OF-EVIDENCE.md)). The comment lines next to `llm:` in `config/agent.yaml` still mention Gemini and are stale; the values are the Ollama ones. Design: [ADR 0005](docs/adr/0005-guardrails-outside-the-model.md).

**Three tasks** (only with `adapter: llm`, once per agent run, after the rules have attributed the cause and before any plan):

| Task | Input to the model | Output (JSON schema, enforced in code) |
|---|---|---|
| `intent_assessment` | the cited change records: commit message, author, minutes before decision, field, previous and current value | `{reading: deliberate_mitigation / probable_mistake / unclear, cited_evidence_ids[], uncertainty_note}` |
| `failure_mode_reading` | up to 12 failing proxy log lines, as raw text. **The structured response flag is not sent.** | `{failure_mode: UO UC UT UH URX RL / unclear, cited_log_ids[], reason}` |
| `operator_narrative` | the attribution summary and the ladder's choice | `{known, not_known, do_next, cited_evidence_ids[]}`, at most 120 words, no stated probability |

**Where the rules decide.** The model's reply is *advisory*. It is stored as an `ai_assessment` event (model name, input digest, output, latency, tokens) **beside the rules' own reading** of the same input, and it never changes a decision, a plan, an autonomy level or an approval. The ladder picks the action; the safety chain gates it; both run exactly as without a model. The guardrails are code in `core/agent` (`Advisory`, `JsonShape`, `Guardrails`): the reply must parse, match its JSON schema, and cite only ids that exist in the store (log ids must be lines the model was shown), else it is rejected and an `agent_output_rejected` event is recorded. Text from commits and logs is sent inside `<untrusted>` tags, and a line that trips an injection pattern is withheld from the model. Only one consequence exists: if the model and the rules both hold a decisive reading and they differ (for example `probable_mistake` against `deliberate_mitigation`), the incident is flagged `NEEDS_REVIEW` with both readings on the record, and the agent proposes no plan. `unclear` on either side is not a disagreement.

**When the model is unavailable.** A circuit breaker wraps the one outbound adapter: 3 consecutive failures, timeouts or HTTP 429/5xx open it for 60 s (calls then make no network request), then one trial call is let through. On any failure the rules reasoner answers, an `adapter_fallback` event is recorded, each advisory record is stored with `status: unavailable`, `manual_review: true` and the original input kept, and `GET /agent/status` shows the breaker. With no key at all the same fallback applies. Nothing crashes and nothing is invented.

**Observed limitations, and how they are handled.** (1) The rules can only read intent as `deliberate_mitigation` (a declared emergency or a hint word such as "hotfix") or `unclear`; they never say `probable_mistake`. So a disagreement can only arise when the model calls a hint-word change a mistake; a model that merely says `unclear` never flags anything. This is deliberate (nothing in the data proves a mistake) and is configuration (`advisory.intent_hints`). (2) In a dry run against a local stand-in, the plan summary showed the stand-in's rationale text in place of the ladder's. That is existing behaviour of the explain/propose step: an accepted model rationale replaces the *wording* of the plan summary, while the action and target always come from the ladder and are checked by the tool guardrail. (3) No limitation of a real model has been observed yet, because no live run has been recorded.

**Event shapes** for the console are in [docs/API-CONTRACT.md](docs/API-CONTRACT.md) ("C3: advisory language-model readings"). `scripts/live-llm-run.sh` runs scenario A once with the model and prints the real events.

## Known limitations

- **The operator console** covers the incident flow and, in `frontend/src/components/agent/`, an agent panel (agent run, autonomy level, kill switch, AI readings). It has no screens for action undo, plan editing, a trajectory replay or a calibration page; use the API for those. I did not run the console while writing this. Some panels are labelled `mock` even against the real API: the dashboard's worker, outbox-queue and action counters have no endpoint behind them. The header's AI indicator reads `checks.ai` from `/readyz`, which the API does not report, so it shows unknown. Plain `npm run dev` is **mock mode** (see Run).
- **Fixtures only.** Every telemetry port has a fixture adapter and nothing else. No Prometheus, Loki or Tempo adapter; `stack/` is not connected to the app.
- **Attribution is rules** (`config/attribution.yaml`), and the operator wording is templates. Where the evidence is thin it declines (`NEEDS_REVIEW`) rather than guesses. D is declined by design (retries are an amplifier, no flagged cause). H is attributed and Q reaches attribution through derived revisions (per the evidence record); the advanced scenarios I-P were not reviewed against expected outcomes.
- **The default remediation adapter is `git`; `simulated` (`SimulatedClusterRemediation`, Postgres tables `sim_objects`, `sim_changes`) is selectable.** **Git remediation is implemented** against a local sandbox repository, but: the GitOps controller is a simulated pointer file, not Argo CD; the repository is local, not a hosted Git service; cluster rungs that only write a marker (retry, refresh, circuit-break, quarantine) stay on the simulated cluster even in git mode; the saga is **one outbox command** with durable PR state (resumable), not separate outbox rows; fixture commit ids are not git hashes, so each is stored as a `Fixture-Commit:` trailer and an `fx/<id>` tag and resolved by the adapter. The self-heal and human-change facts the gate uses still come from fixture context, not a live feed ([ADR 0004](docs/adr/0004-remediation-avoids-fighting-gitops.md)).
- **Verification in scenario A is simulated**: the fixture holds no requests after the change, so the labelled profile in `config/verification.yaml` supplies burn 0.2×. The measured path is unit-tested in `core/` and is exercised end to end by scenario H (see the table above).
- **Default reasoner is `rules`.** The `llm` adapter (OpenAI-compatible HTTP, three advisory tasks, circuit breaker) is tested against a stub server but has **never been run against a live provider**; with no key it falls back to `rules` and says so on `GET /agent/status`. Only `LLM_API_KEY` from `.env.example` is read; the other `LLM_*` variables there are unused (provider, model and URL come from `config/agent.yaml`).
- **Single API instance, single worker.** Multi-instance (R17), two API instances behind nginx, and killing one mid-incident are not done. `SKIP LOCKED` and leases are implemented and tested with simulated workers inside one JVM, not shown across processes.
- **Not built:** R7 (own telemetry), R8 (72 h evaluator, OpenSLO export), R9–R10 live correlation and the advanced scenarios I–P, R12 hold-period and flap detection after recovery, R13, R14 (calibration, learning), approval timeout, plan editing, mid-run take-over, wall-clock agent budget (see `docs/API-CONTRACT.md` §8 and "C2").
- **Gaps in the contract:** `PUT /slo` is not role-gated; there is no authentication (roles come from a header); severity is not recomputed after a human correction; one incident per dataset and service.
- **`PLAN.md` checklist is partly stale** (several slices done in code are still unticked). The commits and this README are the better guide.
- `POST /admin/reset` truncates the event store, incidents, datasets, outbox and simulated cluster. It is for local demos.
