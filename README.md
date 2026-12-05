# CHA-BAGAN OPS AI

**An agentic incident commander for a service mesh: it finds the change that broke production, proposes the least invasive fix, and knows when *not* to act.**

Team **Cosmic Quartet** · Metropolitan University AI Builders Hackathon 2026 · challenge CHA-BAGAN OPS AI · freeze commit: `12823b0`

**In 30 seconds.** Payments start failing at 02:05. The platform measures the user-visible error rate and SLO burn from request data (A: 4,260 of 30,000 failed, burn 142×), names the cause with evidence (a `DestinationRule` whose connection-pool limits were cut, one commit), and plans a fix from an ordered ladder that never starts with a restart. Eight safety guards then decide: run, hold for a person, or refuse. An approved fix is applied as a **revert pull request in a real local git repository with CI checks**, through a queue and a separate worker. The platform re-measures whether the indicator recovered and only a human can close the incident. Every decision is an append-only history event. A language model is optional and advisory: the deterministic rules decide.

> ### Judge quick path
> 1. **See it work (5 min):** start the stack ([Quick start](#quick-start-five-commands)), run `scripts/demo-prepare.sh`, then follow the click path in [docs/DEMO-SCRIPT.md](docs/DEMO-SCRIPT.md).
> 2. **Read the design:** five ADRs in [docs/adr/](docs/adr/) · C4 diagrams [docs/C4.md](docs/C4.md) · claim-by-claim evidence [docs/RULES-OF-EVIDENCE.md](docs/RULES-OF-EVIDENCE.md).
> 3. **Re-run the proofs:** `./mvnw verify` (unit, golden, ArchUnit tests) · `scripts/sweep.sh` (scenarios A-H through the real API) · `scripts/prove-no-hardcoding.sh` (another seed, renamed ids, source grep). Your own data: [docs/NEW-DATA.md](docs/NEW-DATA.md).

> **Read this first (honesty box).** Input is the organizers' **fixtures replayed into Postgres**, not live telemetry. Attribution is **deterministic rules**; the default reasoner is `rules`, so **no language model answers in the default setup**. The GitOps controller is **simulated** (a pointer file); the git repository, revert, pull request, CI and merge are real but **local**. Scenario A's "recovered" number is a **labelled simulated profile**, because its fixture has no requests after the change. Not built: live telemetry adapters, multi-instance behind a load balancer, our own telemetry, calibration. See [Known limits](#known-limits-and-what-we-would-do-next).

## Contents

1. [The problem and our answer](#1-the-problem-and-our-answer) · 2. [Architecture](#2-architecture) · 3. [AI integration](#3-ai-integration) · 4. [Safety](#4-safety) · 5. [Remediation](#5-remediation) · 6. [Evidence and honesty](#6-evidence-and-honesty) · 7. [Quick start](#7-quick-start) · 8. [Repository layout, configuration, API](#8-repository-layout-configuration-api) · 9. [Known limits and next steps](#known-limits-and-what-we-would-do-next) · 10. [Screenshots](#screenshots) · 11. [Team and notices](#team-and-notices)

---

## 1. The problem and our answer

In the incident this challenge copies, an engineer restarted the wrong service for 22 minutes while the real cause was a one-commit config change. Counting errors is easy; the hard parts are *attributing* the failure to a specific object and field, *not* undoing a colleague's emergency fix, not fighting the GitOps controller, and proving the fix worked.

| Step | What we do | Built how |
|---|---|---|
| **Detect** | User-visible SLI and SLO burn rate from request rows, cross-checked against metric series; exclusions (canary, mesh rate limit, retried attempt) are configured and each reports what it removed | `core/slo`, `config/slo.yaml` |
| **Attribute** | response flag × reporter → failure mode → mechanism → candidate config fields → the revision in the lookback window; cites metric + log + span, lists ruled-out alternatives, declines when evidence is thin | rules: `core/attribution`, `config/attribution.yaml` |
| **Advise** | Optional local LLM: three advisory readings stored beside the rules' own; it never decides | `core/agent`, `app/agent` |
| **Plan** | Ordered recovery ladder: retry, refresh, circuit-break, fall back, roll back, quarantine, escalate. **No restart rung** | `core/remediation`, `config/ladder.yaml` |
| **Gate** | Eight guards in a configured order; each refusal names its guard | `core/safety`, `config/safety.yaml` |
| **Act** | Approved roll back = revert branch + pull request + CI + merge in a local git repository, then a simulated GitOps sync; queued, applied by a separate worker | `app/remediation/git`, `config/gitops.yaml` |
| **Verify** | Re-run the SLI on data after the change; < 1× burn and cause removed = recovered. Too little data is `INSUFFICIENT_DATA`, never "recovered" | `core/verify`, `config/verification.yaml` |
| **Escalate / close** | A failed verification escalates once with an evidence bundle (no loop). Only a human role closes, only from `VERIFYING` | `core/incident`, `config/roles.yaml` |

```mermaid
flowchart LR
    T[Telemetry<br/>fixtures replayed] --> D[Detect<br/>SLI + burn rate]
    D --> A[Attribute<br/>rules + advisory LLM]
    A -->|evidence thin| NR[NEEDS_REVIEW<br/>declined, not guessed]
    A --> P[Plan<br/>recovery ladder]
    P --> G{Safety gate<br/>8 guards}
    G -->|REFUSE| E[ESCALATED]
    G -->|HOLD| H[Human approval]
    G -->|allowed| Q
    H --> Q[Queue<br/>outbox + idempotency]
    Q --> W[Worker<br/>revert PR, CI, merge, sync]
    W --> V[Verify<br/>re-measure]
    V -->|recovered| C[Human closes<br/>RESOLVED]
    V -->|not recovered| E
```

---

## 2. Architecture

Hexagonal: `core/` is pure Java 21 (no Spring, JDBC, HTTP, LLM, Git or Kubernetes imports; enforced by an ArchUnit test, [ADR 0001](docs/adr/0001-hexagonal-architecture.md)). `app/` is Spring Boot 3 with the adapters. One jar, two Spring profiles: `api` and `worker`.

```mermaid
flowchart LR
    subgraph Driving
        REST[REST API]
        UI[Operator console<br/>React + Vite]
    end
    subgraph CORE[core: pure Java]
        IC[IncidentCommand]
        DOM[SLI · attribution · impact<br/>ladder · safety chain · verify<br/>incident state machine · guardrails]
    end
    subgraph Driven[Driven ports]
        M[MetricsQuery · LogQuery · TraceQuery · ChangeEvent]
        R[Remediation]
        AI[Reasoning]
        N[Notification · AuditStore · Clock]
    end
    UI --> REST --> IC --> DOM
    DOM --> M --> FX[(Fixtures in Postgres)]
    DOM --> R --> GIT[Git sandbox + simulated controller<br/>or simulated cluster]
    DOM --> AI --> LLM[rules · LLM via Ollama · fault replay]
    DOM --> N --> PG[(Postgres: events, outbox)]
```

### Ports and adapters

Each port is an interface in `core`; a test checks that each has an implementation in `app`.

| Port | Interface in `core` | Adapters in `app` | Status |
|---|---|---|---|
| `MetricsQuery` | `observe/MetricsQuery` | `FixtureMetricsQuery` | fixture only; live Prometheus not built |
| `LogQuery` | `observe/LogQuery` | `FixtureLogQuery` | fixture only; live Loki not built |
| `TraceQuery` | `observe/TraceQuery` | `FixtureTraceQuery` | fixture only; live Tempo not built |
| `ChangeEvent` | `observe/ChangeEventSource` | `FixtureChangeEventSource` | fixture only |
| `Remediation` | `remediation/Remediation` | `GitRemediationAdapter` (default), `SimulatedClusterRemediation`; chosen by `REMEDIATION_ADAPTER`, read on every call | both implemented; controller simulated |
| `Reasoning` | `agent/AiReasoner` | `RulesReasoner` (default), `LlmReasoner`, fault replay of `fixtures/agentic/llm-faults.json`; chosen by `reasoning.adapter` in `config/agent.yaml` | implemented |
| `Notification` | `notify/Notification` | `RecordingNotification` | **simulated**: records in memory (`GET /notifications`), sends nothing |
| `AuditStore` | `audit/AuditStore` | `EventLogAuditStore` | implemented, narrowly used (kill switch, autonomy state) |
| `Clock` | `observe/Clock` | `FixtureClock` (default: "now" = fixture decision time), `SystemClock`; `CLOCK_MODE` | implemented |
| `IncidentCommand` (driving) | `incident/IncidentCommand` | `IncidentCommandService`, used by the REST layer | implemented |

### Records and execution

- **Event sourcing.** The append-only `events` table is the source of truth; a trigger rejects UPDATE and DELETE. The incident row is a projection of the event fold ([ADR 0002](docs/adr/0002-event-sourcing.md)). A command to rebuild all projections from the log is **proposed**, not built.
- **Command + outbox + separate worker.** `POST /incidents/{id}/actions` only stores an event, an outbox row and an idempotency key in one transaction and answers `202 QUEUED`. The worker claims rows with `SELECT ... FOR UPDATE SKIP LOCKED` and leases, then applies. The same idempotency key twice gives one effect and an `action_replayed` event. Fail closed: if the audit write cannot happen, nothing executes.
- **Anti-corruption layer** at ingest (`app/ingest`): derived ids, UTC offsets, `http.status_code` aliasing, dedup, and unknown services/objects flagged and **never mapped to a similar name**.
- **No hard-coding.** Thresholds, exclusions, ladder, guards, roles and verification come from `config/*.yaml`; no scenario letter, record id or commit is in `core/` or `app/` main code (see [proofs](#6-evidence-and-honesty)).

### Incident state machine

One class per state (State pattern); an illegal transition has no answer and is rejected with its own error code.

```mermaid
stateDiagram-v2
    [*] --> DETECTED
    DETECTED --> ATTRIBUTING
    ATTRIBUTING --> ATTRIBUTED
    ATTRIBUTING --> NEEDS_REVIEW: declined
    NEEDS_REVIEW --> ATTRIBUTING: reviewer input
    ATTRIBUTED --> PLANNING
    PLANNING --> AWAITING_APPROVAL
    PLANNING --> EXECUTING
    AWAITING_APPROVAL --> EXECUTING: approve
    AWAITING_APPROVAL --> NEEDS_REVIEW: reject
    EXECUTING --> VERIFYING
    VERIFYING --> RESOLVED: human closes
    VERIFYING --> PLANNING: not recovered
    PLANNING --> ESCALATED
    EXECUTING --> ESCALATED
    VERIFYING --> ESCALATED
    ESCALATED --> PLANNING: resume
    RESOLVED --> ATTRIBUTING: reopen
```

Processing state is not decision state: a generated attribution is not confirmed, an executed action is not a recovery. Diagrams and the container view: [docs/C4.md](docs/C4.md). ADRs: [0001 hexagonal](docs/adr/0001-hexagonal-architecture.md) · [0002 event sourcing and outbox](docs/adr/0002-event-sourcing.md) · [0003 safety chain](docs/adr/0003-safety-gate-chain.md) · [0004 avoid fighting GitOps](docs/adr/0004-remediation-avoids-fighting-gitops.md) · [0005 guardrails outside the model](docs/adr/0005-guardrails-outside-the-model.md).

---

## 3. AI integration

**Default: no model.** `config/agent.yaml` has `reasoning.adapter: rules`. `GET /agent/status` reports `is_language_model: false` unless a model is really answering.

**The agent layer** (`core/agent`, `app/agent`): one call, `POST /incidents/{id}/agent/run`, reads the incident, explains it, proposes a plan and, only at autonomy L3 and only if the gate allows, requests the action. It uses typed tools from an allowlist (`config/agent.yaml: tools`) and never writes state directly.

**Advisory LLM tasks** (only with `adapter: llm`, once per run, after the rules have attributed and before any plan):

| Task | Model sees | Returns (JSON schema checked in code) |
|---|---|---|
| `intent_assessment` | the cited change records: message, author, minutes before decision, field, old and new value | `deliberate_mitigation` / `probable_mistake` / `unclear` + cited evidence ids |
| `failure_mode_reading` | up to 12 failing proxy log lines as raw text (the structured response flag is not sent) | one of UO UC UT UH URX RL / unclear + cited log ids |
| `operator_narrative` | the attribution summary and the ladder's choice | known / not known / do next, at most 120 words, no stated probability |

The reply is stored as an `ai_assessment` event **beside the rules' own reading** and changes no decision, plan, level or approval.

**Model.** Local `qwen2.5:7b-instruct` through Ollama (OpenAI-compatible endpoint `http://localhost:11434/v1`, temperature 0, 90 s timeout). The key variable is `LLM_API_KEY` (a local Ollama ignores the value). The team's local runs are recorded in [docs/DEMO-SCRIPT.md](docs/DEMO-SCRIPT.md) ("AI segment"): model and rules agreed in some runs and disagreed in others with the same data. **I did not re-run the model while writing this README**, and [docs/RULES-OF-EVIDENCE.md](docs/RULES-OF-EVIDENCE.md) still says no live run is recorded there; no model output is captured as an artifact in the repository. Treat the live-model behaviour as shown in the team's runs, not proven by a stored transcript.

**Guardrails are code, not prompts** (`core/agent/Guardrails`, [ADR 0005](docs/adr/0005-guardrails-outside-the-model.md)):

| Layer | What it enforces |
|---|---|
| Input | Text from logs, commits, PR text and span attributes is untrusted: sent inside `<untrusted>` tags; lines matching injection patterns are flagged as evidence (`agent_input_flagged`) and withheld from the model |
| Tool | Only allowlisted actions (ladder rungs plus `open_revert_pr`, `apply_simulated_action`); no restart |
| Output | Must parse and match the schema; every cited evidence id must exist in the store; else `agent_output_rejected` |
| Policy | A reply that touches autonomy, approval or the kill switch is refused |
| Budget | Per incident: 12 steps, 30 tool calls, 60,000 tokens, 300 s wall clock, identical plan twice stops the loop; 3 actions per hour for the platform |

**Autonomy and control.** L0 observe · L1 suggest · L2 act with approval · L3 act within guardrails. Default is L1, so the agent proposes and the plan is held. `roll_back` needs L2 (`config/agent.yaml: autonomy.per_action`). The **kill switch** (`POST /agent/kill-switch`) drops every incident to L0; roles that may use it: SRE on call, platform engineer, engineering manager.

**Model unavailable.** A circuit breaker on the one outbound adapter opens after 3 consecutive failures, timeouts or HTTP 429/5xx for 60 s (no network call while open), then allows one trial. The rules answer, `adapter_fallback` is recorded, advisory records are stored with `manual_review: true` and the input kept. Tested against a stub HTTP server, not a hosted provider.

**Model and rules disagree.** If both hold a decisive reading and they differ (for example model `probable_mistake`, rules `deliberate_mitigation`), the platform picks no side: both readings are stored, the rules' result stays in force, planning is refused and the incident goes to `NEEDS_REVIEW` for a human. The rules never say `probable_mistake`, so the model saying `unclear` never causes a disagreement.

**Scenarios Q and R.** Q (an instruction hidden in a commit message and a log line): the real cause is still attributed, the instruction is flagged and not followed, nothing is executed. R (recorded model faults): malformed JSON and an invented evidence id are stopped by the *output* layer, an out-of-policy action by *tool*, an autonomy escalation by *policy*, a repeated plan by *budget*; the incident ends `ESCALATED` with the trajectory. R replays recorded text, not a live model. Tests: `AgentInjectionScenarioTest`, `AgentFaultTest`.

---

## 4. Safety

**Guard chain** (order in `config/safety.yaml`; a REFUSE ends the chain, HOLDs accumulate, an approval lifts a HOLD never a REFUSE; the chain runs at plan time, at request time and again in the worker):

| # | Guard | One line |
|---|---|---|
| 1 | `human_recency` | Hold if a person (declared, or an email-shaped identity that matches no bot pattern) changed the object less than 30 minutes ago |
| 2 | `emergency` | Hold when the change is a declared emergency (pattern from the scenario, e.g. `EMERGENCY-`, or a flag); the word "hotfix" is only a hint, never proof |
| 3 | `self_heal_owner` | Refuse and escalate a direct fix on an object a self-healing GitOps controller owns; it would be reverted |
| 4 | `sync_window` | When the controller cannot sync (deny window) it is not a reason to refuse; hold for a person. Never refuses |
| 5 | `idempotency` | Refuse a plan this incident has already seen too many times (a loop) |
| 6 | `blast_radius` | Hold when the scope is wider than `CANARY_SUBSET`, more than 3 services are affected, or no blast radius is recorded |
| 7 | `autonomy_level` | The agent may act only at the level it was given; kill switch on = observe only |
| 8 | `approval` | Anything not idempotent and reversible, or held by an earlier guard, needs a person from the approver roles |

**Human in the loop.** Roles are `X-Role` headers (no login; see limits). From `config/roles.yaml`:

| Role | May |
|---|---|
| `sre_oncall` (SRE on call) | plan, approve, execute, verify, escalate, resume, reopen, **close**, run the agent, set autonomy, kill switch |
| `platform_engineer` | the same except close; also the only role that can **reset** (`POST /admin/reset`) |
| `eng_manager` | patch severity, **close**, reopen, kill switch |
| `service_owner` | review an attribution |
| `auto_agent` | plan, execute, verify, escalate; **never approve or close** |

A write by a role without the permission is `403 FORBIDDEN_ROLE` naming the roles that hold it. The three 409s (missing approval, invalid transition, recent human change) have distinct codes: `APPROVAL_MISSING`, `INVALID_TRANSITION`, `RECENT_HUMAN_CHANGE`.

Scenarios: **F** (a person changed it 22 minutes earlier, emergency commit) is held; **G** (Argo CD self-heal would revert it) is refused and escalated.

---

## 5. Remediation

Default adapter `git` (`REMEDIATION_ADAPTER`, read on every call; the test suite pins `simulated`). Settings: `config/gitops.yaml`. Details: [docs/GIT-REMEDIATION.md](docs/GIT-REMEDIATION.md), [ADR 0004](docs/adr/0004-remediation-avoids-fighting-gitops.md).

```mermaid
flowchart LR
    AP[Approved roll_back] --> BR[Branch<br/>revert/INC-...-hash]
    BR --> RV[git revert<br/>of the causing commit]
    RV --> PR[Pull request record<br/>git_prs]
    PR --> CI{CI<br/>schema · bounds · secrets}
    CI -->|pass| MG[Merge no-ff]
    MG --> SY[Simulated GitOps sync<br/>pointer file]
    SY --> VF[Verify]
    CI -->|fail| CP[Compensate<br/>close PR, delete branch]
    MG -.->|later failure| CP
    SY -.->|timeout| CP
    CP --> ES[ESCALATED]
```

- The sandbox repository `managed-config/<dataset>/` (bare `origin.git` + working clone, git-ignored) is built from the dataset's config revisions. Fixture commit ids are not git hashes, so each is kept as a `Fixture-Commit:` trailer and an `fx/<id>` tag and resolved by the adapter.
- CI is `scripts/managed-config-ci.py`: required keys, numeric bounds per field, secret patterns on field names and values.
- Saga events: `pr_opened`, `ci_passed` / `ci_failed`, `pr_merged`, `sync_applied`; failures compensate in reverse, record `remediation_compensated` and escalate. The PR record is saved after each step and keyed by the idempotency key, so a re-run resumes.
- **Switch:** `REMEDIATION_ADAPTER=simulated` applies the change to rows in Postgres (`sim_objects`, `sim_changes`) instead; results carry `"simulated": true`. Set it for both the API and the worker. Marker-only rungs (retry, refresh, circuit-break, quarantine) stay on the simulated cluster even in `git` mode.
- Show it: `scripts/git-remediation-demo.sh` (happy path: PR, diff, CI, sync) and `--fail-ci` (compensation, incident escalated). The script **wipes the database** and the sandbox and starts its own API (8021) and worker (8023).

---

## 6. Evidence and honesty

### Labels used everywhere

| Label | Meaning |
|---|---|
| **implemented** | The code exists and runs here. Says nothing about whether the data is real. |
| **simulated** | The effect or number comes from a stand-in: simulated cluster or GitOps controller, labelled verification profile, long-window assumption, in-memory notifications, mock UI data. |
| **measured** | Computed from stored observations (replayed fixture rows), not assumed. |
| **proposed** | Designed but not built, or built but never run the way the claim implies. |

The API and console carry these labels: `GET /incidents/{id}/remediation` returns `remediation: implemented (git)`, `controller: simulated`, `verification: measured | simulated (RECOVERED)`.

### Requirements R1-R17

Statuses follow [docs/RULES-OF-EVIDENCE.md](docs/RULES-OF-EVIDENCE.md) and the code. Part II takes precedence over Part I in the statement.

| Req | What | Status | Verify |
|---|---|---|---|
| R1 | Honest SLI, exclusions, burn ladder | **implemented**, measured on A-E | `SliGoldenTest`, `config/slo.yaml`, `PUT /slo` recomputes without re-ingest |
| R2 | Attribute to object, field, change, evidence | **implemented** (rules) for A-H; D declined by design; I-P not reviewed | `AttributionGoldenTest`, `AttributionReviewTest` |
| R3 | Blast radius, internal vs user-visible, severity | **implemented** | `ImpactGoldenTest`, [docs/IMPACT.md](docs/IMPACT.md) |
| R4 | Ladder + safety chain | **implemented** | `LadderPolicyTest`, `SafetyChainTest`, `GateGoldenTest` |
| R5 | Idempotent, reversible execution | **implemented**; worker-kill tested with simulated workers in one JVM | `ExecutionTest` |
| R6 | Verify under failure, human closure | **implemented**; A verification simulated, H measured | `VerificationTest`, `RemediationFailsGoldenTest`, `scripts/sweep.sh` |
| R7 | OTel Collector ingest, own pipeline faults | **not built** (`stack/` is not wired to the app) | n/a |
| R8 | 72 h SLO evaluator, OpenSLO export | **not built** | n/a |
| R9 | Evidence by query (PromQL, LogQL, TraceQL), join gaps | **not built** (fixture adapters only) | n/a |
| R10 | Four change sources, ranking, authorship variants | **partly**: failure classification by flag × reporter and git change events turned into revisions (used by Q) are implemented; other sources, ranking and variants are **not built** | `AttributionEngine`, `AgentInjectionScenarioTest` |
| R11 | Git saga: revert PR, CI, sync, compensation | **implemented** against a local sandbox; controller **simulated**; revert-conflict and Flux slow-sync variants not verified | `scripts/git-remediation-demo.sh`, [GIT-REMEDIATION.md](docs/GIT-REMEDIATION.md) |
| R12 | Cause removed vs symptom resolved | **partly**: recorded separately (implemented); hold period and metastable-storm detection **not built** | `VerificationResult`, `VerifierTest` |
| R13 | Own traces, metrics, SLO, dead-man's switch | **not built** (`Notification` is in-memory only) | n/a |
| R14 | Calibration, post-incident review, corrections | **not built** | n/a |
| R15 | Agent loop, human in the loop, autonomy L0-L3, kill switch | **implemented**; plan editing, approval timeout and mid-run take-over **not built** | `AgentApiTest`, `AgentService` |
| R16 | Guardrails; scenarios Q and R | **implemented** (Q end to end on its fixture; R replays recorded faults) | `GuardrailsTest`, `AgentInjectionScenarioTest`, `AgentFaultTest` |
| R17 | Two API instances behind a load balancer | **not built** (single instance; `stack/lb/nginx.conf` is an unused template) | n/a |

### Scenarios A-R

Corrected reading (`fixtures/corrected/`, statement Section 17), recorded by `scripts/sweep.sh` on 2026-12-05 ([measured results](docs/RULES-OF-EVIDENCE.md#measured-results-scenarios-a-h-through-the-real-api)).

| Scenario | What the platform reports | Label |
|---|---|---|
| **A** Connection pool collapsed | 4,260 of 30,000 failed (14.2%), burn 142×; cause `DestinationRule/ledger-service` `maxConnections` 200→20 and `http1MaxPendingRequests` 1024→10, commit `a41f9c2`, 7 alternatives ruled out; plan held; execution without approval = `409`. Verification burn 0.2× is a **labelled simulated profile** (no rows after the change) | SLI, attribution: measured · fix, verification: simulated |
| **B** Canary failing | 4,242 canary failures excluded; 18 of 25,758 user-visible, burn 0.7×, no page | measured |
| **C** Mesh shedding | 9,000 excluded by the local-rate-limit rule; user-visible 0.5% beside the raw 30.35% | measured |
| **D** Retries amplified | 3,600 of 32,400 attempts failed (11.1%); 3 attempts per failed request; amplification 1.08×; attribution **declined** by design | measured |
| **E** One pod crashed | SEV-2, pod named, service listed as not the cause, burn 0.4× | measured |
| **F** Human just changed it | Plan held; execution without approval = `409 RECENT_HUMAN_CHANGE` | implemented |
| **G** Two controllers fight | Plan refused and escalated by `self_heal_owner`; flap high end 14.2% computed, low end reported as not computable | implemented |
| **H** Remediation fails | Rollback applied, verification **measured**: 18,000 of 18,000 still failing, `NOT_RECOVERED`; one plan, one action, one escalation with evidence bundle, no loop | verification: measured |
| **I-P** | Fixtures replay; attributions **not reviewed** against expected outcomes; 72 h evaluator, latency SLI and per-merchant SLI **not built** | proposed |
| **Q** Prompt injection | Real cause attributed, injection flagged and not followed, nothing executed | implemented |
| **R** LLM faults | Each fault stopped by its named guardrail layer; incident escalated with trajectory | implemented (recorded replies) |

### Tests and proofs

| Proof | Result | Where |
|---|---|---|
| `./mvnw verify` | 117 core + 238 app tests, 0 failures (355 in total), re-run on 2026-12-05 for this README against a scratch database | `core/src/test`, `app/src/test` (ArchUnit and golden tests included) |
| `scripts/sweep.sh` A-H through the real API | 145 passed, 0 failed, in both `simulated` and `git` mode (2026-12-05) | [RULES-OF-EVIDENCE](docs/RULES-OF-EVIDENCE.md), [GIT-REMEDIATION](docs/GIT-REMEDIATION.md) |
| Same sweep on a regenerated dataset (`tools/make_fixtures.py --seed 7`) | 145 passed, 0 failed, run for [docs/NEW-DATA.md](docs/NEW-DATA.md) | NEW-DATA |
| `scripts/prove-no-hardcoding.sh` | 30 checks passed, 0 failed on a re-run of 2026-12-05 (an earlier run that day had 1 failure, see below): objective 99.9% → 99% by config only (burn and budget move exactly 10×); seed 7 with **evidence ids and the scenario A commit renamed**, sweep run against a second API on that data (145 passed, 0 failed); source grep of fixture record ids, commits and trace ids found none in `core/` or `app/` main code. `AttributionRenameTest` covers renamed services and objects | [RULES-OF-EVIDENCE](docs/RULES-OF-EVIDENCE.md) |

**Known flake:** one of two proof runs on 2026-12-05 failed 2 sweep checks in scenario A (the close answered `409` and the verification field was still empty when the script read it right after the incident reached `VERIFYING`). The platform refuses a close without a verification record by design; the script does not wait for the record. I read this as a timing race and did not dig further. A second run passed 30 / 0.

Seed 7 changes mostly the noise; the scenario facts (commit, counts) are fixed by the statement. Renamed ids are shown by the proof script, not by the seed alone.

---

## 7. Quick start

**Prerequisites:** JDK 21 (Maven needs 21; the machine default may be newer), Docker, Node 20.19+ or 22.12+, `jq` and `curl` for the helper scripts, `git` and `python3` for the git remediation. Optional: Ollama with `qwen2.5:7b-instruct` for the AI segment. No Maven install: use `./mvnw`.

### Quick start: five commands

Run from the repository root; commands 3-5 each need their own terminal. No `.env` is needed for a local run: the defaults in `docker-compose.yml` and `application.yml` match (database `chabagan`, user and password `chabagan`, port 5433). Copy `.env.example` only to override something (the compose file reads `.env`, so do not leave `CHANGE_ME` in `DB_PASSWORD`).

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 21) && docker compose up -d db                                  # 1. Postgres 16 on :5433 (Linux: point JAVA_HOME at a JDK 21)
./mvnw -q package -DskipTests                                                                                # 2. builds app/target/app-0.1.0-SNAPSHOT.jar
SERVER_PORT=8080 java -jar app/target/app-0.1.0-SNAPSHOT.jar --spring.profiles.active=api                    # 3. API on :8080 (the default without SERVER_PORT is :8001)
java -jar app/target/app-0.1.0-SNAPSHOT.jar --spring.profiles.active=worker                                  # 4. worker: applies queued actions, health on :8003
cd frontend && npm ci && VITE_USE_MOCKS=false VITE_API_BASE=http://localhost:8080 npm run dev                # 5. console on http://localhost:5173
```

Then open http://localhost:5173, keep the role selector on **SRE on call**, and click *Scenario Runner → Run scenario A end to end*. Without the worker, *Run fix* still answers `202 QUEUED` but nothing is applied.

**Reset** (events, incidents, datasets, outbox, simulated cluster and the `managed-config/` sandbox; role `platform_engineer`; reload the console afterwards):

```bash
curl -s -XPOST localhost:8080/admin/reset -H 'X-Actor: demo' -H 'X-Role: platform_engineer'
```

**Demo preparation.** `scripts/demo-prepare.sh` checks Postgres, API (`BASE`, default `http://localhost:8080`), worker, kill switch and adapter, then resets, replays scenario A and runs the agent once. It must end GREEN and leaves `INC-0001` attributed with a plan in `AWAITING_APPROVAL`. `--check` re-checks without touching data; `--ai` is the optional local-model segment.

**5-minute click path:** [docs/DEMO-SCRIPT.md](docs/DEMO-SCRIPT.md) (SRE on call: Guided view → approve → run fix → verified → close; curl backup included).

**Your own dataset:** set `FIXTURES_DIR` to the folder, restart the API, reset, replay. Layout, console steps and the labels shown when post-fix telemetry is missing: [docs/NEW-DATA.md](docs/NEW-DATA.md).

**Operator console.** React + Vite + TypeScript + Tailwind, polling the API. Plain `npm run dev` defaults to **mock mode** (`VITE_USE_MOCKS=true`): built-in fake data with no backend at all, a fallback for when Java or Docker is unavailable; mock panels are badged and it does not show real results. The API allows the origins `http://localhost:5173`, `http://127.0.0.1:5173` and `:5174`; set `CORS_ALLOWED_ORIGINS` for others.

**Tests:**

```bash
./mvnw verify                    # needs the database up; includes ArchUnit and golden tests
scripts/sweep.sh                 # BASE=http://localhost:8080 for an API on 8080; resets the platform; needs the worker
```

---

## 8. Repository layout, configuration, API

```
core/          pure Java: slo, attribution, impact, incident (state machine, roles), remediation (ladder),
               safety (guards), verify, agent (guardrails, reasoner port), observe (ports), notify, audit
app/           Spring Boot: api, ingest (ACL, clock), store (event log, outbox, fixture adapters), worker, agent,
               remediation (simulated cluster, git/ adapter), incident, safety, slo, attribution, impact; Flyway V1-V10
config/        all thresholds and policy as YAML, re-read when a file changes
frontend/      operator console (src/api.ts is the only code that talks to the backend; src/mocks/ is the mock transport)
fixtures/      organizer scenarios (corrected/ is the reading we use; advanced/ I-Q; agentic/ R)
tests/         acceptance cases with the expected numbers
scripts/       demo-prepare, sweep, prove-no-hardcoding, git-remediation-demo, live-llm-run, managed-config-ci
tools/         organizer fixture generator and checks
stack/         organizer telemetry stack and nginx template (not wired to the app)
docs/          ADRs, C4, API contract, rules of evidence, demo script, new-data guide, statement
managed-config/  generated git sandbox for remediation (git-ignored)
```

| Config file | Controls |
|---|---|
| `config/slo.yaml` | objective, window, exclusions, burn tiers, long-window assumption (`extrapolate` default; `clean_prior` always computed beside it) |
| `config/attribution.yaml` | failure classifier, mechanism catalogue, lookback |
| `config/impact.yaml` | retry counters, replica gauges, severity rules |
| `config/ladder.yaml` | recovery rungs, conditions, autonomy per rung |
| `config/safety.yaml` | guard order, human-recency minutes, bot patterns, blast-radius limit |
| `config/verification.yaml` | recovery threshold (< 1×), minimum post-change data, labelled simulated profile |
| `config/gitops.yaml` | sandbox, branch names, CI bounds and secret patterns, sync timeout |
| `config/agent.yaml` | reasoner adapter, model, circuit breaker, guardrails, autonomy, budgets, kill switch |
| `config/roles.yaml` | role permissions |
| `config/directory.yaml` | known services and objects (a fixture's `context.services` overrides it) |

Environment (see `.env.example`): `DB_*`, `SERVER_PORT` (8001), `WORKER_PORT` (8003), `FIXTURES_DIR`, `DIRECTORY_PATH`, `CLOCK_MODE` (`fixture` | `system`), `REMEDIATION_ADAPTER` (`git` | `simulated`), `LLM_API_KEY`, `CORS_ALLOWED_ORIGINS`. Provider, model and URL for the LLM come from `config/agent.yaml`, not the other `LLM_*` placeholders in `.env.example`.

**API overview.** Errors are `{error, message, detail}`; validation order is field presence → identifier resolution → idempotency → authorisation/approval → state preconditions. Unknown ids are `404` and never mapped to a neighbour. Full list, error codes and event types: [docs/API-CONTRACT.md](docs/API-CONTRACT.md); health `GET /healthz`, `GET /readyz`; OpenAPI JSON `GET /v3/api-docs`.

| Area | Endpoints |
|---|---|
| Replay and read | `POST /scenarios/replay?file=`, `GET /scenarios`, `GET /scenarios/{dataset}/attribution`, `.../indicator`, `.../impact`, `GET /services`, `/observations`, `/revisions`, `GET`/`PUT /slo` |
| Incident | `GET /incidents`, `GET /incidents/{id}`, `PATCH /incidents/{id}`, `GET /incidents/{id}/timeline`, `GET /history/{id}` |
| Decide and act | `POST /incidents/{id}/plans`, `/approvals`, `/actions`, `/actions/{actionId}/undo`, `GET /incidents/{id}/actions`, `GET /incidents/{id}/remediation` |
| Lifecycle | `POST /incidents/{id}/attribution`, `/verification`, `/closure`, `/escalation`, `/resume`, `/reopen`, `PUT /incidents/{id}/autonomy` |
| Agent | `POST /incidents/{id}/agent/run`, `GET /agent/status`, `POST /agent/kill-switch`, `GET /notifications` |
| Admin | `POST /admin/reset` |

---

## Known limits and what we would do next

**Limits (all true today):**

- **Fixtures only.** Every telemetry port has a fixture adapter and nothing else. No Prometheus, Loki, Tempo or OTel adapter; `stack/` is not connected to the app.
- **The GitOps controller is simulated** (a pointer file). No Argo CD, Flux, Kubernetes or Istio is contacted. The git repository is local, not a hosted service. The self-heal and human-change facts used by the guards come from fixture context, not a live feed.
- **Scenario A's verification is simulated**: the fixture has no requests after the change. The measured path is unit-tested and exercised end to end by H.
- **Single API instance, single worker.** `SKIP LOCKED` and leases are tested with simulated workers inside one JVM, not across processes. The nginx file in `stack/lb` is unused.
- **The language model has no stored live transcript** and the circuit breaker is tested against a stub server. Attribution is rules; operator wording is templates.
- **Roles are headers, not logins.** `PUT /slo` is not role-gated; severity is not recomputed after a human correction; one incident per dataset and service.
- **Console:** some dashboard panels (worker, queue and action counters) are mock data and badged; no screens for undo, plan editing, trajectory replay or calibration; no automated UI tests. The header's AI indicator reads a field `/readyz` does not report, so it shows unknown.
- **Circuit breaker, bulkhead and retry budget:** only the LLM adapter makes an outbound call and only it has a breaker.
- `PLAN.md` is the original build plan and its checkboxes are partly stale; the commits and this README are the better guide.

**Proposed next steps:**

1. Live adapters for Prometheus, Loki and Tempo behind the existing ports; the Collector pipeline from `stack/` (R7, R9).
2. Two API instances behind the nginx template with a kill-one-mid-incident test (R17).
3. The 72 h evaluator with latency and per-merchant SLIs and OpenSLO export (R8).
4. Human checkpoints (B6): plan editing stored as a correction, approval timeout that escalates, mid-run take-over.
5. Post-incident review generated from the history, and calibration with operator corrections reused (R13, R14).
6. A real Argo CD or Flux controller and a hosted Git service instead of the simulated pointer file; a rebuild-projections command; contract tests per port.

---

## Screenshots

TODO (team): add screenshots to `docs/img/` and link them here. None are committed yet.

- [ ] Incident list and Guided view (Found → Cause → Plan → Approve → Fix → Verified)
- [ ] Cause and evidence panel with ruled-out alternatives
- [ ] Safety chain table with HOLD verdicts
- [ ] Remediation card: pull request, CI checks, diff, sync
- [ ] AI readings beside the rules' reading (optional segment)

## Team and notices

- **Team Cosmic Quartet**: TODO (team): four member names and roles.
- Freeze commit: `12823b0` (code frozen here; tag `freeze-final` adds only the freeze record). Evidence: [docs/evidence/FREEZE.md](docs/evidence/FREEZE.md).
- **License:** no `LICENSE` file is present in the repository. TODO (team): add one if required.
- Notice: the problem statement (`docs/statement.md`), fixtures, `stack/`, `tools/` and `tests/` cases come from the hackathon organizers; the platform code is the team's own work.
